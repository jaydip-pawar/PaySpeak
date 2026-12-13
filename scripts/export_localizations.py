#!/usr/bin/env python3
"""
Exports all 7 PaySpeak Android string localization files into a single UTF-8 (with BOM)
spreadsheet-ready CSV for external translation review:
    docs/payspeak_localizations_all_languages.csv

Usage:
    python3 scripts/export_localizations.py
"""
from __future__ import annotations

import csv
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
RES_DIR = ROOT / "app" / "src" / "main" / "res"
OUT_CSV = ROOT / "docs" / "payspeak_localizations_all_languages.csv"

LANG_DIRS = [
    ("en", "values"),
    ("hi", "values-hi"),
    ("mr", "values-mr"),
    ("gu", "values-gu"),
    ("bn", "values-bn"),
    ("kn", "values-kn"),
    ("te", "values-te"),
]


def load_strings(xml_path: Path) -> tuple[list[str], dict[str, str]]:
    tree = ET.parse(xml_path)
    order: list[str] = []
    mapping: dict[str, str] = {}
    for el in tree.getroot().findall("string"):
        name = el.attrib["name"]
        value = "".join(el.itertext())
        order.append(name)
        mapping[name] = value
    return order, mapping


def main() -> None:
    en_order, en_map = load_strings(RES_DIR / "values" / "strings.xml")
    lang_maps: dict[str, dict[str, str]] = {"en": en_map}
    for code, folder in LANG_DIRS[1:]:
        _, mapping = load_strings(RES_DIR / folder / "strings.xml")
        lang_maps[code] = mapping

    OUT_CSV.parent.mkdir(parents=True, exist_ok=True)
    # UTF-8 with BOM so Excel, Google Sheets, and Apple Numbers display all 6 Indic scripts cleanly
    with OUT_CSV.open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["key", "en", "hi", "mr", "gu", "bn", "kn", "te"])
        for key in en_order:
            writer.writerow([key] + [lang_maps[code].get(key, "") for code, _ in LANG_DIRS])

    print(f"Exported {len(en_order)} keys x {len(LANG_DIRS)} languages -> {OUT_CSV}")


if __name__ == "__main__":
    main()
