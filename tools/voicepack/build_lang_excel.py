"""Generates a clean per-language Excel review workbook directly from grammar JSON.

Output:
  tools/voicepack/<lang_name>_voice_review.xlsx

Reflects exact language-specific clip counts (e.g. English plural currencies, Hindi/Gujarati
singular/plural rupees & paise, language-specific greeting verb forms).
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

from openpyxl import Workbook
from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
from openpyxl.utils import get_column_letter

from build_manifest import (
    build_app_tail_rows,
    build_bank_tail_rows,
    build_currency_rows,
    build_number_rows,
    build_sentence_rows,
    get_banks,
    get_sentences,
    get_upi_apps,
)

ROOT = Path(__file__).resolve().parent

HDR_FILL = PatternFill("solid", fgColor="1E293B")
HDR_FONT = Font(bold=True, color="FFFFFF", size=11)
SECTION_FILL = PatternFill("solid", fgColor="E2E8F0")
SECTION_FONT = Font(bold=True, color="0F172A", size=11)
THIN = Side(border_style="thin", color="CBD5E1")
BORDER = Border(left=THIN, right=THIN, top=THIN, bottom=THIN)
WRAP = Alignment(wrap_text=True, vertical="top")
LANG_OUT_NAMES = {
    "hi": "hindi_voice_review.xlsx",
    "en": "english_voice_review.xlsx",
    "gu": "gujarati_voice_review.xlsx",
    "mr": "marathi_voice_review_generated.xlsx",
    "bn": "bengali_voice_review.xlsx",
    "kn": "kannada_voice_review.xlsx",
    "te": "telugu_voice_review.xlsx",
}


def style_header(ws, headers: list[str], widths: list[int]) -> None:
    ws.append(headers)
    for idx, (h, w) in enumerate(zip(headers, widths), start=1):
        c = ws.cell(row=1, column=idx)
        c.fill = HDR_FILL
        c.font = HDR_FONT
        c.border = BORDER
        c.alignment = Alignment(horizontal="left", vertical="center", wrap_text=True)
        ws.column_dimensions[get_column_letter(idx)].width = w
    ws.freeze_panes = "A2"


def add_rows(ws, rows: list[list]) -> None:
    for r in rows:
        ws.append(r)
        row_idx = ws.max_row
        for c_idx in range(1, len(r) + 1):
            cell = ws.cell(row=row_idx, column=c_idx)
            cell.border = BORDER
            cell.alignment = WRAP


def build_workbook(lang: str) -> Path:
    spec = json.loads((ROOT / "grammar" / f"{lang}.json").read_text(encoding="utf-8"))
    num_rows = build_number_rows(spec, "single")
    app_rows = build_app_tail_rows(spec)
    bank_rows = build_bank_tail_rows(spec)
    sent_rows = build_sentence_rows(spec)
    curr_rows = build_currency_rows(spec)
    all_rows = num_rows + app_rows + bank_rows + sent_rows + curr_rows

    mr_spec = json.loads((ROOT / "grammar" / "mr.json").read_text(encoding="utf-8"))
    mr_total = len(
        build_number_rows(mr_spec, "single")
        + build_app_tail_rows(mr_spec)
        + build_bank_tail_rows(mr_spec)
        + build_sentence_rows(mr_spec)
        + build_currency_rows(mr_spec)
    )

    rate = spec["pricing_inr_per_10k_chars_ex_gst"][spec["model"]]
    gst = spec["gst_rate"]
    total_chars = sum(r["chars"] for r in all_rows)
    cost_ex = total_chars * rate / 10000.0
    cost_inc = cost_ex * (1.0 + gst)

    wb = Workbook()

    # 1. Summary
    ws_sum = wb.active
    ws_sum.title = "Summary"
    style_header(ws_sum, ["Item", "Value", "Notes"], [32, 34, 52])
    cur = spec["currency_policy"]
    add_rows(ws_sum, [
        ["Language", spec["language_code"], "Indian numbering (thousand, lakh); capped at 99,99,999"],
        ["Model", spec["model"], f"INR {rate:.0f} / 10k chars ex-GST (+{int(gst*100)}% GST)"],
        ["Selected Speaker", spec["speaker"], "Confirm after listening to speaker shootout WAVs"],
        ["Opus Bitrate", f"{spec['opus_bitrate_kbps']} kbps @ {spec['sample_rate']} Hz", "PSVP v1 raw Opus packets (no Ogg framing)"],
        ["Rupee Singular / Plural", f"{cur['rupee_singular']} / {cur['rupee_plural']}", "F1c uses singular when different"],
        ["Paisa Singular / Plural", f"{cur['paisa_singular']} / {cur['paisa_plural']}", f"Joiner: '{cur['paise_joiner']}'"],
        ["Hundreds Joiner", repr(spec.get("hundreds_joiner", " ")), "e.g. English uses ' and ' for 'one hundred and five'"],
        ["Numbers Clips", len(num_rows), f"{sum(r['chars'] for r in num_rows)} chars"],
        ["UPI App Clips (Cr + Dr)", len(app_rows), f"{len(get_upi_apps(spec))} apps × 2 directions"],
        ["Indian Bank Clips (Cr + Dr)", len(bank_rows), f"{len(get_banks(spec))} banks × 2 directions"],
        ["Sentence Clips", len(sent_rows), f"{len(get_sentences(spec))} active spoken sentences (language-specific verb forms)"],
        ["Foreign Currency Clips", len(curr_rows), "Bare numbers + currency units (plural forms added where required)"],
        ["TOTAL CLIPS", len(all_rows), f"Delta vs Marathi ({mr_total}): {len(all_rows) - mr_total:+d} clips"],
        ["TOTAL CHARS", total_chars, f"Est. gen time @100 rpm: ~{len(all_rows)/100:.1f} min"],
        ["Est. Cost (ex-GST)", f"INR {cost_ex:.2f}", "Before 18% GST"],
        ["Est. Cost (incl. 18% GST)", f"INR {cost_inc:.2f}", "Wallet balance estimate"],
    ])

    # 2. Words 1..100
    ws_w = wb.create_sheet("1_Words_1_to_100")
    style_header(ws_w, ["Number", "Word (NFC)", "Chars", "Review Note"], [10, 32, 8, 36])
    add_rows(ws_w, [[i, w, len(w), ""] for i, w in enumerate(spec["words_1_to_100"], start=1)])

    # 3. UPI Apps
    ws_a = wb.create_sheet("2_UPI_Apps")
    style_header(ws_a, ["Key", "Spoken App Name", "Credit Tail", "Debit Tail"], [22, 28, 42, 42])
    cr_t = spec["app_tail_templates"]["credit"]
    dr_t = spec["app_tail_templates"]["debit"]
    add_rows(ws_a, [[k, v, cr_t.format(app=v), dr_t.format(app=v)] for k, v in get_upi_apps(spec).items()])

    # 4. Indian Banks
    ws_b = wb.create_sheet("3_Banks_India")
    style_header(ws_b, ["Key", "Spoken Bank Name", "Credit Tail", "Debit Tail"], [22, 34, 48, 48])
    bcr_t = spec["bank_tail_templates"]["credit"]
    bdr_t = spec["bank_tail_templates"]["debit"]
    add_rows(ws_b, [[k, v, bcr_t.format(bank=v), bdr_t.format(bank=v)] for k, v in get_banks(spec).items()])

    # 5. Sentences
    ws_s = wb.create_sheet("4_Sentences")
    style_header(ws_s, ["Clip ID", "Key", "Spoken Text (NFC)", "Chars", "Review Note"], [34, 30, 80, 8, 28])
    add_rows(ws_s, [[f"SENT_{k.upper()}", k, v, len(v), ""] for k, v in get_sentences(spec).items()])

    # 6. Foreign Currencies
    ws_c = wb.create_sheet("5_Currencies")
    style_header(ws_c, ["Code", "Major Sg", "Major Pl", "Minor Sg", "Minor Pl", "Has Minor"], [10, 22, 24, 16, 16, 12])
    add_rows(ws_c, [
        [
            code,
            info["major"],
            info.get("major_plural", info["major"]),
            info.get("minor", ""),
            info.get("minor_plural", info.get("minor", "")),
            "yes" if info.get("has_minor") else "no",
        ]
        for code, info in spec["currency_units"].items()
    ])

    # 7. Complete Manifest
    ws_all = wb.create_sheet("6_All_Clips")
    style_header(ws_all, ["clip_id", "role", "text", "intonation", "tier", "chars"], [32, 20, 68, 14, 8, 8])
    add_rows(ws_all, [[r["clip_id"], r["role"], r["text"], r["intonation"], r["tier"], r["chars"]] for r in all_rows])

    out_path = ROOT / LANG_OUT_NAMES[lang]
    wb.save(out_path)
    return out_path


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", nargs="+", default=["hi", "en", "gu"])
    args = ap.parse_args()
    for lang in args.lang:
        p = build_workbook(lang)
        print(f"Wrote {p}")


if __name__ == "__main__":
    main()
