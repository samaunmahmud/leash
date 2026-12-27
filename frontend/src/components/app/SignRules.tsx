import { useEffect, useRef, useState } from "react";
import type { LeashCard, Mandate } from "../../types";
import { fetchLeash, sendSignature } from "../../api";
import { money } from "../../lib/format";
import { dateTimeUk, hhmm, PERIOD_WORD, titleCase } from "../../lib/status";
import { ownerKeyOrNew, signingUnavailable } from "../../proof/keys";
import { signMandate } from "../../proof/sign";
import { terms } from "../../proof/proofs";

/** Fetches a fresh copy (its newest receipt goes into the signature), checks it's the same rules, signs and sends. */
export async function signLeash(agentId: string, expected: Mandate): Promise<void> {
  const why = signingUnavailable();
  if (why) throw new Error(why);
  const card = await fetchLeash(agentId);
  if (terms(card.mandate) !== terms(expected)) throw new Error("The rules changed while you were reading them. Check them and sign again.");
  const key = await ownerKeyOrNew();
  await sendSignature(agentId, await signMandate(card, key));
}

/** Who signed this leash, if anyone, and the button to sign it. */
export function SignRules({ leash, ownKeyId, onChanged }: { leash: LeashCard; ownKeyId: string | null; onChanged: () => void }) {
  const [open, setOpen] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  const wasOpen = useRef(false);
  useEffect(() => {
    if (wasOpen.current && !open) button.current?.focus();
    wasOpen.current = open;
  }, [open]);

  const p = leash.proof;
  if (!p) return null;
  if (open) return <SignPanel leash={leash} onClose={() => setOpen(false)} onSigned={() => { setOpen(false); onChanged(); }} />;
  const mine = p.keyId !== null && p.keyId === ownKeyId;
  return (
    <div className={`sign-state is-${p.state.toLowerCase()}`}>
      <p className="small">
        {p.state === "UNSIGNED" && <><b>Not signed.</b> <span className="dim">Sign it so you can prove later what you allowed.</span></>}
        {p.state === "SIGNED" && (
          <>
            <b>{mine ? "Signed by you" : "Signed with another key"}</b>{" "}
            <span className="dim">{p.signedAt && dateTimeUk(new Date(p.signedAt).toISOString())} · key <span className="num">{p.keyId?.slice(0, 8)}</span></span>
          </>
        )}
        {p.state === "CHANGED" && <><b>Rules changed since they were signed.</b> <span className="dim">Every purchase asks you until you sign again.</span></>}
      </p>
      <div className="sign-links">
        {(p.state !== "SIGNED" || !mine) && (
          <button ref={button} type="button" className={`btn ${p.state === "CHANGED" ? "btn-primary" : ""}`} onClick={() => setOpen(true)}>
            {p.state === "CHANGED" ? "Sign the new rules" : p.state === "SIGNED" ? "Sign on this device" : "Sign the rules"}
          </button>
        )}
        <a className="small" href={`#/app/proof?agent=${encodeURIComponent(leash.agent.id)}`}>Proof</a>
      </div>
    </div>
  );
}

/** Everything the signature will cover, spelled out: a rule that's signed but not shown here would be a trick. */
export function everyRule(m: Mandate): [string, string][] {
  const names = (xs: string[] | undefined, none: string) => (xs?.length ? xs.map(titleCase).join(", ") : none);
  return [
    ["Leash", m.name],
    ["Length", `${money(m.periodLimitMinor, m.currency)} ${PERIOD_WORD[m.period]}`],
    ["Paid without asking", m.autoApproveUpToMinor ? `Up to ${money(m.autoApproveUpToMinor, m.currency)}` : "Never"],
    ["Most for one purchase", m.perPurchaseMaxMinor ? money(m.perPurchaseMaxMinor, m.currency) : "No cap"],
    ["Shops", names(m.allowedMerchants, "Any")],
    ["Never these shops", names(m.blockedMerchants, "None")],
    ["Categories", names(m.allowedCategories, "Any")],
    ["Never these categories", names(m.blockedCategories, "None")],
    ["Purchases an hour", m.maxPurchasesPerHour ? `At most ${m.maxPurchasesPerHour}` : "No limit"],
    ["Always asks between", m.quietStart && m.quietEnd ? `${hhmm(m.quietStart)} and ${hhmm(m.quietEnd)}` : "No quiet hours"],
    ["Active", m.active === false ? "No, paused" : "Yes"],
  ];
}

function SignPanel({ leash, onClose, onSigned }: { leash: LeashCard; onClose: () => void; onSigned: () => void }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // The rules as they were when the panel opened. A live update mustn't change them under the reader.
  const [mandate] = useState(leash.mandate);
  const heading = useRef<HTMLParagraphElement>(null);
  useEffect(() => heading.current?.focus(), []);
  const unavailable = signingUnavailable();

  const sign = () => {
    setBusy(true);
    setError(null);
    signLeash(leash.agent.id, mandate).then(onSigned).catch((e: Error) => { setError(e.message); setBusy(false); });
  };
  return (
    <div className="sign-panel" role="group" aria-label={`Sign the rules for ${leash.agent.name}`}>
      <p className="label" ref={heading} tabIndex={-1}>You're signing</p>
      <dl>
        {everyRule(mandate).map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
      </dl>
      <p className="xs dim">
        The key is made in this browser and can't be copied out of it, by Leash or by you. Clear this site's data and it's
        gone: you'd sign again with a new one, and the proof would show both.
      </p>
      {(error ?? unavailable) && <p className="form-error" role="alert">{error ?? unavailable}</p>}
      <div className="entry-actions">
        <button type="button" className="btn btn-primary" disabled={busy || !!unavailable} onClick={sign}>{busy ? "Signing…" : "Sign"}</button>
        <button type="button" className="btn btn-ghost" disabled={busy} onClick={onClose}>Cancel</button>
      </div>
    </div>
  );
}
