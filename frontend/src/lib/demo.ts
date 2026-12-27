import { fetchLeashes, runDemo } from "../api";
import { ownerKey } from "../proof/keys";
import type { LeashCard } from "../types";

const DEMO_AGENTS = ["agent-larder", "agent-office", "agent-travel"]; // DemoLeashes.java: the ones a reset clears

/**
 * Whether a demo reset would throw away a signature made in this browser. Only this browser's count: the public demo is
 * shared, and one visitor's signature shouldn't stop the next from starting clean.
 */
export const resetWouldLoseSignature = (leashes: LeashCard[], keyId: string | null) =>
  keyId !== null && leashes.some((l) => DEMO_AGENTS.includes(l.agent.id) && l.proof?.keyId === keyId);

/** Runs the shopping demo. It normally resets first, except when you've signed: then it shops under your signed rules. */
export async function startDemo(): Promise<string> {
  const key = await ownerKey();
  const keep = key !== null && resetWouldLoseSignature(await fetchLeashes(), key.keyId);
  await runDemo(!keep);
  return keep ? "Larder bot is shopping, and your signature is kept. Reset starts again." : "Larder bot is shopping. Watch the ledger.";
}
