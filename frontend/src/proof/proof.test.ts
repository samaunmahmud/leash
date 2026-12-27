import { describe, expect, it } from "vitest";
import raw from "../../../testdata/proof-fixture.json?raw";
import type { LeashCard, LedgerEntry, Mandate, MandateInput } from "../types";
import { canon, parseCanonical } from "./canon";
import { genesis, mandateHash, mandateStatement, savedAsWritten, terms, toHex, tugStatement, fromHex, receiptHash, type Bundle } from "./proofs";
import { rulesThatFire, type Asked, type Spend } from "./rules";
import { signatureValid } from "./signatures";
import { readBundle, verify, type Summary } from "./verify";
import { ownerKeyOrNew, type KeyStore, type OwnerKey } from "./keys";
import { signAnswer, signMandate } from "./sign";
import { compareLedger, sinceLastTime } from "./memory";
import { PROBLEM, describe as words } from "./words";

// The worked examples tools/proof/make_fixture.py wrote. The Java tests read the same file.
interface Case { name: string; bundle: Bundle; problems: string[]; summary: Summary }
const fx = JSON.parse(raw) as {
  canon: { name: string; value: unknown; canonical: string; utf8Hex: string }[];
  notCanonical: string[];
  mandates: { mandate: Mandate; canonical: string; hash: string }[];
  genesis: { chain: string; hash: string };
  statements: {
    mandate: { chain: string; anchorSeq: number; anchorHash: string; mandateHash: string; hex: string };
    tug: { chain: string; entryId: string; decisionHash: string; answer: string; hex: string };
  };
  signatures: { name: string; publicKey: string; signature: string; messageHex: string; valid: boolean }[];
  policy: { mandate: Mandate; agentId: string; request: Asked; spend: Spend; codes: string[] }[];
  good: Case; attacks: Case[]; undetectable: Case[];
};

describe("against the Python reference", () => {
  it.each(fx.canon)("canonical bytes: $name", (c) => {
    expect(canon(c.value)).toBe(c.canonical);
    expect(toHex(new TextEncoder().encode(canon(c.value)))).toBe(c.utf8Hex);
  });
  it.each(fx.notCanonical)("refuses [%s]", (text) => expect(() => parseCanonical(text)).toThrow());

  it("mandates hash the same", async () => {
    for (const c of fx.mandates) {
      // The browser never tidies names itself: it gets them tidied from the API. savedAsWritten covers the rest.
      const tidy = JSON.parse(c.canonical) as Mandate;
      expect(terms({ ...tidy, quietStart: c.mandate.quietStart, quietEnd: c.mandate.quietEnd })).toBe(c.canonical);
      expect(await mandateHash(c.canonical)).toBe(c.hash);
      expect(savedAsWritten({ ...c.mandate, sourceText: null } as unknown as MandateInput, tidy)).toBe(true);
    }
  });
  it("signed statements are the same bytes", async () => {
    expect(await genesis(fx.genesis.chain)).toBe(fx.genesis.hash);
    const { mandate: m, tug: t } = fx.statements;
    expect(toHex(mandateStatement(m.chain, m.anchorSeq, m.anchorHash, m.mandateHash))).toBe(m.hex);
    expect(toHex(tugStatement(t.chain, t.entryId, t.decisionHash, t.answer))).toBe(t.hex);
  });
  it.each(fx.signatures)("signature: $name", async (s) => {
    expect(await signatureValid(s.publicKey, s.signature, fromHex(s.messageHex))).toBe(s.valid);
  });
  it("the rules fire on the same 300 requests", () => {
    for (const p of fx.policy) expect(rulesThatFire(p.mandate, p.agentId, p.request, p.spend).sort(), JSON.stringify(p)).toEqual(p.codes);
  });
  it.each([fx.good, ...fx.attacks, ...fx.undetectable])("same verdict: $name", async (c) => {
    const r = await verify(c.bundle);
    expect(r.problems.map((p) => `${p.seq}:${p.code}`)).toEqual(c.problems);
    expect(r.summary).toEqual(c.summary);
    for (const p of r.problems) expect(PROBLEM[p.code]).toBeTruthy();
  });
});

describe("edits a file can't show", () => {
  const last = fx.good.bundle.entries[fx.good.bundle.entries.length - 1];
  const seen = { chain: fx.good.bundle.chain.id, seq: last.seq, hash: last.hash };
  it("show to a browser that remembers the last hash", () => {
    expect(fx.undetectable.map((c) => sinceLastTime(c.bundle, seen))).toEqual(["CUT_SHORT", "REWRITTEN"]);
    expect(sinceLastTime(fx.good.bundle, seen)).toBe("SAME");
    expect(sinceLastTime(fx.good.bundle, null)).toBe("FIRST");
    expect(sinceLastTime(fx.good.bundle, { ...seen, chain: "other" })).toBe("REPLACED");
  });
});

describe("a file from anywhere", () => {
  it("is refused in words unless it has the right shape", () => {
    for (const t of ["", "hello", "null", "[]", "{}", JSON.stringify({ ...fx.good.bundle, entries: [1] })]) {
      expect(() => readBundle(t)).toThrow("isn't a Leash proof file");
    }
    expect(readBundle(JSON.stringify(fx.good.bundle)).entries).toHaveLength(13);
  });
  it("never crashes the checker or the wording, whatever types the fields have", async () => {
    const junk = [null, 7, "x", [], {}, true];
    for (const e of fx.good.bundle.entries) {
      const body = JSON.parse(e.body) as Record<string, unknown>;
      for (const k of Object.keys(body)) {
        for (const v of junk) {
          const text = canon({ ...body, [k]: v });
          if (text === e.body) continue;
          const r = await verify({ ...fx.good.bundle, entries: [{ ...e, body: text }] });
          expect(r.problems.length).toBeGreaterThan(0);
          words(r.receipts[0]);
        }
      }
    }
  });
});

const memoryStore = (): KeyStore => {
  let kept: OwnerKey | null = null;
  return { get: async () => kept, add: async (k) => (kept ??= k) };
};

const card = async (m: Mandate): Promise<LeashCard> => ({
  agent: { id: m.agentId, name: "Larder bot", kind: "grocery", revoked: false, revokedAt: null, createdAt: "" },
  mandate: m, sourceText: null,
  proof: { state: "UNSIGNED", keyId: null, signedAt: null, chainId: "c", headSeq: 0, headHash: await genesis("c") },
});

describe("signing in the browser", () => {
  const mandate = fx.mandates[0].mandate;

  it("makes one key, keeps it, and can't export it", async () => {
    const store = memoryStore();
    const key = await ownerKeyOrNew(store);
    expect((await ownerKeyOrNew(store)).keyId).toBe(key.keyId);
    await expect(crypto.subtle.exportKey("pkcs8", key.privateKey)).rejects.toThrow();
  });
  it("won't sign with a key that can't be kept", async () => {
    const broken: KeyStore = { get: async () => null, add: async () => { throw new Error("denied"); } };
    await expect(ownerKeyOrNew(broken)).rejects.toThrow("wouldn't save");
  });
  it("signs the rules on the card", async () => {
    const key = await ownerKeyOrNew(memoryStore());
    const c = await card(mandate);
    const s = await signMandate(c, key);
    expect(await signatureValid(s.publicKey, s.signature, mandateStatement("c", 0, c.proof!.headHash!, s.mandateHash))).toBe(true);
  });
  it("notices a server that saved something else", () => {
    const input = { ...mandate, sourceText: null } as unknown as MandateInput;
    const saved = JSON.parse(fx.mandates[0].canonical) as Mandate;
    expect(savedAsWritten(input, saved)).toBe(true);
    expect(savedAsWritten(input, { ...saved, periodLimitMinor: 60000 })).toBe(false);
    expect(savedAsWritten(input, { ...saved, blockedCategories: [] })).toBe(false);
    expect(savedAsWritten(input, { ...saved, quietStart: null, quietEnd: null })).toBe(false);
  });
  it("won't sign a yes when the receipt describes another purchase", async () => {
    const key = await ownerKeyOrNew(memoryStore());
    const e = fx.good.bundle.entries[4];
    const b = JSON.parse(e.body);
    const shown = { request: { ...b.request, id: b.entryId, agentId: b.agentId }, decision: { requestId: b.entryId, outcome: "TUG", reasons: [] } } as LedgerEntry;
    const s = await signAnswer(shown, [e], key, "APPROVED");
    expect(await signatureValid(key.publicKey, s.signature, tugStatement("chain-1", "r2", e.hash, "APPROVED"))).toBe(true);

    const dearer = canon({ ...b, request: { ...b.request, amountMinor: 320000 } });
    const swapped = { ...e, body: dearer, hash: await receiptHash(e.prev, dearer) };
    await expect(signAnswer(shown, [swapped], key, "APPROVED")).rejects.toThrow("doesn't match");
    await expect(signAnswer(shown, [{ ...e, hash: "00".repeat(32) }], key, "APPROVED")).rejects.toThrow("doesn't match");
    await expect(signAnswer(shown, [], key, "APPROVED")).rejects.toThrow("no receipt");
  });
});

describe("the ledger against its receipts", () => {
  it("finds rows that were edited, and counts rows with no receipt", async () => {
    const { receipts } = await verify(fx.good.bundle);
    const b = receipts[2].body as unknown as { request: LedgerEntry["request"] };
    const row = (over: object): LedgerEntry => ({ request: { ...b.request, id: "r1", ...over }, decision: { requestId: "r1", outcome: "APPROVE", reasons: [] }, paypalOrderId: "5O190127TN364715T" });
    expect(compareLedger([row({}), row({ id: "seed-1" })], receipts)).toEqual({ matching: 1, different: [], withoutReceipt: 1 });
    expect(compareLedger([row({ amountMinor: 840 })], receipts).different).toEqual(["r1"]);
    expect(compareLedger([{ ...row({}), paypalOrderId: "OTHER" }], receipts).different).toEqual(["r1"]);
  });
});
