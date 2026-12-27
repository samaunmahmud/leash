import type { Mandate, Outcome } from "../types";
import { FORCES } from "../lib/decision";
import { parseCanonical, type Json } from "./canon";
import { FORMAT, genesis, mandateHash, mandateStatement, receiptHash, tugStatement, type Bundle } from "./proofs";
import { rulesThatFire, type Asked, type Spend } from "./rules";
import { keyIdOf, signatureValid } from "./signatures";

// Checks a proof from the first receipt to the last, in this browser. Nothing here asks Leash anything: asking the
// server whether its own records are honest wouldn't be much of a check. Same steps, in the same order, as
// ProofVerifier.java and tools/proof/leash_proof.py, and the shared fixture holds all three to the same answers.

export interface Problem {
  /** The receipt it's about; 0 for the file as a whole. */
  seq: number;
  code: string;
}

export interface Summary {
  entries: number;
  decisions: number;
  autoApproved: number;
  signedDecisions: number;
  answers: number;
  signedAnswers: number;
  payments: number;
  keys: string[];
  headHash: string;
}

export interface Receipt {
  seq: number;
  hash: string;
  /** Null when the text couldn't be read at all. */
  body: Fields | null;
}

export interface Report {
  problems: Problem[];
  summary: Summary;
  receipts: Receipt[];
}

export type Fields = { [key: string]: Json };

const SEVERITY: Record<Outcome, number> = { APPROVE: 0, TUG: 1, BLOCK: 2 };

// A proof can come from anyone, so every field is checked before it's used. A wrong type throws, and the receipt is
// reported as malformed.
function field(o: Fields, key: string): Json {
  if (!Object.hasOwn(o, key)) throw new Error(`Missing ${key}`);
  return o[key];
}
function text(o: Fields, key: string): string {
  const v = field(o, key);
  if (typeof v !== "string") throw new Error(`${key} isn't text`);
  return v;
}
const textOrNull = (o: Fields, key: string) => (field(o, key) === null ? null : text(o, key));
function int(o: Fields, key: string): number {
  const v = field(o, key);
  if (typeof v !== "number") throw new Error(`${key} isn't a number`);
  return v;
}
function bool(o: Fields, key: string): boolean {
  const v = field(o, key);
  if (typeof v !== "boolean") throw new Error(`${key} isn't true or false`);
  return v;
}
function object(v: Json): Fields {
  if (v === null || typeof v !== "object" || Array.isArray(v)) throw new Error("Expected an object");
  return v;
}
function list(o: Fields, key: string): Json[] {
  const v = field(o, key);
  if (!Array.isArray(v)) throw new Error(`${key} isn't a list`);
  return v;
}
const names = (o: Fields, key: string) => list(o, key).map((x) => {
  if (typeof x !== "string") throw new Error(`${key} holds something other than text`);
  return x;
});

export function mandateFrom(t: Fields): Mandate {
  return {
    id: text(t, "id"), agentId: text(t, "agentId"), name: text(t, "name"), currency: text(t, "currency"),
    period: text(t, "period") as Mandate["period"], periodLimitMinor: int(t, "periodLimitMinor"),
    autoApproveUpToMinor: int(t, "autoApproveUpToMinor"), perPurchaseMaxMinor: int(t, "perPurchaseMaxMinor"),
    allowedMerchants: names(t, "allowedMerchants"), blockedMerchants: names(t, "blockedMerchants"),
    allowedCategories: names(t, "allowedCategories"), blockedCategories: names(t, "blockedCategories"),
    maxPurchasesPerHour: int(t, "maxPurchasesPerHour"), quietStart: textOrNull(t, "quietStart"),
    quietEnd: textOrNull(t, "quietEnd"), active: bool(t, "active"),
  };
}

const asked = (r: Fields): Asked => ({
  merchant: text(r, "merchant"), category: text(r, "category"), amountMinor: int(r, "amountMinor"),
  currency: text(r, "currency"), mandateId: text(r, "mandateId"), requestedAt: int(r, "requestedAt"),
});
const spent = (s: Fields): Spend => ({ spentMinor: int(s, "spentMinor"), lastHour: int(s, "lastHour"), revoked: bool(s, "revoked") });

/** Turns a file someone opened into a Bundle, or throws a sentence worth showing. */
export function readBundle(fileText: string): Bundle {
  const notOne = "This isn't a Leash proof file.";
  let v: Bundle;
  try {
    v = JSON.parse(fileText) as Bundle;
  } catch {
    throw new Error(`${notOne} It isn't valid JSON.`);
  }
  const isObject = (x: unknown) => typeof x === "object" && x !== null && !Array.isArray(x);
  const ok = isObject(v) && typeof v.format === "string" && isObject(v.agent) && typeof v.agent.id === "string"
    && isObject(v.chain) && typeof v.chain.id === "string" && isObject(v.mandates)
    && Object.values(v.mandates).every((x) => typeof x === "string") && Array.isArray(v.entries)
    && v.entries.every((e) => isObject(e) && typeof e.seq === "number" && typeof e.prev === "string"
      && typeof e.hash === "string" && typeof e.body === "string");
  if (!ok) throw new Error(notOne);
  return { ...v, exportedAt: String(v.exportedAt ?? ""), agent: { id: v.agent.id, name: String(v.agent.name ?? v.agent.id) } };
}

export async function verify(bundle: Bundle): Promise<Report> {
  const problems: Problem[] = [];
  const chain = bundle.chain.id;
  const agent = bundle.agent.id;
  if (bundle.format !== FORMAT) problems.push({ seq: 0, code: "FORMAT" });

  const mandates = new Map<string, Mandate>();
  for (const hash of Object.keys(bundle.mandates).sort()) {
    try {
      const m = mandateFrom(object(parseCanonical(bundle.mandates[hash])));
      if ((await mandateHash(bundle.mandates[hash])) !== hash) throw new Error("hash");
      mandates.set(hash, m);
    } catch {
      problems.push({ seq: 0, code: "MANDATE_TEXT" });
    }
  }

  const hashAt = [await genesis(chain)]; // hashAt[n] is receipt n's hash; 0 is where the chain starts
  let signer: { seq: number; keyId: string; publicKey: string; mandate: string } | null = null;
  const keys: string[] = [];
  const decisions = new Map<string, { outcome: Outcome; hash: string }>();
  const answers = new Map<string, string>();
  const paid = new Set<string>();
  const receipts: Receipt[] = [];
  const n = { decisions: 0, autoApproved: 0, signedDecisions: 0, answers: 0, signedAnswers: 0 };

  for (const [index, e] of bundle.entries.entries()) {
    const seq = index + 1;
    const bad = (code: string) => problems.push({ seq, code });
    let b: Fields | null = null;
    try {
      b = object(parseCanonical(e.body));
    } catch {
      bad("NOT_CANONICAL");
    }
    if (e.seq !== seq || (b && b.seq !== seq)) bad("SEQUENCE");
    if (e.prev !== hashAt[index]) bad("BROKEN_LINK");
    if ((await receiptHash(e.prev, e.body).catch(() => "")) !== e.hash) bad("ALTERED");
    hashAt.push(e.hash);
    receipts.push({ seq, hash: e.hash, body: b });
    if (!b) continue;

    try {
      if (text(b, "chain") !== chain || text(b, "agentId") !== agent) bad("WRONG_CHAIN");
      switch (text(b, "type")) {
        case "MANDATE_SIGNED": {
          const anchor = int(b, "anchorSeq");
          const anchorHash = text(b, "anchorHash");
          const mandate = text(b, "mandateHash");
          if (anchor < 0 || anchor >= seq || hashAt[anchor] !== anchorHash) bad("BAD_ANCHOR");
          else if (signer && anchor < signer.seq) bad("ROLLED_BACK");
          if (!mandates.has(mandate)) bad("MANDATE_MISSING");
          const publicKey = text(b, "publicKey");
          const keyId = text(b, "keyId");
          if ((await keyIdOf(publicKey)) === keyId
            && (await signatureValid(publicKey, text(b, "signature"), mandateStatement(chain, anchor, anchorHash, mandate)))) {
            signer = { seq, keyId, publicKey, mandate };
            if (!keys.includes(keyId)) keys.push(keyId);
          } else bad("BAD_SIGNATURE");
          break;
        }
        case "DECISION": {
          n.decisions++;
          const entryId = text(b, "entryId");
          const outcome = text(b, "outcome") as Outcome;
          if (!Object.hasOwn(SEVERITY, outcome)) throw new Error("Unknown outcome");
          if (decisions.has(entryId)) bad("DUPLICATE");
          decisions.set(entryId, { outcome, hash: e.hash });
          const codes = list(b, "reasons").map((r) => text(object(r), "code"));
          if (codes.some((c) => Object.hasOwn(FORCES, c) && SEVERITY[FORCES[c]] > SEVERITY[outcome])) bad("LOOSENED");
          const hash = text(b, "mandateHash");
          const m = mandates.get(hash);
          if (!m) bad("MANDATE_MISSING");
          else if (rulesThatFire(m, agent, asked(object(field(b, "request"))), spent(object(field(b, "spend")))).some((c) => !codes.includes(c))) {
            bad("RULE_SKIPPED");
          }
          if (outcome === "APPROVE") n.autoApproved++;
          if (signer?.mandate === hash) n.signedDecisions++;
          else if (signer && outcome === "APPROVE") bad("UNSIGNED_APPROVAL");
          break;
        }
        case "TUG_ANSWERED": {
          n.answers++;
          const entryId = text(b, "entryId");
          const decisionHash = text(b, "decisionHash");
          const answer = text(b, "answer");
          const d = decisions.get(entryId);
          if (d?.outcome !== "TUG" || d.hash !== decisionHash) bad("WRONG_ANSWER");
          if (answers.has(entryId)) bad("DUPLICATE");
          answers.set(entryId, answer);
          const signature = textOrNull(b, "signature");
          if (signature !== null) {
            if (signer && signer.keyId === textOrNull(b, "keyId")
              && (await signatureValid(signer.publicKey, signature, tugStatement(chain, entryId, decisionHash, answer)))) n.signedAnswers++;
            else bad("BAD_SIGNATURE");
          }
          break;
        }
        case "SETTLEMENT": {
          const entryId = text(b, "entryId");
          const d = decisions.get(entryId);
          const allowed = d?.outcome === "APPROVE" || (d?.outcome === "TUG" && answers.get(entryId) === "APPROVED");
          if (!allowed) bad("UNAUTHORISED_PAYMENT");
          if (textOrNull(b, "orderId") !== null) paid.add(entryId);
          break;
        }
        default:
          bad("UNKNOWN_TYPE");
      }
    } catch {
      bad("MALFORMED");
    }
  }
  return {
    problems,
    receipts,
    summary: { entries: bundle.entries.length, ...n, payments: paid.size, keys, headHash: hashAt[hashAt.length - 1] },
  };
}
