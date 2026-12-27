import type { Mandate } from "../types";

/** The request and running totals a decision was made from, as its receipt records them. */
export interface Asked {
  merchant: string;
  category: string;
  amountMinor: number;
  currency: string;
  mandateId: string;
  requestedAt: number;
}
export interface Spend {
  spentMinor: number;
  lastHour: number;
  revoked: boolean;
}

const lower = (s: string) => s.replace(/^[\0-\x20]+|[\0-\x20]+$/g, "").toLowerCase();

const ukTime = new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/London", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });

/**
 * Which fixed rules must have fired for this request. The same rules as PolicyEngine.java, here so the browser can
 * check Leash's decisions instead of believing them. 300 random cases in the shared fixture keep the two in step.
 */
export function rulesThatFire(m: Mandate, agentId: string, r: Asked, spend: Spend): string[] {
  if (spend.revoked) return ["AGENT_REVOKED"];
  const out: string[] = [];
  if (!m.active) out.push("MANDATE_INACTIVE");
  if (m.agentId !== agentId || m.id !== r.mandateId) out.push("WRONG_MANDATE");
  if (r.amountMinor <= 0) return [...out, "INVALID_AMOUNT"];
  if (r.currency.toUpperCase() !== m.currency) return [...out, "CURRENCY_MISMATCH"];

  const list = (value: string, blocked: string[], allowed: string[], name: string) => {
    const v = lower(value);
    if (blocked.includes(v)) out.push(`${name}_BLOCKED`);
    else if (allowed.length && !allowed.includes(v)) out.push(`${name}_NOT_ALLOWED`);
  };
  list(r.merchant, m.blockedMerchants ?? [], m.allowedMerchants, "MERCHANT");
  list(r.category, m.blockedCategories, m.allowedCategories ?? [], "CATEGORY");

  if (m.perPurchaseMaxMinor > 0 && r.amountMinor > m.perPurchaseMaxMinor) out.push("OVER_PURCHASE_MAX");
  if (spend.spentMinor + r.amountMinor > m.periodLimitMinor) out.push("OVER_LENGTH");
  if (m.maxPurchasesPerHour && spend.lastHour >= m.maxPurchasesPerHour) out.push("VELOCITY_LIMIT");
  if (r.amountMinor > m.autoApproveUpToMinor) out.push("OVER_SLACK");
  if (m.quietStart && m.quietEnd) {
    const now = ukTime.format(r.requestedAt);
    const quiet = m.quietStart < m.quietEnd ? now >= m.quietStart && now < m.quietEnd : now >= m.quietStart || now < m.quietEnd;
    if (quiet) out.push("QUIET_HOURS");
  }
  return out;
}
