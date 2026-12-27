package com.leash.proof;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * Checks signatures made by a browser: ECDSA on P-256 with SHA-256. P-256 rather than Ed25519 because every browser's
 * WebCrypto has it. Leash only ever verifies: there's no signing code on the server, because a server that could sign
 * for the owner would prove nothing about the owner.
 */
public final class Signatures {
    private Signatures() {}

    private static final BigInteger P = new BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    private static final BigInteger N = new BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);
    private static final BigInteger B = new BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16);

    /** The key's fingerprint: SHA-256 of its public half. Throws if it isn't base64. */
    public static String keyId(String publicKey) {
        return Proofs.sha256(Base64.getDecoder().decode(publicKey));
    }

    /**
     * @param publicKey base64 SubjectPublicKeyInfo, what WebCrypto exports as "spki"
     * @param signature base64 r||s, 64 bytes, what WebCrypto's sign() returns
     */
    public static boolean valid(String publicKey, String signature, byte[] message) {
        try {
            byte[] sig = Base64.getDecoder().decode(signature);
            if (sig.length != 64) return false;
            // r or s of zero made Java accept a blank signature for any message (CVE-2022-21449). Fixed in the JDK
            // since, but this check costs nothing and doesn't depend on which JDK is running.
            if (!inRange(Arrays.copyOf(sig, 32)) || !inRange(Arrays.copyOfRange(sig, 32, 64))) return false;
            Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
            verifier.initVerify(p256(publicKey));
            verifier.update(message);
            return verifier.verify(sig);
        } catch (GeneralSecurityException | IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    private static ECPublicKey p256(String publicKey) throws GeneralSecurityException {
        byte[] der = Base64.getDecoder().decode(publicKey);
        var key = (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
        var params = key.getParams();
        boolean curve = params.getCurve().getField() instanceof ECFieldFp f && f.getP().equals(P)
                && params.getCurve().getB().equals(B) && params.getOrder().equals(N);
        BigInteger x = key.getW().getAffineX();
        BigInteger y = key.getW().getAffineY();
        // y² = x³ - 3x + b. A point that isn't on the curve isn't a public key.
        boolean onCurve = curve && y.multiply(y).subtract(x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B)).mod(P).signum() == 0;
        if (!onCurve) throw new GeneralSecurityException("Not a P-256 public key");
        return key;
    }

    private static boolean inRange(byte[] part) {
        BigInteger v = new BigInteger(1, part);
        return v.signum() > 0 && v.compareTo(N) < 0;
    }
}
