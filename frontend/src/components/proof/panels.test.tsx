// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import axe from "axe-core";
import raw from "../../../../testdata/proof-fixture.json?raw";
import type { LeashCard, LedgerEntry, Mandate } from "../../types";
import type { Bundle } from "../../proof/proofs";
import { verify } from "../../proof/verify";
import { ProofTab } from "../app/ProofTab";
import { everyRule, SignRules } from "../app/SignRules";
import { EntryReceipts } from "../ledger/EntryReceipts";
import { Verifier } from "../../verifier/Verifier";
import { ProofReport } from "./ProofReport";

const fx = JSON.parse(raw) as { good: { bundle: Bundle }; attacks: { name: string; bundle: Bundle }[]; mandates: { canonical: string }[] };
const good = fx.good.bundle;
const mandate = JSON.parse(fx.mandates[0].canonical) as Mandate;

const leash = (state: "UNSIGNED" | "SIGNED" | "CHANGED", keyId: string | null = null): LeashCard => ({
  agent: { id: "agent-larder", name: "Larder bot", kind: "grocery", revoked: false, revokedAt: null, createdAt: "" },
  mandate, sourceText: null,
  proof: { state, keyId, signedAt: keyId ? 1794225600000 : null, chainId: "chain-1", headSeq: 13, headHash: good.entries[12].hash },
});

const answer = (body: unknown, status = 200) => vi.fn(async () => new Response(JSON.stringify(body), { status }));

/** jsdom draws nothing, so contrast can't be judged here; it was checked in a real browser. */
async function accessible(el: Element) {
  const r = await axe.run(el, { rules: { "color-contrast": { enabled: false }, region: { enabled: false } } });
  expect(r.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.html).join(" ")}`)).toEqual([]);
}

beforeEach(() => localStorage.clear());
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("ProofTab", () => {
  it("checks the receipts, then shows a changed one being caught", async () => {
    vi.stubGlobal("fetch", answer(good));
    const { container } = render(<ProofTab leashes={[leash("SIGNED", "k")]} ledger={[]} />);
    expect(screen.getByText("Checking every receipt…")).toBeTruthy();
    await screen.findByText("Every receipt checks out");
    expect(screen.getByText("4 of 6")).toBeTruthy(); // decisions under signed rules: the gaps are shown, not hidden
    await accessible(container);

    fireEvent.click(screen.getByRole("button", { name: "Try changing a receipt" }));
    await screen.findByText("This record doesn't hold up");
    await accessible(container);
    fireEvent.click(screen.getByRole("button", { name: "Back to the real record" }));
    await screen.findByText("Every receipt checks out");
  });

  it("warns when receipts it saw before have gone, and keeps warning until told otherwise", async () => {
    vi.stubGlobal("fetch", answer(good));
    render(<ProofTab leashes={[leash("SIGNED", "k")]} ledger={[]} />);
    await screen.findByText("Every receipt checks out");
    cleanup();
    vi.stubGlobal("fetch", answer({ ...good, entries: good.entries.slice(0, 9) }));
    for (let i = 0; i < 2; i++) {
      const { container } = render(<ProofTab leashes={[leash("SIGNED", "k")]} ledger={[]} />);
      await screen.findByText(/missing from the end/);
      await accessible(container);
      if (i === 0) cleanup();
    }
    fireEvent.click(screen.getByRole("button", { name: "Use this record from now on" }));
    await waitFor(() => expect(screen.queryByText(/missing from the end/)).toBeNull());
  });

  it("says when the ledger and the receipts disagree", async () => {
    vi.stubGlobal("fetch", answer(good));
    const b = JSON.parse(good.entries[2].body);
    const row = { request: { ...b.request, id: "r1", agentId: "agent-larder", amountMinor: 1, requestedAt: "2026-11-09T12:00:00Z" },
      decision: { requestId: "r1", outcome: "APPROVE", reasons: [] } } as LedgerEntry;
    render(<ProofTab leashes={[leash("SIGNED", "k")]} ledger={[row]} />);
    await screen.findByText(/doesn't match its receipts for r1/);
  });

  it("offers another try when the server can't be reached, and says so when there are no leashes", async () => {
    vi.stubGlobal("fetch", answer({ detail: "Down for a moment." }, 503));
    const { container } = render(<ProofTab leashes={[leash("UNSIGNED")]} ledger={[]} />);
    await screen.findByText(/Down for a moment/);
    await accessible(container);
    vi.stubGlobal("fetch", answer({ ...good, entries: [], mandates: {} }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    await screen.findByText("No receipts yet");
    cleanup();
    render(<ProofTab leashes={[]} ledger={[]} />);
    expect(screen.getByText(/nothing to prove/)).toBeTruthy();
  });
});

describe("SignRules", () => {
  it("shows every signed field before signing", async () => {
    const { container } = render(<SignRules leash={leash("UNSIGNED")} ownKeyId={null} onChanged={() => {}} />);
    await accessible(container);
    fireEvent.click(screen.getByRole("button", { name: "Sign the rules" }));
    const panel = screen.getByRole("group");
    for (const [label, value] of everyRule(mandate)) {
      expect(within(panel).getByText(label)).toBeTruthy();
      expect(within(panel).getAllByText(value).length).toBeGreaterThan(0);
    }
    // Every field has a line, less the two IDs, and currency, period and one quiet time, which share a line.
    expect(everyRule(mandate)).toHaveLength(Object.keys(mandate).length - 5);
    // jsdom has no secure context, which is what plain http looks like: the button is off and says why.
    expect(screen.getByRole("alert").textContent).toContain("secure page");
    expect((screen.getByRole("button", { name: "Sign" }) as HTMLButtonElement).disabled).toBe(true);
    await accessible(container);
  });
  it("tells your signature from someone else's, and flags rules that changed", async () => {
    const { container, rerender } = render(<SignRules leash={leash("SIGNED", "abc")} ownKeyId="abc" onChanged={() => {}} />);
    expect(screen.getByText("Signed by you")).toBeTruthy();
    rerender(<SignRules leash={leash("SIGNED", "abc")} ownKeyId="other" onChanged={() => {}} />);
    expect(screen.getByText("Signed with another key")).toBeTruthy();
    rerender(<SignRules leash={leash("CHANGED", "abc")} ownKeyId="abc" onChanged={() => {}} />);
    expect(screen.getByRole("button", { name: "Sign the new rules" })).toBeTruthy();
    await accessible(container);
  });
});

describe("the rest", () => {
  it("every kind of failed proof is readable and accessible", async () => {
    for (const a of fx.attacks) {
      const { container } = render(<ProofReport bundle={a.bundle} report={await verify(a.bundle)} />);
      expect(screen.getByText("This record doesn't hold up"), a.name).toBeTruthy();
      await accessible(container);
      cleanup();
    }
  });
  it("the ledger drawer lists a purchase's receipts", async () => {
    vi.stubGlobal("fetch", answer(good.entries.slice(4, 7)));
    const { container } = render(<EntryReceipts entry={{ request: { id: "r2", agentId: "agent-larder" } } as LedgerEntry} />);
    await screen.findByText("The owner said yes");
    await accessible(container);
  });
  it("the standalone checker reads a file, and explains one it can't read", async () => {
    const { container } = render(<Verifier />);
    await accessible(container);
    const input = screen.getByLabelText(/Open a proof file/);
    fireEvent.change(input, { target: { files: [new File([JSON.stringify(good, null, 4)], "p.json")] } });
    await screen.findByText("Every receipt checks out");
    fireEvent.change(input, { target: { files: [new File(["hello"], "p.json")] } });
    await screen.findByText(/isn't a Leash proof file/);
    await accessible(container);
  });
});
