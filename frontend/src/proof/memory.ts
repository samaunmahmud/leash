import type { LedgerEntry } from "../types";
import type { Bundle } from "./proofs";
import type { Fields, Receipt } from "./verify";

// Two checks a proof can't make about itself.

/** The newest receipt this browser has seen for an agent. */
export interface Seen {
  chain: string;
  seq: number;
  hash: string;
}

export type Since =
  /** Nothing to compare with yet. */
  | "FIRST"
  /** Everything seen before is still there, unchanged. */
  | "SAME"
  /** A different chain: a demo reset, or the history was swapped. */
  | "REPLACED"
  /** Receipts this browser saw have gone from the end. */
  | "CUT_SHORT"
  /** A receipt this browser saw now has a different hash. */
  | "REWRITTEN";

/**
 * Someone who can rewrite the whole chain can recompute every hash after the owner's last signature, and a chain cut
 * short is still a valid chain. Neither shows in the file. It does show to anyone who remembers an earlier hash.
 */
export function sinceLastTime(bundle: Bundle, seen: Seen | null): Since {
  if (!seen) return "FIRST";
  if (seen.chain !== bundle.chain.id) return "REPLACED";
  if (seen.seq === 0) return "SAME";
  if (bundle.entries.length < seen.seq) return "CUT_SHORT";
  return bundle.entries[seen.seq - 1].hash === seen.hash ? "SAME" : "REWRITTEN";
}

const KEY = "leash.proof.seen";

function all(): Record<string, Seen> {
  try {
    return JSON.parse(localStorage.getItem(KEY) ?? "{}") as Record<string, Seen>;
  } catch {
    return {}; // blocked or damaged storage: this check just starts again
  }
}

export const lastSeen = (agentId: string): Seen | null => all()[agentId] ?? null;

export function remember(bundle: Bundle) {
  const last = bundle.entries[bundle.entries.length - 1];
  try {
    localStorage.setItem(KEY, JSON.stringify({ ...all(), [bundle.agent.id]: { chain: bundle.chain.id, seq: last?.seq ?? 0, hash: last?.hash ?? "" } }));
  } catch {
    /* no storage: nothing is remembered */
  }
}

/** Ledger rows that don't say what their receipt says, and rows that have no receipt at all. */
export function compareLedger(rows: LedgerEntry[], receipts: Receipt[]): { matching: number; different: string[]; withoutReceipt: number } {
  const byEntry = new Map<string, { decision?: Fields; order?: string }>();
  for (const { body } of receipts) {
    if (!body || typeof body.entryId !== "string") continue;
    const x = byEntry.get(body.entryId) ?? {};
    if (body.type === "DECISION") x.decision = body;
    if (body.type === "SETTLEMENT" && typeof body.orderId === "string") x.order = body.orderId;
    byEntry.set(body.entryId, x);
  }
  // A broken character is stored as "?" by the database and U+FFFD in the receipt; that's not a difference.
  const plain = (s: unknown) => String(s).replace(/\p{Surrogate}|\uFFFD/gu, "?");
  const out = { matching: 0, different: [] as string[], withoutReceipt: 0 };
  for (const row of rows) {
    const found = byEntry.get(row.request.id);
    const r = found?.decision?.request as Fields | undefined;
    if (!found?.decision || !r) out.withoutReceipt++;
    else if (r.amountMinor === row.request.amountMinor && r.currency === row.request.currency && plain(r.merchant) === plain(row.request.merchant)
      && plain(r.description) === plain(row.request.description) && found.decision.outcome === row.decision.outcome
      && (found.order ?? null) === (row.paypalOrderId ?? null)) out.matching++;
    else out.different.push(row.request.id);
  }
  return out;
}
