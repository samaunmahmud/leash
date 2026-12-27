package com.leash.proof;

import com.leash.policy.Mandate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/**
 * What gets hashed and what gets signed. Plain Java: no Spring, no database, no clock.
 *
 * <p>Every hash and signature starts with a label saying what it's for, then a zero byte. Without it, bytes signed as
 * one thing could be replayed as another (a yes to one purchase passed off as a signature on a whole mandate).
 */
public final class Proofs {
    private Proofs() {}

    public static final String FORMAT = "leash.proof.v1";
    private static final String GENESIS = "leash.genesis.v1";
    private static final String MANDATE = "leash.mandate.v1";
    private static final String RECEIPT = "leash.receipt.v1";
    private static final String SIGN_MANDATE = "leash.mandate-signature.v1";
    private static final String SIGN_TUG = "leash.tug-answer.v1";
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /** The value the first receipt links back to. Tied to the chain's random ID, so chains can't be spliced. */
    public static String genesis(String chainId) {
        return sha256(GENESIS, utf8(chainId));
    }

    /** Every rule on the leash, as canonical JSON. A field left out here would be a rule nobody signed. */
    public static String terms(Mandate m) {
        Map<String, Object> t = new HashMap<>();
        t.put("active", m.active());
        t.put("agentId", m.agentId());
        t.put("allowedCategories", sorted(m.allowedCategories()));
        t.put("allowedMerchants", sorted(m.allowedMerchants()));
        t.put("autoApproveUpToMinor", m.autoApproveUpToMinor());
        t.put("blockedCategories", sorted(m.blockedCategories()));
        t.put("blockedMerchants", sorted(m.blockedMerchants()));
        t.put("currency", m.currency());
        t.put("id", m.id());
        t.put("maxPurchasesPerHour", m.maxPurchasesPerHour());
        t.put("name", m.name());
        t.put("perPurchaseMaxMinor", m.perPurchaseMaxMinor());
        t.put("period", m.period().name());
        t.put("periodLimitMinor", m.periodLimitMinor());
        t.put("quietEnd", time(m.quietEnd()));
        t.put("quietStart", time(m.quietStart()));
        return Canon.of(t);
    }

    public static String mandateHash(String terms) {
        return sha256(MANDATE, utf8(terms));
    }

    /** Includes the hash before it, so changing any receipt changes every hash after it. */
    public static String receiptHash(String prevHash, String body) {
        return sha256(RECEIPT, HexFormat.of().parseHex(prevHash), utf8(body));
    }

    /**
     * What the owner's key signs to agree to a mandate. The anchor is a receipt already in the chain: it dates the
     * signature against the history the owner had seen, so an old signature on looser rules can't be brought back.
     */
    public static byte[] mandateStatement(String chainId, long anchorSeq, String anchorHash, String mandateHash) {
        return labelled(SIGN_MANDATE, utf8(Canon.of(Map.of("anchorHash", anchorHash, "anchorSeq", anchorSeq,
                "chain", chainId, "mandateHash", mandateHash))));
    }

    /**
     * What the owner's key signs to answer a tug. It names the decision by its hash, which covers the shop, the
     * amount and everything before it in the chain, so the answer can't be moved to another purchase.
     */
    public static byte[] tugStatement(String chainId, String entryId, String decisionHash, String answer) {
        return labelled(SIGN_TUG, utf8(Canon.of(Map.of("answer", answer, "chain", chainId,
                "decisionHash", decisionHash, "entryId", entryId))));
    }

    private static java.util.List<String> sorted(Set<String> values) {
        return values.stream().sorted().toList();
    }

    private static String time(LocalTime t) {
        if (t == null) return null;
        if (t.getSecond() != 0 || t.getNano() != 0) throw new IllegalArgumentException("Quiet hours are whole minutes");
        return t.format(HH_MM);
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] labelled(String label, byte[]... parts) {
        var out = new java.io.ByteArrayOutputStream();
        out.writeBytes(utf8(label));
        out.write(0);
        for (byte[] p : parts) out.writeBytes(p);
        return out.toByteArray();
    }

    private static String sha256(String label, byte[]... parts) {
        return sha256(labelled(label, parts));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
