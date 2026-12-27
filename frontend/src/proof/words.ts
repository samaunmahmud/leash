import type { Outcome } from "../types";
import { money } from "../lib/format";
import { STATUS_LABEL } from "../lib/status";
import type { Fields, Receipt } from "./verify";

/** What each problem means to someone who has never heard of a hash. */
export const PROBLEM: Record<string, string> = {
  FORMAT: "This proof is in a format this checker doesn't know.",
  MANDATE_TEXT: "The wording of a mandate was changed, or isn't what its fingerprint says.",
  NOT_CANONICAL: "This receipt's text isn't written the way Leash writes receipts.",
  SEQUENCE: "This receipt is out of place: one is missing, repeated or moved.",
  BROKEN_LINK: "This receipt doesn't follow on from the one before it.",
  ALTERED: "This receipt was changed after it was written.",
  WRONG_CHAIN: "This receipt belongs to a different agent or chain.",
  BAD_ANCHOR: "The history before this signature isn't the history the owner signed over.",
  ROLLED_BACK: "An older signature was brought back after a newer one.",
  BAD_SIGNATURE: "The signature isn't valid for this, or was made with another key.",
  MANDATE_MISSING: "The rules this receipt refers to aren't in the proof.",
  DUPLICATE: "The same purchase was decided or answered twice.",
  LOOSENED: "The decision is softer than its own reasons allow.",
  RULE_SKIPPED: "A rule on the leash should have fired here and isn't mentioned.",
  UNSIGNED_APPROVAL: "Approved without asking, under rules the owner hadn't signed.",
  WRONG_ANSWER: "This answer was given to a different purchase, or to one that never asked.",
  UNAUTHORISED_PAYMENT: "Money moved for a purchase that wasn't approved.",
  UNKNOWN_TYPE: "This checker doesn't know this kind of receipt.",
  MALFORMED: "Part of this receipt is missing or unreadable.",
};

const str = (v: unknown) => (typeof v === "string" ? v : "?");
const OUTCOME: Record<string, string> = { APPROVE: "Approved", TUG: "Asked the owner", BLOCK: "Blocked" };

/** One line on what a receipt records. Never throws: the receipt may be from a file someone made up. */
export function describe(r: Receipt): { title: string; detail: string; outcome?: Outcome; signed?: boolean } {
  const b = r.body;
  if (!b) return { title: "Unreadable receipt", detail: "" };
  switch (b.type) {
    case "MANDATE_SIGNED":
      return { title: "The owner signed the rules", detail: `Key ${str(b.keyId).slice(0, 8)}`, signed: true };
    case "DECISION": {
      const q = (b.request && typeof b.request === "object" ? b.request : {}) as Fields;
      const amount = typeof q.amountMinor === "number" ? money(q.amountMinor, str(q.currency)) : "?";
      const outcome = str(b.outcome);
      return { title: `${OUTCOME[outcome] ?? outcome}: ${amount} at ${str(q.merchant)}`, detail: str(q.description), outcome: outcome as Outcome };
    }
    case "TUG_ANSWERED":
      return {
        title: b.answer === "APPROVED" ? "The owner said yes" : "The owner said no",
        detail: b.signature ? `Signed with key ${str(b.keyId).slice(0, 8)}` : "Not signed: answered without the key",
        signed: !!b.signature,
      };
    case "SETTLEMENT": {
      const status = str(b.status);
      return { title: (STATUS_LABEL as Record<string, string>)[status] ?? status, detail: b.orderId ? `PayPal order ${str(b.orderId)}` : "No PayPal order" };
    }
    default:
      return { title: str(b.type), detail: "" };
  }
}
