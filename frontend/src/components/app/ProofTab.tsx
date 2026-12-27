import { useCallback, useEffect, useRef, useState } from "react";
import type { LeashCard, LedgerEntry } from "../../types";
import { fetchProof } from "../../api";
import { agentFromHash } from "../../lib/ledgerView";
import { compareLedger, lastSeen, remember, sinceLastTime, type Since } from "../../proof/memory";
import { ownerKey } from "../../proof/keys";
import { receiptHash, type Bundle } from "../../proof/proofs";
import { parseCanonical, canon } from "../../proof/canon";
import { verify, type Fields, type Report } from "../../proof/verify";
import { ProofReport } from "../proof/ProofReport";

interface Checked {
  bundle: Bundle;
  report: Report;
  since: Since;
  ledger: ReturnType<typeof compareLedger>;
}

/**
 * Checks an agent's receipts in this browser. The server only hands over the file; the sums are done here. It also does
 * the two things a file can't do for itself: compare with what this browser saw last time, and with the ledger on show.
 */
export function ProofTab({ leashes, ledger }: { leashes: LeashCard[]; ledger: LedgerEntry[] }) {
  const [agentId, setAgentId] = useState(() => {
    const asked = agentFromHash(window.location.hash);
    return leashes.some((l) => l.agent.id === asked) ? asked! : leashes[0]?.agent.id ?? "";
  });
  const [checked, setChecked] = useState<Checked | null>(null);
  const [tampered, setTampered] = useState<{ bundle: Bundle; report: Report; what: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [ownKeyId, setOwnKeyId] = useState<string | null>(null);
  const rows = useRef(ledger);
  rows.current = ledger;
  const newest = useRef(0);

  const check = useCallback(async (id: string) => {
    const run = ++newest.current; // a slow answer for the last agent mustn't replace this one's
    setError(null);
    setTampered(null);
    try {
      const bundle = await fetchProof(id);
      const report = await verify(bundle);
      const since = sinceLastTime(bundle, lastSeen(id));
      const key = await ownerKey();
      if (run !== newest.current) return;
      // Only move the memory forward past a record that holds. A bad one must keep failing until someone looks.
      if (report.problems.length === 0 && (since === "FIRST" || since === "SAME")) remember(bundle);
      // Rows can arrive while the proof is being fetched; only compare ones the file could know about.
      const known = rows.current.filter((e) => e.request.agentId === id && e.request.requestedAt <= bundle.exportedAt);
      setOwnKeyId(key?.keyId ?? null);
      setChecked({ bundle, report, since, ledger: compareLedger(known, report.receipts) });
    } catch (e) {
      if (run === newest.current) {
        setChecked(null);
        setError((e as Error).message);
      }
    }
  }, []);

  // Re-check when the chain grows (a purchase, an answer, a payment).
  const head = leashes.find((l) => l.agent.id === agentId)?.proof?.headHash;
  useEffect(() => {
    if (agentId) void check(agentId);
  }, [agentId, head, check]);

  if (leashes.length === 0) return <p className="empty">No leashes yet, so nothing to prove.</p>;

  const target = checked && lastDecision(checked.report);
  const tamper = async () => {
    if (!checked || !target) return;
    const { bundle, what } = await withLowerAmount(checked.bundle, target);
    setTampered({ bundle, report: await verify(bundle), what });
  };

  return (
    <div className="stack">
      <p className="muted small walk-intro">
        Leash writes a receipt for every decision, answer and payment, and each receipt includes the fingerprint of the one
        before. This page checks them in your browser, so you don't have to take Leash's word for it.
      </p>
      <section className="card" aria-labelledby="proof-h">
        <div className="card-head">
          <div>
            <h3 id="proof-h">Proof of what was authorised</h3>
            <p className="sub">Checked on this device</p>
          </div>
          <label className="proof-agent">
            <span className="sr-only">Agent to check</span>
            <select value={agentId} onChange={(e) => { setChecked(null); setAgentId(e.target.value); }}>
              {leashes.map((l) => <option key={l.agent.id} value={l.agent.id}>{l.agent.name}</option>)}
            </select>
          </label>
        </div>
        <div className="proof-body" aria-busy={!checked && !error}>
          {error && (
            <div role="alert">
              <p className="form-error">Couldn't check the receipts: {error}</p>
              <button type="button" className="btn proof-retry" onClick={() => void check(agentId)}>Try again</button>
            </div>
          )}
          {!checked && !error && <p className="dim small">Checking every receipt…</p>}

          {tampered ? (
            <>
              <div className="notice proof-demo">
                <p>
                  <b>A test, on a copy in this tab.</b> {tampered.what} Nothing on the server changed.{" "}
                  <button type="button" className="btn" onClick={() => setTampered(null)}>Back to the real record</button>
                </p>
              </div>
              <ProofReport bundle={tampered.bundle} report={tampered.report} ownKeyId={ownKeyId} />
            </>
          ) : checked && (
            <>
              <SinceNotice since={checked.since} onAccept={() => { remember(checked.bundle); setChecked({ ...checked, since: "SAME" }); }} />
              {checked.ledger.different.length > 0 && (
                <p className="notice proof-alarm" role="alert">
                  <span>The ledger doesn't match its receipts for {checked.ledger.different.join(", ")}. One of the two was edited; the receipts are the ones that were checked above.</span>
                </p>
              )}
              <ProofReport bundle={checked.bundle} report={checked.report} ownKeyId={ownKeyId} />
              {checked.ledger.matching + checked.ledger.withoutReceipt > 0 && (
                <p className="xs dim">
                  Compared with the ledger: {checked.ledger.matching} {checked.ledger.matching === 1 ? "row matches its receipt" : "rows match their receipts"}
                  {checked.ledger.withoutReceipt > 0 && `, ${checked.ledger.withoutReceipt} ${checked.ledger.withoutReceipt === 1 ? "has" : "have"} none (seeded examples, or from before Leash kept receipts)`}.
                </p>
              )}
            </>
          )}
        </div>
        {checked && (
          <div className="card-foot">
            <button type="button" className="btn btn-primary" onClick={() => download(checked.bundle)}>Download proof</button>
            <a className="btn" href="/verifier.html" download="leash-verifier.html">Get the offline checker</a>
            {target && !tampered && <button type="button" className="btn btn-ghost" onClick={() => void tamper()}>Try changing a receipt</button>}
          </div>
        )}
      </section>
    </div>
  );
}

function SinceNotice({ since, onAccept }: { since: Since; onAccept: () => void }) {
  if (since === "FIRST" || since === "SAME") return null;
  return (
    <div className={`notice ${since === "REPLACED" ? "" : "proof-alarm"}`} role="alert">
      <p>
        {since === "REPLACED" && "This isn't the record this browser saw last time: it's a new one. That's normal after a demo reset. If nobody reset it, the old history was replaced."}
        {since === "CUT_SHORT" && "Receipts this browser saw last time are missing from the end. The checks below can't show that, because a shortened record still links up."}
        {since === "REWRITTEN" && "A receipt this browser saw last time has changed since. The checks below can't show that, because every later fingerprint was recalculated."}
        {" "}
        <button type="button" className="btn" onClick={onAccept}>Use this record from now on</button>
      </p>
    </div>
  );
}

/** The newest decision, by position: the one the "try changing" button edits. */
function lastDecision(report: Report): number | null {
  for (let i = report.receipts.length - 1; i >= 0; i--) if (report.receipts[i].body?.type === "DECISION") return i;
  return null;
}

/** A copy of the proof in which one purchase cost a tenth of what it did, as someone hiding a payment might want. */
async function withLowerAmount(bundle: Bundle, index: number): Promise<{ bundle: Bundle; what: string }> {
  const e = bundle.entries[index];
  const body = parseCanonical(e.body) as Fields;
  const request = body.request as Fields;
  const text = canon({ ...body, request: { ...request, amountMinor: Math.floor(Number(request.amountMinor) / 10) } });
  // Even with this receipt's own fingerprint recalculated, the next one still names the old one.
  const isLast = index === bundle.entries.length - 1;
  const hash = isLast ? e.hash : await receiptHash(e.prev, text);
  const entries = bundle.entries.map((x, i) => (i === index ? { ...x, body: text, hash } : x));
  return { bundle: { ...bundle, entries }, what: `Receipt ${index + 1} now says the purchase cost a tenth of the real amount.` };
}

function download(bundle: Bundle) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(bundle, null, 2)], { type: "application/json" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = `leash-proof-${bundle.agent.id}.json`;
  a.click();
  URL.revokeObjectURL(url);
}
