"""Server-side defense-in-depth PII scrubber & structural fingerprinting."""

import hashlib
import re

OTP_NEAR_CODE_RE = re.compile(
    r"(?i)(\b(?:otp|one\s+time\s+password|verification\s+code|passcode|mpin|pin)\b[^\d]{0,18})(\d{4,8})\b"
)
CODE_BEFORE_OTP_RE = re.compile(
    r"(?i)\b(\d{4,8})(\s+is\s+(?:your\s+)?(?:the\s+)?(?:otp|one\s+time\s+password|verification\s+code)\b)"
)
ACCOUNT_MASK_RE = re.compile(
    r"(?i)(\b(?:a/c|a/v|acct|account|card)\s*(?:no\.?|number|#)?\s*)(?:[xX*]{1,6}\d{3,6}|\d{6,18})"
)
STANDALONE_X_ACCOUNT_RE = re.compile(r"(?i)\b[xX*]{1,4}\d{4}\b")
EMAIL_RE = re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")
UPI_VPA_RE = re.compile(r"\b[A-Za-z0-9._-]{2,}@([A-Za-z0-9]{2,20})\b")
LONG_REF_RE = re.compile(r"(?<![.,\d])(?:\+91[\s-]?)?\b\d{8,18}\b(?![.,\d])")
NUM_NORM_RE = re.compile(r"\d+(?:,\d+)*(?:\.\d{1,2})?")


def scrub_text(raw: str) -> str:
    if not raw:
        return ""
    out = raw.strip()
    out = OTP_NEAR_CODE_RE.sub(r"\g<1>000000", out)
    out = CODE_BEFORE_OTP_RE.sub(r"000000\g<2>", out)
    out = EMAIL_RE.sub("user@example.com", out)
    out = UPI_VPA_RE.sub(r"user@\g<1>", out)
    out = ACCOUNT_MASK_RE.sub(r"\g<1>XX0000", out)
    out = STANDALONE_X_ACCOUNT_RE.sub("XX0000", out)
    out = LONG_REF_RE.sub("000000000000", out)
    return out[:600]


def scrub_source_identifier(identifier: str) -> str:
    trimmed = (identifier or "").strip()
    if not trimmed:
        return ""
    digits = "".join(ch for ch in trimmed if ch.isdigit())
    if len(digits) >= 10 and "." not in trimmed:
        return "PERSONAL_PHONE"
    return trimmed[:80]


def structural_fingerprint(report_type: str, source: str, scrubbed_text: str) -> str:
    """Computes a structural hash by normalizing digits so identical bank templates deduplicate cleanly."""
    skeleton = NUM_NORM_RE.sub("<N>", scrubbed_text.lower())
    skeleton = re.sub(r"\s+", " ", skeleton).strip()
    payload = f"{report_type}|{source}|{skeleton}".encode("utf-8")
    return hashlib.sha256(payload).hexdigest()[:24]
