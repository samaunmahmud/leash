import { useEffect, useState } from "react";
import { ownerKey } from "../proof/keys";

/** The fingerprint of this browser's signing key, or null if it has none. Read again whenever {@code after} changes. */
export function useOwnerKeyId(after: unknown): string | null {
  const [id, setId] = useState<string | null>(null);
  useEffect(() => {
    let current = true;
    void ownerKey().then((k) => { if (current) setId(k?.keyId ?? null); });
    return () => { current = false; };
  }, [after]);
  return id;
}
