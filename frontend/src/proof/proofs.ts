import type { Mandate, MandateInput } from "../types";
import { canon } from "./canon";

// What gets hashed and what gets signed. Mirrors com.leash.proof.Proofs; the format is in docs/signed-mandates.md.
// Every hash and signature starts with a label saying what it's for, so one can't be replayed as another.

export const FORMAT = "leash.proof.v1";

export interface BundleEntry {
  seq: number;
  prev: string;
  hash: string;
  /** The exact text that was hashed, not nested JSON, so re-formatting a proof file can't break it. */
  body: string;
}

/** One agent's whole history: what "Download proof" saves. */
export interface Bundle {
  format: string;
  exportedAt: string;
  agent: { id: string; name: string };
  chain: { id: string };
  mandates: Record<string, string>;
  entries: BundleEntry[];
}

const utf8 = (s: string) => new TextEncoder().encode(s);

function labelled(label: string, ...parts: Uint8Array[]): Uint8Array<ArrayBuffer> {
  const all = [utf8(label), new Uint8Array(1), ...parts];
  const out = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of all) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

export const toHex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");

export function fromHex(s: string): Uint8Array<ArrayBuffer> {
  if (!/^([0-9a-f]{2})*$/.test(s)) throw new Error("Not hex");
  return Uint8Array.from({ length: s.length / 2 }, (_, i) => Number.parseInt(s.slice(2 * i, 2 * i + 2), 16));
}

export const toBase64 = (b: Uint8Array) => btoa(String.fromCharCode(...b));

export function fromBase64(s: string): Uint8Array<ArrayBuffer> {
  // atob skips spaces and forgives missing padding; the server doesn't, and the two must agree on what's valid.
  if (!/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(s)) throw new Error("Not base64");
  return Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
}

export async function sha256(bytes: Uint8Array<ArrayBuffer>): Promise<string> {
  return toHex(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes)));
}

export const genesis = (chainId: string) => sha256(labelled("leash.genesis.v1", utf8(chainId)));
export const mandateHash = (terms: string) => sha256(labelled("leash.mandate.v1", utf8(terms)));
export const receiptHash = (prev: string, body: string) => sha256(labelled("leash.receipt.v1", fromHex(prev), utf8(body)));

export const mandateStatement = (chain: string, anchorSeq: number, anchorHash: string, hash: string) =>
  labelled("leash.mandate-signature.v1", utf8(canon({ anchorHash, anchorSeq, chain, mandateHash: hash })));

export const tugStatement = (chain: string, entryId: string, decisionHash: string, answer: string) =>
  labelled("leash.tug-answer.v1", utf8(canon({ answer, chain, decisionHash, entryId })));

/** Every rule on the leash, as canonical JSON. This is what a signature covers, so nothing may be left out. */
export function terms(m: Mandate): string {
  const time = (t: string | null | undefined) => (t ? t.slice(0, 5) : null); // the API sends "00:00:00"
  const names = (xs: string[] | undefined) => [...(xs ?? [])].sort();
  return canon({
    active: m.active ?? true,
    agentId: m.agentId,
    allowedCategories: names(m.allowedCategories),
    allowedMerchants: names(m.allowedMerchants),
    autoApproveUpToMinor: m.autoApproveUpToMinor,
    blockedCategories: names(m.blockedCategories),
    blockedMerchants: names(m.blockedMerchants),
    currency: m.currency,
    id: m.id,
    maxPurchasesPerHour: m.maxPurchasesPerHour ?? 0,
    name: m.name,
    perPurchaseMaxMinor: m.perPurchaseMaxMinor,
    period: m.period,
    periodLimitMinor: m.periodLimitMinor,
    quietEnd: time(m.quietEnd),
    quietStart: time(m.quietStart),
  });
}

/**
 * Whether what the server saved is what the person typed. Checked before signing a new leash: the signature goes on the
 * server's copy, so a server that saved £600 for £60 has to be caught here, not signed for.
 */
export function savedAsWritten(input: MandateInput, saved: Mandate): boolean {
  const names = (xs: string[]) => [...new Set(xs.map((x) => x.trim().toLowerCase()).filter(Boolean))];
  const { sourceText: _, ...rules } = input;
  return terms(saved) === terms({
    ...rules, id: saved.id, agentId: saved.agentId, name: input.name.trim(), currency: input.currency.toUpperCase(),
    allowedMerchants: names(input.allowedMerchants), blockedMerchants: names(input.blockedMerchants),
    allowedCategories: names(input.allowedCategories), blockedCategories: names(input.blockedCategories),
  });
}
