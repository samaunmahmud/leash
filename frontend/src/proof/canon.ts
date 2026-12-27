// Canonical JSON: one value, exactly one string. This browser signs these bytes and Leash's server checks them, so
// both must write a mandate down identically. RFC 8785 with numbers restricted to safe integers. The Java twin is
// com.leash.proof.Canon; both are tested against testdata/proof-fixture.json, written by a third version in Python.

export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };

export function canon(v: unknown): string {
  if (v === null || typeof v === "boolean") return String(v);
  if (typeof v === "number") {
    if (!Number.isSafeInteger(v)) throw new Error("Only whole numbers this browser can hold exactly are allowed");
    return String(v);
  }
  if (typeof v === "string") {
    // Half an emoji: TextEncoder would quietly turn it into U+FFFD, and two different strings would share a hash.
    if (/\p{Surrogate}/u.test(v)) throw new Error("Unpaired surrogate in text");
    return JSON.stringify(v); // escapes exactly what RFC 8785 says to
  }
  if (Array.isArray(v)) return `[${v.map(canon).join(",")}]`;
  if (typeof v === "object") {
    const o = v as Record<string, unknown>;
    return `{${Object.keys(o).sort().map((k) => `${canon(k)}:${canon(o[k])}`).join(",")}}`; // sort() is by UTF-16 unit
  }
  throw new Error(`${typeof v} isn't allowed in canonical JSON`);
}

/**
 * Parses text that claims to be canonical, and refuses it if writing it out again gives anything different. That
 * catches duplicate keys, 1.0 for 1 and stray spaces: ways to show a reader one thing and hash another.
 */
export function parseCanonical(text: string): Json {
  const v = JSON.parse(text) as Json;
  if (canon(v) !== text) throw new Error("Not canonical");
  return v;
}
