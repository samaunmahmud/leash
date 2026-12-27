import { describe, expect, it } from "vitest";
import type { LeashCard } from "../types";
import { resetWouldLoseSignature } from "./demo";

const leash = (id: string, keyId: string | null) => ({ agent: { id }, proof: { keyId } }) as unknown as LeashCard;

describe("running the demo", () => {
  it("keeps a demo leash this browser signed", () => {
    expect(resetWouldLoseSignature([leash("agent-office", null), leash("agent-larder", "mine")], "mine")).toBe(true);
  });
  it("still resets for unsigned leashes and other visitors' signatures", () => {
    expect(resetWouldLoseSignature([leash("agent-larder", null)], "mine")).toBe(false);
    expect(resetWouldLoseSignature([leash("agent-larder", "theirs")], "mine")).toBe(false);
    expect(resetWouldLoseSignature([leash("agent-larder", null)], null)).toBe(false);
  });
  it("still resets when only the owner's own leash is signed, because a reset doesn't touch it", () => {
    expect(resetWouldLoseSignature([leash("agent-my-bot", "mine")], "mine")).toBe(false);
  });
});
