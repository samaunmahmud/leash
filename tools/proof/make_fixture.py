#!/usr/bin/env python3
"""Writes testdata/proof-fixture.json: the worked examples the Java and TypeScript tests both check themselves against.

Everything is deterministic (fixed keys, RFC 6979 nonces, seeded random), so running it twice gives the same file.
The keys here are test keys: they sign nothing real.
"""
import base64
import copy
import json
import random
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

import leash_proof as lp

OUT = Path(__file__).resolve().parents[2] / "testdata" / "proof-fixture.json"
T0 = 1794225600000  # Mon 9 Nov 2026 12:00 UTC


class Key:
    def __init__(self, n):
        self.priv = ec.derive_private_key(n, ec.SECP256R1())
        spki = self.priv.public_key().public_bytes(serialization.Encoding.DER,
                                                   serialization.PublicFormat.SubjectPublicKeyInfo)
        self.spki = base64.b64encode(spki).decode()
        self.id = lp.key_id(self.spki)

    def sign(self, msg):
        r, s = decode_dss_signature(self.priv.sign(msg, ec.ECDSA(hashes.SHA256(), deterministic_signing=True)))
        return base64.b64encode(r.to_bytes(32, "big") + s.to_bytes(32, "big")).decode()


OWNER, STRANGER = Key(0xA11CE), Key(0xBADBAD)


def mandate(**over):
    m = {"id": "m-grocery", "agentId": "agent-larder", "name": "Weekly groceries", "currency": "GBP", "period": "WEEK",
         "periodLimitMinor": 6000, "autoApproveUpToMinor": 2500, "perPurchaseMaxMinor": 6000,
         "allowedMerchants": ["tesco", "larder", "sainsbury's"], "blockedMerchants": [],
         "allowedCategories": ["household", "groceries"], "blockedCategories": ["gift cards"],
         "maxPurchasesPerHour": 6, "quietStart": "00:00:00", "quietEnd": "06:00:00", "active": True}
    return {**m, **over}


# ── Canonical JSON ───────────────────────────────────────────────────────────────────────────────────────────

CANON = {
    "scalars": [None, True, False, 0, -1, 1840, lp.MAX_INT, -lp.MAX_INT],
    "empty": {"a": {}, "b": [], "c": ""},
    "keys are sorted": {"b": 1, "a": 2, "B": 3, "10": 4, "9": 5, "": 6},
    "utf-16 order: an emoji key sorts before U+FB33": {"\ufb33": 1, "\U0001f600": 2, "\u20ac": 3, "\u00f6": 4, "\r": 5},
    "escapes": "\b\t\n\f\r\"\\/\u0000\u0001\u001f\u007f\u0080\u2028\u2029",
    "text is not normalised": ["caf\u00e9", "cafe\u0301", "\u00a318.40", "\U0001f415\u200d\U0001f9ba"],
    "looks like html": "<script>alert('x')</script>&amp;",
    "nested": {"z": [{"y": [1, {"x": None}]}], "a": {"c": True, "b": [[], [[]]]}},
}
NOT_CANONICAL = ['{"a": 1}', '{"b":1,"a":2}', '{"a":1,"a":1}', "1.0", "1.5", "1e2", "-0", "9007199254740992",
                 "-9007199254740993", '"\\u00e9"', '"\\/"', '"\\u001F"', '"\\ud800"', '"\\udc00x"', "[1,]", "[1 ]",
                 " 1", "1 ", "", "nul", '{"a":1}{', "NaN", "'a'", '"\\u0008"']


# ── Rules ────────────────────────────────────────────────────────────────────────────────────────────────────

def policy_cases(rng, count):
    shops = ["Larder", " TESCO ", "Tesc0", "Sainsbury's", "Amazon", "\u0130kea"]
    cats = ["groceries", "Household", "gift cards", "electronics"]
    out = []
    while len(out) < count:
        def some(xs, k):
            return rng.sample(xs, rng.randint(0, k))
        limit = rng.choice([2000, 6000, 30000])
        m = mandate(periodLimitMinor=limit, autoApproveUpToMinor=rng.choice([0, 1500, limit]),
                    perPurchaseMaxMinor=rng.choice([0, 2000, limit]), allowedMerchants=some(shops, 4),
                    blockedMerchants=some(shops, 1), allowedCategories=some(cats, 3), blockedCategories=some(cats, 1),
                    maxPurchasesPerHour=rng.choice([0, 1, 3]), active=rng.random() > 0.1)
        m["quietStart"], m["quietEnd"] = rng.choice([(None, None), ("00:00", "06:00"), ("22:30", "07:15"), ("12:00", "12:00")])
        terms = lp.mandate_terms(m)
        # Amounts and times on and around the edges, where two ports would disagree if one used < for <=.
        amount = rng.choice([0, -5, 1, 1500, 1501, 1999, 2000, 2001, limit, limit + 1, rng.randint(1, 9000)])
        at = T0 + rng.choice([0, 1, -1, 59999, 60000]) + 60000 * rng.choice([0, 630, 720, 1080, 1155, 1154, rng.randint(0, 600000)])
        request = {"merchant": rng.choice(shops), "category": rng.choice(cats), "description": "x", "amountMinor": amount,
                   "currency": rng.choice(["GBP"] * 9 + ["EUR"]), "mandateId": rng.choice(["m-grocery"] * 9 + ["m-other"]),
                   "task": None, "reason": None, "sourceUrl": None, "requestedAt": at}
        spend = {"spentMinor": rng.choice([0, 500, max(0, limit - max(amount, 0)), max(0, limit - max(amount, 0) + 1)]),
                 "lastHour": rng.randint(0, 4), "revoked": rng.random() < 0.05}
        out.append({"mandate": terms, "agentId": "agent-larder", "request": request, "spend": spend,
                    "codes": sorted(lp.rules(terms, "agent-larder", request, spend))})
    return out


# ── Chains ───────────────────────────────────────────────────────────────────────────────────────────────────

class Chain:
    def __init__(self, cid="chain-1", agent="agent-larder"):
        self.cid, self.agent, self.entries, self.mandates, self.t = cid, agent, [], {}, T0

    def head(self):
        return (len(self.entries), self.entries[-1]["hash"]) if self.entries else (0, lp.genesis(self.cid))

    def add(self, type_, **fields):
        seq, prev = self.head()
        self.t += 1000
        body = lp.canon({"v": 1, "type": type_, "chain": self.cid, "agentId": self.agent, "seq": seq + 1,
                         "at": self.t, **fields})
        self.entries.append({"seq": seq + 1, "prev": prev, "hash": lp.receipt_hash(prev, body), "body": body})
        return self.entries[-1]["hash"]

    def know(self, m):
        text = lp.canon(lp.mandate_terms(m))
        h = lp.mandate_hash(text)
        self.mandates[h] = text
        return h

    def sign(self, m, key=OWNER, anchor=None):
        h, (seq, head) = self.know(m), anchor or self.head()
        self.add("MANDATE_SIGNED", mandateHash=h, anchorSeq=seq, anchorHash=head, keyId=key.id, publicKey=key.spki,
                 signature=key.sign(lp.mandate_statement(self.cid, seq, head, h)))

    def decide(self, m, entry, amount, outcome, codes=(), merchant="Larder", category="groceries", spent=0):
        return self.add("DECISION", entryId=entry, mandateHash=self.know(m), outcome=outcome,
                        reasons=[{"code": c, "message": c.lower(), "evidence": None} for c in codes],
                        riskExplanation=None, spend={"spentMinor": spent, "lastHour": 0, "revoked": False},
                        request={"merchant": merchant, "category": category, "description": "Milk, eggs \U0001f95a",
                                 "amountMinor": amount, "currency": "GBP", "mandateId": m["id"], "task": "Buy groceries",
                                 "reason": None, "sourceUrl": None, "requestedAt": self.t})

    def answer(self, entry, decision, answer="APPROVED", key=OWNER):
        self.add("TUG_ANSWERED", entryId=entry, decisionHash=decision, answer=answer, keyId=key and key.id,
                 signature=key and key.sign(lp.tug_statement(self.cid, entry, decision, answer)))

    def settle(self, entry, status="PAID", order="5O190127TN364715T", capture="3C679366HH908993F", refund=None):
        self.add("SETTLEMENT", entryId=entry, status=status, orderId=order, captureId=capture, refundId=refund)

    def bundle(self):
        return {"format": lp.FORMAT, "exportedAt": "2026-11-09T12:30:00Z", "agent": {"id": self.agent, "name": "Larder bot"},
                "chain": {"id": self.cid}, "mandates": dict(self.mandates), "entries": copy.deepcopy(self.entries)}


def good():
    c, m = Chain(), mandate()
    c.decide(m, "r0", 900, "APPROVE")                                            # 1: before anything was signed
    c.sign(m)                                                                    # 2
    c.decide(m, "r1", 1840, "APPROVE")                                           # 3
    c.settle("r1")                                                               # 4
    d = c.decide(m, "r2", 3200, "TUG", ["OVER_SLACK"], spent=1840)               # 5
    c.answer("r2", d)                                                            # 6: signed yes
    c.settle("r2", "AWAITING_PAYER", "8AB", None)                                # 7
    c.decide(m, "r3", 50000, "BLOCK", ["CATEGORY_BLOCKED", "OVER_PURCHASE_MAX", "OVER_LENGTH", "OVER_SLACK",
                                       "PROMPT_INJECTION"], category="gift cards", spent=5040)   # 8
    c.settle("r1", "REFUNDED", refund="1JU")                                     # 9
    raised = mandate(autoApproveUpToMinor=3000)
    d = c.decide(raised, "r4", 900, "TUG", ["MANDATE_CHANGED"], spent=3200)      # 10: edited, not yet signed again
    c.answer("r4", d, "DENIED", None)                                            # 11: unsigned no
    c.sign(raised)                                                               # 12
    c.decide(raised, "r5", 2800, "APPROVE", spent=3200)                          # 13
    return c


def rechain(b, start=1):
    """What someone with full write access to the database would do: edit, then recompute every hash after it."""
    prev = lp.genesis(b["chain"]["id"])
    for e in b["entries"]:
        e["prev"], e["hash"] = prev, lp.receipt_hash(prev, e["body"])
        prev = e["hash"]


def edit(b, seq, fn):
    e = b["entries"][seq - 1]
    body = json.loads(e["body"])
    fn(body)
    e["body"] = lp.canon(body)


def attacks():
    """Each returns a bundle someone has interfered with."""
    def on(fn, rehash=False):
        b = good().bundle()
        fn(b)
        if rehash:
            rechain(b)
        return b

    cheaper = lambda b: edit(b, 3, lambda r: r["request"].update(amountMinor=840))
    yield "amount edited", on(cheaper)
    yield "amount edited and every later hash recomputed", on(cheaper, True)
    yield "a refused purchase shown as approved", on(lambda b: edit(b, 8, lambda r: r.update(outcome="APPROVE")), True)
    yield "a reason removed from a refusal", on(lambda b: edit(b, 8, lambda r: r["reasons"].pop(0)), True)
    yield "a receipt deleted", on(lambda b: b["entries"].pop(4))
    yield "two receipts swapped", on(lambda b: b["entries"].insert(3, b["entries"].pop(4)))
    yield "a receipt repeated", on(lambda b: b["entries"].insert(3, copy.deepcopy(b["entries"][2])))
    yield "space added to a receipt", on(lambda b: b["entries"][2].update(body=b["entries"][2]["body"] + " "))
    yield "the signed rules reworded", on(lambda b: b["mandates"].update(
        {h: t.replace('"periodLimitMinor":6000', '"periodLimitMinor":60000') for h, t in b["mandates"].items()}))
    yield "the signed rules left out", on(lambda b: b["mandates"].clear())
    yield "a denied tug answer turned into a yes", on(lambda b: edit(b, 11, lambda r: r.update(answer="APPROVED")))
    yield "another agent's chain", on(lambda b: b["agent"].update(id="agent-office"))
    yield "another chain's id", on(lambda b: b["chain"].update(id="chain-2"))
    yield "an unknown format", on(lambda b: b.update(format="leash.proof.v9"))
    yield "a field missing", on(lambda b: edit(b, 4, lambda r: r.pop("orderId")), True)
    yield "an unknown receipt type", on(lambda b: edit(b, 9, lambda r: r.update(type="NOTE")), True)

    c = good(); c.sign(mandate(periodLimitMinor=600000), STRANGER)
    b = c.bundle(); edit(b, 14, lambda r: r.update(keyId=OWNER.id)); rechain(b)
    yield "a stranger signs in the owner's name", b
    c = good(); c.sign(mandate(), anchor=(2, c.entries[1]["hash"]))
    yield "an old signature brought back", c.bundle()
    c = good(); c.sign(mandate(), anchor=(3, "00" * 32))
    yield "a signature over some other history", c.bundle()
    c = good(); c.decide(mandate(autoApproveUpToMinor=6000), "r6", 2800, "APPROVE", spent=0)
    yield "approved under rules nobody signed", c.bundle()
    c = good(); c.decide(mandate(autoApproveUpToMinor=3000), "r6", 2800, "APPROVE", spent=5500)
    yield "approved past the length", c.bundle()
    c = good(); c.settle("r3")
    yield "paid for a blocked purchase", c.bundle()
    c = good(); c.settle("r4")
    yield "paid after the owner said no", c.bundle()
    c = good(); c.settle("r-unknown")
    yield "paid for something never asked", c.bundle()
    c = good(); d = c.decide(mandate(autoApproveUpToMinor=3000), "r6", 3100, "TUG", ["OVER_SLACK"]); c.answer("r6", d, key=STRANGER)
    yield "a stranger answers a tug", c.bundle()
    c = good(); d5 = c.entries[4]["hash"]; c.decide(mandate(autoApproveUpToMinor=3000), "r6", 3100, "TUG", ["OVER_SLACK"]); c.answer("r6", d5)
    yield "a yes to one purchase used for another", c.bundle()
    c = good(); c.answer("r2", c.entries[4]["hash"])
    yield "a tug answered twice", c.bundle()


def undetectable():
    """Edits that leave a self-consistent file. A bundle alone can't show these; an earlier copy of the head can."""
    b = good().bundle(); b["entries"] = b["entries"][:9]
    yield "the end cut off", b
    b = good().bundle(); edit(b, 13, lambda r: r["request"].update(amountMinor=280)); rechain(b)
    yield "the last receipt edited after the last signature, and rehashed", b


def signature_cases():
    msg = lp.mandate_statement("chain-1", 0, lp.genesis("chain-1"), "ab" * 32)
    sig = base64.b64decode(OWNER.sign(msg))
    b64 = lambda x: base64.b64encode(x).decode()
    p384 = ec.derive_private_key(7, ec.SECP384R1())
    spki384 = b64(p384.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))
    order = lp.P256_ORDER.to_bytes(32, "big")
    off_curve = bytearray(base64.b64decode(OWNER.spki)); off_curve[-1] ^= 1
    cases = [
        ("valid", OWNER.spki, b64(sig), msg), ("other message", OWNER.spki, b64(sig), msg + b"x"),
        ("other key", STRANGER.spki, b64(sig), msg), ("flipped bit", OWNER.spki, b64(sig[:-1] + bytes([sig[-1] ^ 1])), msg),
        ("all zero", OWNER.spki, b64(bytes(64)), msg), ("r is zero", OWNER.spki, b64(bytes(32) + sig[32:]), msg),
        ("r = s = n", OWNER.spki, b64(order + order), msg), ("too short", OWNER.spki, b64(sig[:-1]), msg),
        ("too long", OWNER.spki, b64(sig + b"\0"), msg), ("not base64", OWNER.spki, "not base64!", msg),
        ("empty", OWNER.spki, "", msg), ("DER instead of r||s", OWNER.spki, b64(OWNER.priv.sign(msg, ec.ECDSA(hashes.SHA256(), deterministic_signing=True))), msg),
        ("wrong curve", spki384, b64(sig), msg), ("point off the curve", b64(bytes(off_curve)), b64(sig), msg),
        ("the same words as a tug answer", OWNER.spki, b64(sig), lp.D_SIGN_TUG.encode() + msg[len(lp.D_SIGN_MANDATE):]),
    ]
    return [{"name": n, "publicKey": k, "signature": s, "messageHex": m.hex(), "valid": lp.signature_ok(k, s, m)}
            for n, k, s, m in cases]


def main():
    def judged(name, b):
        problems, summary = lp.verify(b)
        return {"name": name, "bundle": b, "problems": problems, "summary": summary}

    ok = judged("good", good().bundle())
    assert ok["problems"] == [], ok["problems"]
    bad = [judged(n, b) for n, b in attacks()]
    for case in bad:
        assert case["problems"], case["name"]
    quiet = [judged(n, b) for n, b in undetectable()]
    for case in quiet:
        assert not case["problems"], case["name"]
    sigs = signature_cases()
    assert [s["name"] for s in sigs if s["valid"]] == ["valid"]
    for text in NOT_CANONICAL:
        try:
            lp.parse_canonical(text)
        except ValueError:
            continue
        raise AssertionError(text)

    tricky = [mandate(), mandate(name="\u00a330 \u201cgifts\u201d \U0001f381", quietStart=None, quietEnd=None, active=False,
                                 allowedMerchants=["\U0001f600 Shop", "\ufb33 Shop", " Zed ", "zed", "\u00c9clair", "", "\u0130kea"],
                                 blockedMerchants=['Quote"s', "back\\slash"], currency="gbp")]
    fixture = {
        "about": "Written by tools/proof/make_fixture.py. Don't edit by hand.",
        "canon": [{"name": n, "value": v, "canonical": lp.canon(v), "utf8Hex": lp.canon(v).encode().hex()} for n, v in CANON.items()],
        "notCanonical": NOT_CANONICAL,
        "mandates": [{"mandate": m, "canonical": lp.canon(lp.mandate_terms(m)),
                      "hash": lp.mandate_hash(lp.canon(lp.mandate_terms(m)))} for m in tricky],
        "genesis": {"chain": "chain-1", "hash": lp.genesis("chain-1")},
        "statements": {
            "mandate": {"chain": "chain-1", "anchorSeq": 4, "anchorHash": "0f" * 32, "mandateHash": "ab" * 32,
                        "hex": lp.mandate_statement("chain-1", 4, "0f" * 32, "ab" * 32).hex()},
            "tug": {"chain": "chain-1", "entryId": "r2", "decisionHash": "cd" * 32, "answer": "APPROVED",
                    "hex": lp.tug_statement("chain-1", "r2", "cd" * 32, "APPROVED").hex()}},
        "signatures": sigs,
        "policy": policy_cases(random.Random(8785), 300),
        "good": ok, "attacks": bad, "undetectable": quiet,
    }
    OUT.write_text(json.dumps(fixture, indent=1, ensure_ascii=True) + "\n", encoding="utf-8")
    print(f"{OUT.name}: {len(bad)} attacks, {len(fixture['policy'])} rule cases, {len(sigs)} signatures")
    for case in bad:
        print(f"  {case['name']}: {', '.join(case['problems'])}")


if __name__ == "__main__":
    main()
