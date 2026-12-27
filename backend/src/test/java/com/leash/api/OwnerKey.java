package com.leash.api;

import com.leash.proof.Proofs;
import com.leash.proof.Signatures;
import tools.jackson.databind.JsonNode;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Map;

/** Plays the owner's browser in tests: holds a key and signs what the API shows. The app itself has no signing code. */
final class OwnerKey {

    private final KeyPair pair;
    final String publicKey;
    final String keyId;

    OwnerKey() {
        try {
            var g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            pair = g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        keyId = Signatures.keyId(publicKey);
    }

    String sign(byte[] message) {
        try {
            var s = Signature.getInstance("SHA256withECDSAinP1363Format");
            s.initSign(pair.getPrivate());
            s.update(message);
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The signature request for a leash card as the API returned it. */
    Map<String, Object> signCard(JsonNode card) {
        var mandate = Http.JSON.treeToValue(card.get("mandate"), com.leash.policy.Mandate.class);
        String hash = Proofs.mandateHash(Proofs.terms(mandate));
        JsonNode p = card.get("proof");
        long seq = p.get("headSeq").asLong();
        return Map.of("publicKey", publicKey, "mandateHash", hash, "anchorSeq", seq, "signature",
                sign(Proofs.mandateStatement(p.get("chainId").asString(), seq, p.get("headHash").asString(), hash)));
    }

    /** The answer to a tug, from its decision receipt. */
    Map<String, Object> signAnswer(JsonNode decisionReceipt, String answer) {
        JsonNode body = Http.JSON.readTree(decisionReceipt.get("body").asString());
        return Map.of("keyId", keyId, "signature", sign(Proofs.tugStatement(body.get("chain").asString(),
                body.get("entryId").asString(), decisionReceipt.get("hash").asString(), answer)));
    }
}
