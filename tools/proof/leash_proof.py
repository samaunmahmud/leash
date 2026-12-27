#!/usr/bin/env python3
"""Reference implementation of Leash's proof format (docs/signed-mandates.md), written before the Java and
TypeScript versions and sharing no code with them, so the three can be checked against each other.

    pip install cryptography
    python3 leash_proof.py verify leash-proof.json      # check a proof downloaded from the dashboard

It shares nothing with the app: no Leash server, no database, no JavaScript. make_fixture.py uses it to write the
worked examples that the Java and TypeScript tests both read.
"""
import base64
import hashlib
import json
import sys
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature

FORMAT = "leash.proof.v1"
# One prefix per kind of thing that gets hashed or signed, so bytes made for one purpose can't be passed off as another.
D_GENESIS = "leash.genesis.v1"
D_MANDATE = "leash.mandate.v1"
D_RECEIPT = "leash.receipt.v1"
D_SIGN_MANDATE = "leash.mandate-signature.v1"
D_SIGN_TUG = "leash.tug-answer.v1"

MAX_INT = 2**53 - 1  # the largest integer JavaScript holds exactly
P256_ORDER = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551

SEVERITY = {"APPROVE": 0, "TUG": 1, "BLOCK": 2}
FORCES = {
    "AGENT_REVOKED": "BLOCK", "MANDATE_INACTIVE": "BLOCK", "WRONG_MANDATE": "BLOCK", "CURRENCY_MISMATCH": "BLOCK",
    "INVALID_AMOUNT": "BLOCK", "MERCHANT_BLOCKED": "BLOCK", "MERCHANT_NOT_ALLOWED": "BLOCK",
    "CATEGORY_BLOCKED": "BLOCK", "CATEGORY_NOT_ALLOWED": "BLOCK", "OVER_PURCHASE_MAX": "BLOCK",
    "OVER_LENGTH": "BLOCK", "VELOCITY_LIMIT": "BLOCK", "OVER_SLACK": "TUG", "QUIET_HOURS": "TUG",
    "MANDATE_CHANGED": "TUG", "PROMPT_INJECTION": "BLOCK", "LOOKALIKE_MERCHANT": "BLOCK", "TASK_MISMATCH": "TUG",
    "PRICE_SPIKE": "TUG", "DUPLICATE_REQUEST": "TUG", "AI_RISK_HIGH": "BLOCK", "AI_RISK_MEDIUM": "TUG",
}


# ── Canonical JSON: RFC 8785, restricted to integers ─────────────────────────────────────────────────────────

def utf16(s):
    """Sort key: RFC 8785 orders by UTF-16 code unit, which is not code point order once emoji are involved."""
    return s.encode("utf-16-be")  # raises on a lone surrogate


def canon(v):
    if v is None or isinstance(v, bool):
        return {None: "null", True: "true", False: "false"}[v]
    if isinstance(v, int):
        if abs(v) > MAX_INT:
            raise ValueError("integer out of range")
        return str(v)
    if isinstance(v, str):
        utf16(v)
        return json.dumps(v, ensure_ascii=False)
    if isinstance(v, list):
        return "[" + ",".join(canon(x) for x in v) + "]"
    if isinstance(v, dict):
        return "{" + ",".join(canon(k) + ":" + canon(v[k]) for k in sorted(v, key=utf16)) + "}"
    raise ValueError(f"{type(v).__name__} is not allowed in canonical JSON")


def parse_canonical(text):
    """Parses, and refuses anything that isn't already in canonical form (duplicate keys, spaces, 1.0, ...)."""
    v = json.loads(text)
    if canon(v) != text:
        raise ValueError("not canonical")
    return v


def digest(domain, *parts):
    return hashlib.sha256(domain.encode() + b"\0" + b"".join(parts)).hexdigest()


def genesis(chain_id):
    return digest(D_GENESIS, chain_id.encode())


def mandate_hash(text):
    return digest(D_MANDATE, text.encode())


def receipt_hash(prev, body):
    return digest(D_RECEIPT, bytes.fromhex(prev), body.encode())


def mandate_terms(m):
    """The mandate as signed: every field, sets sorted, times as HH:MM."""
    def names(xs):
        return sorted({x.strip().lower() for x in xs or [] if x.strip()}, key=utf16)
    return {
        "active": m["active"], "agentId": m["agentId"], "allowedCategories": names(m["allowedCategories"]),
        "allowedMerchants": names(m["allowedMerchants"]), "autoApproveUpToMinor": m["autoApproveUpToMinor"],
        "blockedCategories": names(m["blockedCategories"]), "blockedMerchants": names(m["blockedMerchants"]),
        "currency": m["currency"].upper(), "id": m["id"], "maxPurchasesPerHour": m["maxPurchasesPerHour"],
        "name": m["name"], "perPurchaseMaxMinor": m["perPurchaseMaxMinor"], "period": m["period"],
        "periodLimitMinor": m["periodLimitMinor"],
        "quietEnd": m["quietEnd"] and m["quietEnd"][:5], "quietStart": m["quietStart"] and m["quietStart"][:5],
    }


# ── Signatures: ECDSA P-256 with SHA-256, r||s, as WebCrypto makes them ──────────────────────────────────────

def mandate_statement(chain, anchor_seq, anchor_hash, m_hash):
    return D_SIGN_MANDATE.encode() + b"\0" + canon(
        {"anchorHash": anchor_hash, "anchorSeq": anchor_seq, "chain": chain, "mandateHash": m_hash}).encode()


def tug_statement(chain, entry_id, decision_hash, answer):
    return D_SIGN_TUG.encode() + b"\0" + canon(
        {"answer": answer, "chain": chain, "decisionHash": decision_hash, "entryId": entry_id}).encode()


def key_id(spki_b64):
    return hashlib.sha256(base64.b64decode(spki_b64, validate=True)).hexdigest()


def signature_ok(spki_b64, sig_b64, message):
    try:
        key = serialization.load_der_public_key(base64.b64decode(spki_b64, validate=True))
        if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
            return False
        sig = base64.b64decode(sig_b64, validate=True)
        if len(sig) != 64:
            return False
        r, s = int.from_bytes(sig[:32], "big"), int.from_bytes(sig[32:], "big")
        if not (0 < r < P256_ORDER and 0 < s < P256_ORDER):
            return False
        key.verify(encode_dss_signature(r, s), message, ec.ECDSA(hashes.SHA256()))
        return True
    except (InvalidSignature, ValueError, TypeError):
        return False


# ── The leash rules, restated from the README ────────────────────────────────────────────────────────────────

def rules(m, agent_id, r, spend):
    """Which rule codes must have fired for this request under these terms."""
    if spend["revoked"]:
        return ["AGENT_REVOKED"]
    out = []
    if not m["active"]:
        out.append("MANDATE_INACTIVE")
    if m["agentId"] != agent_id or m["id"] != r["mandateId"]:
        out.append("WRONG_MANDATE")
    if r["amountMinor"] <= 0:
        return out + ["INVALID_AMOUNT"]
    if r["currency"].upper() != m["currency"]:
        return out + ["CURRENCY_MISMATCH"]
    ascii_space = "".join(map(chr, range(33)))
    for value, blocked, allowed, name in (
            (r["merchant"], m["blockedMerchants"], m["allowedMerchants"], "MERCHANT"),
            (r["category"], m["blockedCategories"], m["allowedCategories"], "CATEGORY")):
        v = value.strip(ascii_space).lower()
        if v in blocked:
            out.append(name + "_BLOCKED")
        elif allowed and v not in allowed:
            out.append(name + "_NOT_ALLOWED")
    amount = r["amountMinor"]
    if 0 < m["perPurchaseMaxMinor"] < amount:
        out.append("OVER_PURCHASE_MAX")
    if spend["spentMinor"] + amount > m["periodLimitMinor"]:
        out.append("OVER_LENGTH")
    if 0 < m["maxPurchasesPerHour"] <= spend["lastHour"]:
        out.append("VELOCITY_LIMIT")
    if amount > m["autoApproveUpToMinor"]:
        out.append("OVER_SLACK")
    start, end = m["quietStart"], m["quietEnd"]
    if start and end:
        at = datetime.fromtimestamp(r["requestedAt"] // 1000, timezone.utc).astimezone(ZoneInfo("Europe/London"))
        now = at.strftime("%H:%M")
        if (start <= now < end) if start < end else (now >= start or now < end):
            out.append("QUIET_HOURS")
    return out


# ── The verifier ─────────────────────────────────────────────────────────────────────────────────────────────

def verify(bundle):
    """Returns (problems, summary). Problems are "seq:CODE" strings, in order; an empty list means the proof holds."""
    problems = []
    chain, agent = bundle["chain"]["id"], bundle["agent"]["id"]
    if bundle["format"] != FORMAT:
        problems.append("0:FORMAT")
    mandates = {}
    for h, text in sorted(bundle["mandates"].items()):
        try:
            terms = parse_canonical(text)
            if mandate_hash(text) != h:
                raise ValueError
            mandates[h] = terms
        except ValueError:
            problems.append("0:MANDATE_TEXT")

    at_seq = [genesis(chain)]  # hash at each position; position 0 is the genesis value
    signer, keys, decisions, answers, paid = None, [], {}, {}, set()
    n = dict(decisions=0, autoApproved=0, signedDecisions=0, answers=0, signedAnswers=0)

    for i, e in enumerate(bundle["entries"], start=1):
        def bad(code):
            problems.append(f"{i}:{code}")
        try:
            b = parse_canonical(e["body"])
        except ValueError:
            b = None
            bad("NOT_CANONICAL")
        if e["seq"] != i or (b is not None and b.get("seq") != i):
            bad("SEQUENCE")
        if e["prev"] != at_seq[-1]:
            bad("BROKEN_LINK")
        if receipt_hash(e["prev"], e["body"]) != e["hash"]:
            bad("ALTERED")
        at_seq.append(e["hash"])
        if b is None:
            continue
        try:
            if b["chain"] != chain or b["agentId"] != agent:
                bad("WRONG_CHAIN")
            kind = b["type"]
            if kind == "MANDATE_SIGNED":
                anchor = b["anchorSeq"]
                anchored = 0 <= anchor < i and at_seq[anchor] == b["anchorHash"]
                if not anchored:
                    bad("BAD_ANCHOR")
                elif signer and anchor < signer["seq"]:
                    bad("ROLLED_BACK")
                if b["mandateHash"] not in mandates:
                    bad("MANDATE_MISSING")
                msg = mandate_statement(chain, anchor, b["anchorHash"], b["mandateHash"])
                if key_id(b["publicKey"]) == b["keyId"] and signature_ok(b["publicKey"], b["signature"], msg):
                    signer = {"seq": i, "key": b["keyId"], "spki": b["publicKey"], "mandate": b["mandateHash"]}
                    if b["keyId"] not in keys:
                        keys.append(b["keyId"])
                else:
                    bad("BAD_SIGNATURE")
            elif kind == "DECISION":
                n["decisions"] += 1
                if b["entryId"] in decisions:
                    bad("DUPLICATE")
                decisions[b["entryId"]] = {"outcome": b["outcome"], "hash": e["hash"]}
                codes = [r["code"] for r in b["reasons"]]
                if any(SEVERITY[FORCES.get(c, "APPROVE")] > SEVERITY[b["outcome"]] for c in codes):
                    bad("LOOSENED")
                terms = mandates.get(b["mandateHash"])
                if terms is None:
                    bad("MANDATE_MISSING")
                elif set(rules(terms, agent, b["request"], b["spend"])) - set(codes):
                    bad("RULE_SKIPPED")
                if b["outcome"] == "APPROVE":
                    n["autoApproved"] += 1
                if signer and signer["mandate"] == b["mandateHash"]:
                    n["signedDecisions"] += 1
                elif signer and b["outcome"] == "APPROVE":
                    bad("UNSIGNED_APPROVAL")
            elif kind == "TUG_ANSWERED":
                n["answers"] += 1
                d = decisions.get(b["entryId"])
                if d is None or d["outcome"] != "TUG" or d["hash"] != b["decisionHash"]:
                    bad("WRONG_ANSWER")
                if b["entryId"] in answers:
                    bad("DUPLICATE")
                answers[b["entryId"]] = b["answer"]
                if b["signature"] is not None:
                    msg = tug_statement(chain, b["entryId"], b["decisionHash"], b["answer"])
                    if signer and signer["key"] == b["keyId"] and signature_ok(signer["spki"], b["signature"], msg):
                        n["signedAnswers"] += 1
                    else:
                        bad("BAD_SIGNATURE")
            elif kind == "SETTLEMENT":
                d = decisions.get(b["entryId"])
                ok = d and (d["outcome"] == "APPROVE"
                            or d["outcome"] == "TUG" and answers.get(b["entryId"]) == "APPROVED")
                if not ok:
                    bad("UNAUTHORISED_PAYMENT")
                if b["orderId"] is not None:
                    paid.add(b["entryId"])
            else:
                bad("UNKNOWN_TYPE")
        except (KeyError, TypeError, ValueError, AttributeError):
            bad("MALFORMED")
    return problems, {"entries": len(bundle["entries"]), **n, "payments": len(paid), "keys": keys,
                      "headHash": at_seq[-1]}


def main(argv):
    if len(argv) != 3 or argv[1] != "verify":
        print(__doc__)
        return 2
    with open(argv[2], encoding="utf-8") as f:
        problems, s = verify(json.load(f))
    print(f"{s['entries']} receipts, {s['decisions']} decisions ({s['signedDecisions']} under rules signed at the time), "
          f"{s['answers']} tug answers ({s['signedAnswers']} signed), {s['payments']} PayPal orders")
    print("Signing keys:", ", ".join(k[:16] for k in s["keys"]) or "none: nothing here was signed")
    print("Head:", s["headHash"])
    for p in problems:
        print("PROBLEM at receipt", p.replace(":", ": "))
    print("FAILED" if problems else "OK: every receipt is intact, linked and consistent with the rules it cites")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
