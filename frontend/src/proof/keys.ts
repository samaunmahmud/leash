import { toBase64 } from "./proofs";
import { KEY_TYPE, keyIdOf } from "./signatures";

// The owner's signing key. It's made in this browser and marked non-extractable, so no code can read it out again, not
// even Leash's own page: it can only be asked to sign. The server gets the public half and nothing else, because if
// Leash held this key too, a signature would prove nothing against Leash.

export interface OwnerKey {
  keyId: string;
  /** base64 SubjectPublicKeyInfo */
  publicKey: string;
  privateKey: CryptoKey;
}

/** Where the key lives. IndexedDB is the only browser storage that can hold a key without exposing its bytes. */
export interface KeyStore {
  get(): Promise<OwnerKey | null>;
  /** Saves the key unless there's one already, and returns whichever is now stored (two tabs may race). */
  add(key: OwnerKey): Promise<OwnerKey>;
}

const wait = <T>(r: IDBRequest<T>) => new Promise<T>((resolve, reject) => {
  r.onsuccess = () => resolve(r.result);
  r.onerror = () => reject(r.error);
});

async function withStore<T>(mode: IDBTransactionMode, use: (s: IDBObjectStore) => Promise<T>): Promise<T> {
  const open = indexedDB.open("leash-keys", 1);
  open.onupgradeneeded = () => open.result.createObjectStore("keys");
  const db = await wait(open);
  try {
    return await use(db.transaction("keys", mode).objectStore("keys"));
  } finally {
    db.close();
  }
}

export const browserStore: KeyStore = {
  get: () => withStore("readonly", async (s) => ((await wait(s.get("owner"))) as OwnerKey | undefined) ?? null),
  add: (key) => withStore("readwrite", async (s) => {
    const existing = (await wait(s.get("owner"))) as OwnerKey | undefined;
    if (existing) return existing;
    await wait(s.put(key, "owner"));
    return key;
  }),
};

/** Why signing can't work here, in words, or null if it can. */
export function signingUnavailable(): string | null {
  if (!globalThis.isSecureContext || !globalThis.crypto?.subtle) return "Signing needs a secure page (https, or localhost).";
  if (typeof indexedDB === "undefined") return "This browser can't store a signing key.";
  return null;
}

/** This browser's key, if it has one. A browser that blocks storage simply has none. */
export async function ownerKey(store: KeyStore = browserStore): Promise<OwnerKey | null> {
  try {
    return await store.get();
  } catch {
    return null;
  }
}

export async function ownerKeyOrNew(store: KeyStore = browserStore): Promise<OwnerKey> {
  const existing = await store.get().catch(() => null);
  if (existing) return existing;
  const pair = await crypto.subtle.generateKey(KEY_TYPE, false, ["sign", "verify"]);
  const publicKey = toBase64(new Uint8Array(await crypto.subtle.exportKey("spki", pair.publicKey)));
  try {
    return await store.add({ keyId: await keyIdOf(publicKey), publicKey, privateKey: pair.privateKey });
  } catch {
    // A key that's gone after a reload would leave signatures nobody can follow up on, so don't sign with one.
    throw new Error("This browser wouldn't save a signing key. Private windows often don't.");
  }
}
