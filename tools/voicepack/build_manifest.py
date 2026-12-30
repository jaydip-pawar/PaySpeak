"""Builds PaySpeak voice pack clip manifests from grammar JSON.

Single source of truth for schema_version 3 (single mode, UPI apps + Indian banks + currencies).
Supports language-specific grammar rules (singular/plural currency, hundreds_joiner, verb sets).
"""

from __future__ import annotations

import argparse
import csv
import json
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def nfc(text: str) -> str:
    return unicodedata.normalize("NFC", text.strip())


def say_1_to_999(n: int, spec: dict) -> str:
    assert 1 <= n <= 999, f"Out of range: {n}"
    words = spec["words_1_to_100"]
    if n <= 100:
        return words[n - 1]
    h, rem = divmod(n, 100)
    custom_prefixes = spec.get("hundreds_prefixes", {})
    exact_map = spec.get("hundreds_exact_map", {})
    if rem == 0:
        if str(h) in exact_map:
            return exact_map[str(h)]
        return custom_prefixes.get(str(h), f"{words[h - 1]}{spec['hundreds_suffix']}")
    prefix = custom_prefixes.get(str(h), f"{words[h - 1]}{spec['hundreds_suffix']}")
    h_joiner = spec.get("hundreds_joiner", " ")
    return f"{prefix}{h_joiner}{say_1_to_999(rem, spec)}"


CONTINUING_SENTENCE_KEYS = {
    "daily_summary_prefix",
    "daily_summary_tx_joiner",
    "daily_summary_debit_joiner",
    "greeting_expiring_prefix",
    "greeting_expiring_unit_days",
    "greeting_expiring_unit_days_sg",
    "greeting_expiring_unit_hours",
    "greeting_expiring_unit_hours_sg",
    "greeting_expiring_unit_hours_pl",
    "greeting_expiring_unit_min_sg",
    "greeting_expiring_unit_min_pl",
}
CARD_BANK_KEYS = {"SBI_CARD", "AMEX"}


def build_number_rows(spec: dict, mode: str = "single") -> list[dict]:
    cur = spec["currency_policy"]
    use_plural_always = bool(cur.get("use_plural_always", False))
    r_sg = cur["rupee_plural"] if use_plural_always else cur["rupee_singular"]
    r_pl = cur["rupee_plural"]
    p_sg = cur["paisa_plural"] if use_plural_always else cur["paisa_singular"]
    p_pl = cur["paisa_plural"]
    joiner = cur["paise_joiner"]
    gu = spec["group_units"]
    u_th = gu["thousand"]
    u_th_sg = gu.get("thousand_singular", u_th)
    u_th_more = gu.get("thousand_more", u_th)
    u_th_pl = gu.get("thousand_plural", u_th)
    u_lk = gu["lakh"]
    u_lk_sg = gu.get("lakh_singular", u_lk)
    u_lk_one_more = gu.get("lakh_one_more", u_lk)
    u_lk_more = gu.get("lakh_more", u_lk)
    u_lk_pl = gu.get("lakh_plural", u_lk)
    u_cr = gu["crore"]
    one_mod = spec.get("one_modifier")

    rows: list[dict] = []

    def add(clip_id: str, role: str, text: str, intonation: str, tier: int) -> None:
        t = nfc(text)
        rows.append({
            "clip_id": clip_id,
            "role": role,
            "text": t,
            "intonation": intonation,
            "tier": tier,
            "chars": len(t),
        })

    for n in range(1, 1000):
        unit = r_sg if n == 1 else r_pl
        num_word = one_mod if (n == 1 and one_mod) else say_1_to_999(n, spec)
        phrase = f"{num_word} {unit}"
        if mode == "both":
            add(f"F{n}f", "final_end", phrase, "final", 1)
        add(f"F{n}c", "final_cont", phrase, "continuing", 1)

    for n in range(1, 100):
        w = one_mod if (n == 1 and one_mod) else say_1_to_999(n, spec)
        th_more_u = u_th_sg if n == 1 else u_th_more
        th_rupee_u = u_th_sg if n == 1 else u_th_pl
        add(f"T{n}c", "thousand_more", f"{w} {th_more_u}", "continuing", 1)
        if mode == "both":
            add(f"T{n}f", "thousand_end", f"{w} {th_rupee_u} {r_pl}", "final", 1)
        add(f"T{n}p", "thousand_rupees", f"{w} {th_rupee_u} {r_pl}", "continuing", 1)

    for n in range(1, 100):
        w = one_mod if (n == 1 and one_mod) else say_1_to_999(n, spec)
        lk_more_u = u_lk_one_more if n == 1 else u_lk_more
        lk_rupee_u = u_lk_sg if n == 1 else u_lk_pl
        add(f"L{n}c", "lakh_more", f"{w} {lk_more_u}", "continuing", 2)
        if mode == "both":
            add(f"L{n}f", "lakh_end", f"{w} {lk_rupee_u} {r_pl}", "final", 2)
        add(f"L{n}p", "lakh_rupees", f"{w} {lk_rupee_u} {r_pl}", "continuing", 2)

    if spec.get("crore_tier_enabled"):
        for n in range(1, 100):
            w = say_1_to_999(n, spec)
            add(f"C{n}c", "crore_more", f"{w} {u_cr}", "continuing", 3)
            if mode == "both":
                add(f"C{n}f", "crore_end", f"{w} {u_cr} {r_pl}", "final", 3)
            add(f"C{n}p", "crore_rupees", f"{w} {u_cr} {r_pl}", "continuing", 3)

    for n in range(1, 100):
        unit = p_sg if n == 1 else p_pl
        w = one_mod if (n == 1 and one_mod) else say_1_to_999(n, spec)
        # Always followed by the app/bank tail clip -> continuing intonation prevents mid-sentence drop!
        add(f"PA{n}", "paise_after", f"{joiner} {w} {unit}", "continuing", 2)
        add(f"PO{n}", "paise_only", f"{w} {unit}", "continuing", 2)

    return rows


def get_upi_apps(spec: dict) -> dict[str, str]:
    return spec.get("upi_apps") or spec["upi_apps_marathi"]


def get_banks(spec: dict) -> dict[str, str]:
    return spec.get("banks_india") or spec["banks_india_marathi"]


def get_sentences(spec: dict) -> dict[str, str]:
    return spec.get("sentences_active") or spec["sentences_marathi_active"]


def build_app_tail_rows(spec: dict) -> list[dict]:
    rows: list[dict] = []
    for key, app_label in get_upi_apps(spec).items():
        for direction, tmpl in spec["app_tail_templates"].items():
            t = nfc(tmpl.format(app=app_label))
            rows.append({
                "clip_id": f"APP_{key}_{direction.upper()}",
                "role": f"app_{direction}",
                "text": t,
                "intonation": "final",
                "tier": 1,
                "chars": len(t),
            })
    return rows


def build_bank_tail_rows(spec: dict) -> list[dict]:
    rows: list[dict] = []
    card_tmpls = spec.get("card_tail_templates")
    for key, bank_label in get_banks(spec).items():
        tmpls = card_tmpls if (card_tmpls and key in CARD_BANK_KEYS) else spec["bank_tail_templates"]
        for direction, tmpl in tmpls.items():
            t = nfc(tmpl.format(bank=bank_label))
            rows.append({
                "clip_id": f"BANK_{key}_{direction.upper()}",
                "role": f"bank_{direction}",
                "text": t,
                "intonation": "final",
                "tier": 1,
                "chars": len(t),
            })
    return rows


def build_sentence_rows(spec: dict) -> list[dict]:
    rows: list[dict] = []
    for key, txt in get_sentences(spec).items():
        t = nfc(txt)
        intonation = "continuing" if key in CONTINUING_SENTENCE_KEYS else "final"
        rows.append({
            "clip_id": f"SENT_{key.upper()}",
            "role": "sentence",
            "text": t,
            "intonation": intonation,
            "tier": 1,
            "chars": len(t),
        })
    return rows


def build_currency_rows(spec: dict) -> list[dict]:
    currency_units = spec.get("currency_units")
    if not currency_units:
        return []
    words = spec["words_1_to_100"]
    hundreds = spec["hundreds_prefixes"]
    joiner = spec["currency_policy"]["paise_joiner"]
    rows: list[dict] = []

    def add(clip_id: str, role: str, text: str) -> None:
        t = nfc(text)
        rows.append({
            "clip_id": clip_id,
            "role": role,
            "text": t,
            "intonation": "continuing",
            "tier": 2,
            "chars": len(t),
        })

    # Bare 1..100 and 100..900 prefixes for composing non-INR currencies (USD/EUR/GBP/AED/SGD/AUD/CAD/JPY)
    # without touching existing INR F*c/PA*/PO* clips. Reuses existing T*c and L*c bare clips.
    one_mod = spec.get("one_modifier")
    for n in range(1, 101):
        add(f"N{n}", "bare_num", one_mod if (n == 1 and one_mod) else words[n - 1])
    for h in range(1, 10):
        add(f"H{h}", "bare_hundred", hundreds[str(h)])
    gu = spec.get("group_units", {})
    if gu.get("lakh_singular") and gu.get("lakh_one_more") and gu["lakh_singular"] != gu["lakh_one_more"]:
        l1_exact = f"{one_mod} {gu['lakh_singular']}" if one_mod else f"{words[0]} {gu['lakh_singular']}"
        add("L1e", "bare_lakh_exact", l1_exact)

    add("CURR_AND", "currency_joiner", joiner)
    seen_clips = {"CURR_AND"}
    for info in currency_units.values():
        maj_id = info["major_clip"]
        if maj_id and maj_id not in seen_clips:
            seen_clips.add(maj_id)
            add(maj_id, "currency_major", info["major"])
        maj_pl_id = info.get("major_plural_clip", "")
        if maj_pl_id and maj_pl_id not in seen_clips:
            seen_clips.add(maj_pl_id)
            add(maj_pl_id, "currency_major_plural", info["major_plural"])
        min_id = info.get("minor_clip", "")
        if info.get("has_minor") and min_id and min_id not in seen_clips:
            seen_clips.add(min_id)
            add(min_id, "currency_minor", info["minor"])
        min_pl_id = info.get("minor_plural_clip", "")
        if info.get("has_minor") and min_pl_id and min_pl_id not in seen_clips:
            seen_clips.add(min_pl_id)
            add(min_pl_id, "currency_minor_plural", info["minor_plural"])

    return rows


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", default="mr")
    ap.add_argument("--mode", choices=["single", "both"], default="single")
    ap.add_argument("--write", action="store_true")
    args = ap.parse_args()

    spec = json.loads((ROOT / "grammar" / f"{args.lang}.json").read_text(encoding="utf-8"))
    num_rows = build_number_rows(spec, args.mode)
    app_rows = build_app_tail_rows(spec)
    bank_rows = build_bank_tail_rows(spec)
    sent_rows = build_sentence_rows(spec)
    curr_rows = build_currency_rows(spec)
    all_rows = num_rows + app_rows + bank_rows + sent_rows + curr_rows

    ids = [r["clip_id"] for r in all_rows]
    assert len(ids) == len(set(ids)), "Duplicate clip_id detected!"
    assert all(r["text"] for r in all_rows), "Empty clip text detected!"

    num_c = sum(r["chars"] for r in num_rows)
    app_c = sum(r["chars"] for r in app_rows)
    bank_c = sum(r["chars"] for r in bank_rows)
    sent_c = sum(r["chars"] for r in sent_rows)
    curr_c = sum(r["chars"] for r in curr_rows)
    total_c = num_c + app_c + bank_c + sent_c + curr_c

    rate = spec["pricing_inr_per_10k_chars_ex_gst"][spec["model"]]
    gst = spec["gst_rate"]
    cost_ex = total_c * rate / 10000.0
    cost_inc = cost_ex * (1.0 + gst)

    print(f"lang={spec['language_code']} model={spec['model']} speaker={spec['speaker']} mode={args.mode}")
    print(f"  numbers:    {len(num_rows):4d} clips, {num_c:6d} chars")
    print(f"  upi_apps:   {len(app_rows):4d} clips, {app_c:6d} chars ({len(get_upi_apps(spec))} apps × Cr/Dr)")
    print(f"  banks:      {len(bank_rows):4d} clips, {bank_c:6d} chars ({len(get_banks(spec))} banks × Cr/Dr)")
    print(f"  sentences:  {len(sent_rows):4d} clips, {sent_c:6d} chars")
    print(f"  currencies: {len(curr_rows):4d} clips, {curr_c:6d} chars")
    print(f"  TOTAL:      {len(all_rows):4d} clips, {total_c:6d} chars")
    print(f"  Est. cost (INR {rate:.0f}/10k): INR {cost_ex:.2f} ex-GST / INR {cost_inc:.2f} incl. 18% GST")
    print(f"  Est. generation time @100 rpm: ~{len(all_rows)/100:.1f} min")

    if args.write:
        out = ROOT / "manifests" / f"{args.lang}_tier2_{args.mode}.csv"
        out.parent.mkdir(parents=True, exist_ok=True)
        with out.open("w", encoding="utf-8", newline="\n") as f:
            w = csv.DictWriter(f, fieldnames=["clip_id", "role", "text", "intonation", "tier", "chars"])
            w.writeheader()
            w.writerows(all_rows)
        print(f"Wrote {out}")


if __name__ == "__main__":
    main()
