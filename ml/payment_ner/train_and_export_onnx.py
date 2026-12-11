#!/usr/bin/env python3
"""Train a commercially-safe (Apache-2.0 / MIT) joint Intent + BIO NER model and export INT8 ONNX.

Default backbone: `google/mobilebert-uncased` (Apache-2.0, ~25MB INT8 ONNX).
Alternative Indic backbone: `ai4bharat/IndicBERTv2-MLM-only` (MIT).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import zipfile
from pathlib import Path

import torch
import torch.nn as nn
from onnxruntime.quantization import QuantType, quantize_dynamic
from torch.utils.data import DataLoader, Dataset
from transformers import AutoModel, AutoTokenizer

APPROVED_BACKBONES = {
    "google/mobilebert-uncased": "Apache-2.0",
    "ai4bharat/IndicBERTv2-MLM-only": "MIT",
    "microsoft/deberta-v3-xsmall": "MIT",
    "distilbert-base-multilingual-cased": "Apache-2.0",
}

INTENT_LABELS = ["GENUINE_CREDIT", "DEBIT", "COLLECT_REQUEST", "OTP_OR_INFO", "SPAM_OR_PROMO"]
NER_LABELS = ["O", "B-AMOUNT", "I-AMOUNT", "B-SENDER", "I-SENDER", "B-APP", "I-APP", "B-UTR", "I-UTR"]
NER_TO_ID = {label: idx for idx, label in enumerate(NER_LABELS)}


class JointPaymentModel(nn.Module):
    def __init__(self, model_name: str):
        super().__init__()
        self.encoder = AutoModel.from_pretrained(model_name)
        hidden = self.encoder.config.hidden_size
        self.dropout = nn.Dropout(0.1)
        self.intent_head = nn.Linear(hidden, len(INTENT_LABELS))
        self.ner_head = nn.Linear(hidden, len(NER_LABELS))

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor):
        out = self.encoder(input_ids=input_ids, attention_mask=attention_mask)
        seq_hidden = self.dropout(out.last_hidden_state)
        cls_hidden = seq_hidden[:, 0, :]
        return self.intent_head(cls_hidden), self.ner_head(seq_hidden)


class PaymentDataset(Dataset):
    def __init__(self, jsonl_path: Path, tokenizer, max_len: int = 128):
        self.rows = [json.loads(line) for line in jsonl_path.read_text(encoding="utf-8").splitlines() if line.strip()]
        self.tokenizer = tokenizer
        self.max_len = max_len

    def __len__(self) -> int:
        return len(self.rows)

    def __getitem__(self, idx: int) -> dict:
        row = self.rows[idx]
        enc = self.tokenizer(
            row["text"],
            truncation=True,
            max_length=self.max_len,
            padding="max_length",
            return_offsets_mapping=True,
        )
        ner_tags = [-100] * self.max_len
        for tok_i, (s, e) in enumerate(enc["offset_mapping"]):
            if s == 0 and e == 0:
                continue
            tag = NER_TO_ID["O"]
            for sp in row.get("spans", []):
                if s >= sp["start"] and e <= sp["end"]:
                    prefix = "B-" if s == sp["start"] else "I-"
                    tag = NER_TO_ID[f"{prefix}{sp['label']}"]
                    break
            ner_tags[tok_i] = tag

        return {
            "input_ids": torch.tensor(enc["input_ids"], dtype=torch.long),
            "attention_mask": torch.tensor(enc["attention_mask"], dtype=torch.long),
            "intent": torch.tensor(row["intent"], dtype=torch.long),
            "ner_tags": torch.tensor(ner_tags, dtype=torch.long),
        }


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-name", default="google/mobilebert-uncased")
    parser.add_argument("--data-dir", type=Path, default=Path("./data"))
    parser.add_argument("--out-dir", type=Path, default=Path("./dist"))
    parser.add_argument("--epochs", type=int, default=4)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--lr", type=float, default=3e-5)
    args = parser.parse_args()

    if args.model_name not in APPROVED_BACKBONES:
        raise SystemExit(
            f"Blocked unverified backbone '{args.model_name}'. "
            f"Approved commercial-safe backbones: {list(APPROVED_BACKBONES.keys())}"
        )

    args.out_dir.mkdir(parents=True, exist_ok=True)
    device = torch.device("mps" if torch.backends.mps.is_available() else "cuda" if torch.cuda.is_available() else "cpu")
    tokenizer = AutoTokenizer.from_pretrained(args.model_name, use_fast=True)

    train_ds = PaymentDataset(args.data_dir / "train.jsonl", tokenizer)
    train_loader = DataLoader(train_ds, batch_size=args.batch_size, shuffle=True)

    model = JointPaymentModel(args.model_name).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr)
    loss_fn = nn.CrossEntropyLoss(ignore_index=-100)

    model.train()
    for epoch in range(1, args.epochs + 1):
        total_loss = 0.0
        for batch in train_loader:
            optimizer.zero_grad()
            intent_logits, ner_logits = model(
                batch["input_ids"].to(device),
                batch["attention_mask"].to(device),
            )
            loss_intent = loss_fn(intent_logits, batch["intent"].to(device))
            loss_ner = loss_fn(ner_logits.view(-1, len(NER_LABELS)), batch["ner_tags"].to(device).view(-1))
            loss = loss_intent + loss_ner
            loss.backward()
            optimizer.step()
            total_loss += loss.item()
        print(f"Epoch {epoch}/{args.epochs} avg_loss={total_loss / max(1, len(train_loader)):.4f}")

    model.eval().to("cpu")
    fp32_onnx = args.out_dir / "payment_ner.fp32.onnx"
    int8_onnx = args.out_dir / "payment_ner.int8.onnx"
    dummy_ids = torch.ones((1, 32), dtype=torch.long)
    dummy_mask = torch.ones((1, 32), dtype=torch.long)

    torch.onnx.export(
        model,
        (dummy_ids, dummy_mask),
        str(fp32_onnx),
        input_names=["input_ids", "attention_mask"],
        output_names=["intent_logits", "ner_logits"],
        dynamic_axes={
            "input_ids": {0: "batch", 1: "seq"},
            "attention_mask": {0: "batch", 1: "seq"},
            "intent_logits": {0: "batch"},
            "ner_logits": {0: "batch", 1: "seq"},
        },
        opset_version=17,
    )

    quantize_dynamic(str(fp32_onnx), str(int8_onnx), weight_type=QuantType.QInt8)
    fp32_onnx.unlink(missing_ok=True)

    vocab_out = args.out_dir / "vocab.txt"
    tokenizer.save_vocabulary(str(args.out_dir))
    labels_out = args.out_dir / "labels.json"
    labels_out.write_text(
        json.dumps(
            {
                "backbone": args.model_name,
                "license": APPROVED_BACKBONES[args.model_name],
                "intents": INTENT_LABELS,
                "ner_tags": NER_LABELS,
            },
            indent=2,
        ),
        encoding="utf-8",
    )

    zip_path = args.out_dir / "ner_payment_intent_v1.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(int8_onnx, arcname="payment_ner.int8.onnx")
        zf.write(vocab_out, arcname="vocab.txt")
        zf.write(labels_out, arcname="labels.json")

    digest = sha256_file(zip_path)
    print(f"Packaged: {zip_path} ({zip_path.stat().st_size / (1024*1024):.2f} MB)")
    print(f"SHA-256 : {digest}")


if __name__ == "__main__":
    main()
