import { useState, type DragEvent } from "react";
import type { Bundle } from "../proof/proofs";
import { readBundle, verify, type Report } from "../proof/verify";
import { ProofReport } from "../components/proof/ProofReport";

/**
 * The checker as one file you can keep. Built into dist/verifier.html with everything inlined, so it opens from a disk
 * with no network, years later, whether or not Leash still exists.
 */
export function Verifier() {
  const [result, setResult] = useState<{ bundle: Bundle; report: Report } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [over, setOver] = useState(false);

  const open = async (file: File | undefined) => {
    if (!file) return;
    setBusy(true);
    setError(null);
    setResult(null);
    try {
      if (!globalThis.crypto?.subtle) throw new Error("This browser won't do the checks on this page. Try a current Chrome, Firefox, Edge or Safari.");
      const bundle = readBundle(await file.text());
      setResult({ bundle, report: await verify(bundle) });
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const drop = (e: DragEvent) => {
    e.preventDefault();
    setOver(false);
    void open(e.dataTransfer.files[0]);
  };

  return (
    <main className="verifier">
      <div>
        <h1>Leash proof checker</h1>
        <p className="muted">Checks a proof file from Leash: that nothing in it was changed, who signed the rules, and that every payment follows from them.</p>
      </div>
      <div className={`verifier-drop ${over ? "is-over" : ""}`} onDragOver={(e) => { e.preventDefault(); setOver(true); }}
           onDragLeave={() => setOver(false)} onDrop={drop}>
        <label htmlFor="proof-file"><b>Open a proof file</b>, or drop one here</label>
        <input id="proof-file" type="file" accept=".json,application/json" onChange={(e) => void open(e.target.files?.[0])} />
        <p className="xs dim">It's read on this device. This page can't send anything anywhere, and works with no connection.</p>
      </div>
      {busy && <p className="dim small" role="status">Checking every receipt…</p>}
      {error && <p className="form-error" role="alert">{error}</p>}
      {result && <h2 className="sr-only">Result</h2>}
      {result && <ProofReport bundle={result.bundle} report={result.report} />}
    </main>
  );
}
