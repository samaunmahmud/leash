import { fromBase64, sha256 } from "./proofs";

export const KEY_TYPE = { name: "ECDSA", namedCurve: "P-256" } as const;
export const SIGN_WITH = { name: "ECDSA", hash: "SHA-256" } as const;

/** A key's fingerprint: SHA-256 of its public half. */
export const keyIdOf = (publicKey: string) => sha256(fromBase64(publicKey));

export async function signatureValid(publicKey: string, signature: string, message: Uint8Array<ArrayBuffer>): Promise<boolean> {
  try {
    const sig = fromBase64(signature);
    if (sig.length !== 64) return false;
    const key = await crypto.subtle.importKey("spki", fromBase64(publicKey), KEY_TYPE, false, ["verify"]);
    return await crypto.subtle.verify(SIGN_WITH, key, sig, message);
  } catch {
    return false; // not a P-256 key, or not base64
  }
}
