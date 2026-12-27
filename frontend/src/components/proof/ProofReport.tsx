import type { Bundle } from "../../proof/proofs";
import type { Problem, Receipt, Report } from "../../proof/verify";
import { describe, PROBLEM } from "../../proof/words";
import { dateTimeUk } from "../../lib/status";
import { CheckIcon, StopIcon } from "../ui/Icons";

const SHOWN = 200; // a long history stays readable, and quick to draw; every receipt is still checked

/**
 * What the checker found, for someone deciding whether to believe it. The verdict comes first, then how much of the
 * history the owner actually signed, because an intact record of unsigned rules is a much weaker thing.
 * Used in the dashboard and in the standalone verifier, so it takes only the file and the result.
 */
export function ProofReport({ bundle, report, ownKeyId }: { bundle: Bundle; report: Report; ownKeyId?: string | null }) {
  const { summary: s, problems } = report;
  const ok = problems.length === 0;
  const byReceipt = new Map<number, Problem[]>();
  for (const p of problems) byReceipt.set(p.seq, [...(byReceipt.get(p.seq) ?? []), p]);
  const first = problems[0];
  const newest = report.receipts.slice(-SHOWN).reverse();

  return (
    <div className="proof">
      <div className={`proof-verdict out-${ok ? "APPROVE" : "BLOCK"}`} role="status">
        <span className="proof-verdict-icon">{ok ? <CheckIcon /> : <StopIcon />}</span>
        <div>
          <h3>{ok ? (s.entries ? "Every receipt checks out" : "No receipts yet") : "This record doesn't hold up"}</h3>
          <p className="small">
            {ok && s.entries > 0 && `${count(s.entries, "receipt")} for ${bundle.agent.name}, each one unchanged and linked to the one before.`}
            {ok && s.entries === 0 && `${bundle.agent.name} hasn't asked to buy anything since this chain started.`}
            {!ok && `${count(new Set(problems.map((p) => p.seq)).size, "place")} where it breaks. The first: ${first.seq ? `receipt ${first.seq}. ` : ""}${PROBLEM[first.code] ?? first.code}`}
          </p>
        </div>
      </div>

      {s.entries > 0 && (
        <dl className="proof-facts">
          <Fact label="Decisions under signed rules" value={`${s.signedDecisions} of ${s.decisions}`} good={s.signedDecisions === s.decisions}
                note={s.signedDecisions === s.decisions ? "Made under exactly the rules the owner signed." : "For the rest, nothing shows who agreed to the rules."} />
          <Fact label="Tug answers signed" value={`${s.signedAnswers} of ${s.answers}`} good={s.signedAnswers === s.answers}
                note={s.answers === 0 ? "Nothing needed an answer." : s.signedAnswers === s.answers ? "Each one names the exact purchase." : "Unsigned answers came from a browser without the key."} />
          <Fact label="PayPal orders traced" value={String(s.payments)} good={!problems.some((p) => p.code === "UNAUTHORISED_PAYMENT")}
                note="Each follows an approval by the rules, or a yes from the owner." />
        </dl>
      )}

      {s.keys.length > 0 && (
        <div className="proof-keys small">
          <span className="label">{s.keys.length === 1 ? "Signed by one key" : `Signed by ${s.keys.length} different keys`}</span>
          <ul>
            {s.keys.map((k) => (
              <li key={k}><code className="num">{k}</code>{ownKeyId === k && <span className="status-tag out-APPROVE">This browser</span>}</li>
            ))}
          </ul>
          {s.keys.length > 1 && <p className="xs dim">More than one key means the owner changed browser, or someone else signed. Check you recognise each of them.</p>}
        </div>
      )}

      {byReceipt.has(0) && <ul className="proof-problems">{byReceipt.get(0)!.map((p, i) => <li key={i}>{PROBLEM[p.code] ?? p.code}</li>)}</ul>}

      {newest.length > 0 && (
        <section aria-label="Receipts, newest first">
          <h4 className="label proof-h">Receipts, newest first</h4>
          <ol className="proof-chain">
            {newest.map((r) => <ReceiptRow key={r.seq} receipt={r} problems={byReceipt.get(r.seq)} />)}
          </ol>
          {report.receipts.length > SHOWN && <p className="xs dim">Showing the newest {SHOWN} of {report.receipts.length}. All of them were checked.</p>}
        </section>
      )}

      <details className="proof-limits small">
        <summary>What this can't tell you</summary>
        <ul>
          <li>A signature shows a key signed. It can't show that a person read the rules, or that nobody else was at the keyboard.</li>
          <li>A record can be cut short, or rewritten after the last signature, and still look complete. Comparing it with an earlier copy shows that.</li>
          <li>The agent's request, the running total and the times are what Leash wrote down. Nobody else vouches for them.</li>
          <li>PayPal order IDs are recorded, not confirmed. To confirm one, look it up in PayPal.</li>
        </ul>
      </details>
    </div>
  );
}

function ReceiptRow({ receipt, problems }: { receipt: Receipt; problems?: Problem[] }) {
  const d = describe(receipt);
  const at = receipt.body?.at;
  return (
    <li className={`proof-row ${problems ? "is-bad" : ""}`}>
      <span className="num proof-seq">{receipt.seq}</span>
      <div className="proof-what">
        <p className="proof-title">
          {d.title}
          {d.signed && <span className="status-tag out-APPROVE">Signed</span>}
        </p>
        {d.detail && <p className="small dim">{d.detail}</p>}
        {problems?.map((p, i) => <p key={i} className="proof-problem small">{PROBLEM[p.code] ?? p.code}</p>)}
        <details className="proof-raw">
          <summary className="xs">Fingerprint <span className="num">{receipt.hash.slice(0, 12)}</span></summary>
          <pre className="num" tabIndex={0} aria-label={`Receipt ${receipt.seq} in full`}>{receipt.body ? JSON.stringify(receipt.body, null, 2) : "This receipt's text couldn't be read."}</pre>
        </details>
      </div>
      {typeof at === "number" && Math.abs(at) < 8e15 && <time className="xs dim num">{dateTimeUk(new Date(at).toISOString())}</time>}
    </li>
  );
}

function Fact({ label, value, note, good }: { label: string; value: string; note: string; good: boolean }) {
  return (
    <div className={good ? "" : "is-gap"}>
      <dt>{label}</dt>
      <dd className="num">{value}</dd>
      <dd className="xs dim">{note}</dd>
    </div>
  );
}

const count = (n: number, what: string) => `${n} ${what}${n === 1 ? "" : "s"}`;
