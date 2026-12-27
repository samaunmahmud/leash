import { useEffect, useState } from "react";
import type { LedgerEntry } from "../../types";
import { fetchReceipts } from "../../api";
import { parseCanonical } from "../../proof/canon";
import type { BundleEntry } from "../../proof/proofs";
import type { Fields } from "../../proof/verify";
import { describe } from "../../proof/words";

/** The receipts behind one ledger row, with a link to check them. */
export function EntryReceipts({ entry }: { entry: LedgerEntry }) {
  const [receipts, setReceipts] = useState<BundleEntry[] | null>(null);
  const [failed, setFailed] = useState(false);
  const id = entry.request.id;
  useEffect(() => {
    let current = true;
    fetchReceipts(id)
      .then((r) => { if (current) { setReceipts(r); setFailed(false); } })
      .catch(() => { if (current) setFailed(true); });
    return () => { current = false; };
  }, [id, entry.updatedAt]);

  return (
    <section className="receipts" aria-label="Receipts for this purchase">
      <p className="label">Receipts</p>
      {failed ? <p className="small dim">Couldn't load the receipts.</p>
        : !receipts ? <p className="small dim">Loading…</p>
        : receipts.length === 0 ? <p className="small dim">None: this row is a seeded example, or from before Leash kept receipts.</p>
        : (
          <>
            <ol>
              {receipts.map((r) => {
                const d = describe({ seq: r.seq, hash: r.hash, body: read(r) });
                return <li key={r.seq} className="small"><span className="num dim">{r.seq}</span> <span>{d.title}</span> <span className="dim">{d.detail}</span></li>;
              })}
            </ol>
            <a className="small" href={`#/app/proof?agent=${encodeURIComponent(entry.request.agentId)}`}>Check this agent's receipts</a>
          </>
        )}
    </section>
  );
}

function read(r: BundleEntry): Fields | null {
  try {
    return parseCanonical(r.body) as Fields;
  } catch {
    return null;
  }
}
