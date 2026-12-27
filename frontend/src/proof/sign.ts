import type { LeashCard, LedgerEntry } from "../types";
import type { OwnerKey } from "./keys";
import { mandateHash, mandateStatement, receiptHash, terms, toBase64, tugStatement, type BundleEntry } from "./proofs";
import { parseCanonical } from "./canon";
import { SIGN_WITH } from "./signatures";
import type { Fields } from "./verify";

/** What POST /api/leashes/{id}/signature takes. */
export interface MandateSignature {
  publicKey: string;
  signature: string;
  mandateHash: string;
  anchorSeq: number;
}

/** What a tug answer can carry. */
export interface AnswerSignature {
  keyId: string;
  signature: string;
}

const sign = async (key: OwnerKey, message: Uint8Array<ArrayBuffer>) =>
  toBase64(new Uint8Array(await crypto.subtle.sign(SIGN_WITH, key.privateKey, message)));

/** Signs the rules on this card. The hash is worked out here, from the rules on screen, never taken from the server. */
export async function signMandate(card: LeashCard, key: OwnerKey): Promise<MandateSignature> {
  const p = card.proof;
  if (!p?.chainId || !p.headHash) throw new Error("Leash has no receipt chain for this agent yet.");
  const hash = await mandateHash(terms(card.mandate));
  return {
    publicKey: key.publicKey,
    mandateHash: hash,
    anchorSeq: p.headSeq,
    signature: await sign(key, mandateStatement(p.chainId, p.headSeq, p.headHash, hash)),
  };
}

/**
 * Signs a yes or no to one purchase. The signature covers the decision's receipt, so first make sure that receipt
 * describes the purchase on screen: otherwise a yes to £32 of groceries could be a yes to something else.
 */
export async function signAnswer(shown: LedgerEntry, receipts: BundleEntry[], key: OwnerKey, answer: "APPROVED" | "DENIED"): Promise<AnswerSignature> {
  const receipt = receipts[0];
  if (!receipt) throw new Error("This purchase has no receipt, so the answer can't be signed.");
  const body = parseCanonical(receipt.body) as Fields;
  const r = body.request as Fields;
  const same = body.type === "DECISION" && body.entryId === shown.request.id && body.agentId === shown.request.agentId
    && r.amountMinor === shown.request.amountMinor && r.currency === shown.request.currency
    && r.merchant === shown.request.merchant && r.description === shown.request.description
    && (await receiptHash(receipt.prev, receipt.body)) === receipt.hash;
  if (!same) throw new Error("The receipt for this purchase doesn't match what's shown here, so it wasn't signed. Nothing was paid.");
  return { keyId: key.keyId, signature: await sign(key, tugStatement(String(body.chain), shown.request.id, receipt.hash, answer)) };
}
