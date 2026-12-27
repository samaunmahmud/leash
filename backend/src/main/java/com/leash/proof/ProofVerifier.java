package com.leash.proof;

import com.leash.policy.Mandate;
import com.leash.policy.Outcome;
import com.leash.policy.Period;
import com.leash.policy.PolicyEngine;
import com.leash.policy.PurchaseRequest;
import com.leash.policy.RuleCode;
import com.leash.policy.SpendSnapshot;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Reads a proof from the first receipt to the last and reports everything that doesn't hold. It checks three things:
 * nothing was edited (hashes and links), the owner's key really signed what it's said to have signed, and Leash kept
 * its own rules (it re-runs the policy engine on every decision, and traces every payment back to a yes).
 *
 * <p>The dashboard runs the TypeScript twin (frontend/src/proof/verify.ts) in the browser, because asking Leash's own
 * server whether Leash's records are honest is not much of a check. This one exists for monitoring, and so that three
 * separate implementations have to agree.
 */
public final class ProofVerifier {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** @param code see docs/signed-mandates.md; {@code seq} 0 is about the file as a whole */
    public record Problem(long seq, String code) {}

    public record Summary(int entries, int decisions, int autoApproved, int signedDecisions, int answers,
                          int signedAnswers, int payments, List<String> keys, String headHash) {}

    public record Report(List<Problem> problems, Summary summary) {
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    private record Signer(long seq, String keyId, String publicKey, String mandateHash) {}

    private record Decided(Outcome outcome, String hash) {}

    private final PolicyEngine engine;

    public ProofVerifier(PolicyEngine engine) {
        this.engine = engine;
    }

    public Report verify(Bundle bundle) {
        List<Problem> problems = new ArrayList<>();
        String chain = bundle.chain().id();
        String agent = bundle.agent().id();
        if (!Proofs.FORMAT.equals(bundle.format())) problems.add(new Problem(0, "FORMAT"));

        Map<String, Mandate> mandates = new HashMap<>();
        new TreeMap<>(bundle.mandates()).forEach((hash, text) -> {
            try {
                Mandate m = mandate(parse(text));
                if (!Proofs.mandateHash(text).equals(hash)) throw new IllegalArgumentException("hash");
                mandates.put(hash, m);
            } catch (RuntimeException e) {
                problems.add(new Problem(0, "MANDATE_TEXT"));
            }
        });

        List<String> hashAt = new ArrayList<>(List.of(Proofs.genesis(chain)));
        Signer signer = null;
        Set<String> keys = new LinkedHashSet<>();
        Map<String, Decided> decisions = new HashMap<>();
        Map<String, String> answers = new HashMap<>();
        Set<String> paid = new HashSet<>();
        int decided = 0, autoApproved = 0, signedDecisions = 0, answered = 0, signedAnswers = 0;

        for (int i = 1; i <= bundle.entries().size(); i++) {
            Bundle.Entry e = bundle.entries().get(i - 1);
            final int at = i;
            java.util.function.Consumer<String> bad = code -> problems.add(new Problem(at, code));
            Map<String, Object> b = null;
            try {
                b = parse(e.body());
            } catch (RuntimeException ex) {
                bad.accept("NOT_CANONICAL");
            }
            if (e.seq() != i || (b != null && !isNumber(b.get("seq"), i))) bad.accept("SEQUENCE");
            if (!hashAt.getLast().equals(e.prev())) bad.accept("BROKEN_LINK");
            if (!hashOf(e).equals(e.hash())) bad.accept("ALTERED");
            hashAt.add(e.hash());
            if (b == null) continue;

            try {
                if (!chain.equals(text(b, "chain")) || !agent.equals(text(b, "agentId"))) bad.accept("WRONG_CHAIN");
                switch (text(b, "type")) {
                    case "MANDATE_SIGNED" -> {
                        long anchor = number(b, "anchorSeq");
                        String anchorHash = text(b, "anchorHash");
                        String mandateHash = text(b, "mandateHash");
                        if (anchor < 0 || anchor >= i || !hashAt.get((int) anchor).equals(anchorHash)) {
                            bad.accept("BAD_ANCHOR");
                        } else if (signer != null && anchor < signer.seq()) {
                            bad.accept("ROLLED_BACK");
                        }
                        if (!mandates.containsKey(mandateHash)) bad.accept("MANDATE_MISSING");
                        String key = text(b, "publicKey");
                        byte[] statement = Proofs.mandateStatement(chain, anchor, anchorHash, mandateHash);
                        if (Signatures.keyId(key).equals(text(b, "keyId")) && Signatures.valid(key, text(b, "signature"), statement)) {
                            signer = new Signer(i, text(b, "keyId"), key, mandateHash);
                            keys.add(signer.keyId());
                        } else {
                            bad.accept("BAD_SIGNATURE");
                        }
                    }
                    case "DECISION" -> {
                        decided++;
                        String entryId = text(b, "entryId");
                        Outcome outcome = Outcome.valueOf(text(b, "outcome"));
                        if (decisions.put(entryId, new Decided(outcome, e.hash())) != null) bad.accept("DUPLICATE");
                        Set<String> codes = list(b, "reasons").stream().map(r -> text(map(r), "code")).collect(Collectors.toSet());
                        if (Arrays.stream(RuleCode.values()).anyMatch(c -> codes.contains(c.name()) && !outcome.atLeast(c.forces()))) {
                            bad.accept("LOOSENED");
                        }
                        Mandate m = mandates.get(text(b, "mandateHash"));
                        if (m == null) {
                            bad.accept("MANDATE_MISSING");
                        } else if (!codes.containsAll(rules(m, agent, map(b.get("request")), map(b.get("spend"))))) {
                            bad.accept("RULE_SKIPPED");
                        }
                        if (outcome == Outcome.APPROVE) autoApproved++;
                        if (signer != null && signer.mandateHash().equals(text(b, "mandateHash"))) {
                            signedDecisions++;
                        } else if (signer != null && outcome == Outcome.APPROVE) {
                            bad.accept("UNSIGNED_APPROVAL");
                        }
                    }
                    case "TUG_ANSWERED" -> {
                        answered++;
                        String entryId = text(b, "entryId");
                        String decisionHash = text(b, "decisionHash");
                        String answer = text(b, "answer");
                        Decided d = decisions.get(entryId);
                        if (d == null || d.outcome() != Outcome.TUG || !d.hash().equals(decisionHash)) bad.accept("WRONG_ANSWER");
                        if (answers.put(entryId, answer) != null) bad.accept("DUPLICATE");
                        String signature = textOrNull(b, "signature");
                        if (signature != null) {
                            if (signer != null && signer.keyId().equals(textOrNull(b, "keyId"))
                                    && Signatures.valid(signer.publicKey(), signature, Proofs.tugStatement(chain, entryId, decisionHash, answer))) {
                                signedAnswers++;
                            } else {
                                bad.accept("BAD_SIGNATURE");
                            }
                        }
                    }
                    case "SETTLEMENT" -> {
                        String entryId = text(b, "entryId");
                        Decided d = decisions.get(entryId);
                        boolean allowed = d != null && (d.outcome() == Outcome.APPROVE
                                || d.outcome() == Outcome.TUG && "APPROVED".equals(answers.get(entryId)));
                        if (!allowed) bad.accept("UNAUTHORISED_PAYMENT");
                        if (textOrNull(b, "orderId") != null) paid.add(entryId);
                    }
                    default -> bad.accept("UNKNOWN_TYPE");
                }
            } catch (RuntimeException ex) {
                bad.accept("MALFORMED");
            }
        }
        return new Report(List.copyOf(problems), new Summary(bundle.entries().size(), decided, autoApproved,
                signedDecisions, answered, signedAnswers, paid.size(), List.copyOf(keys), hashAt.getLast()));
    }

    /** The codes the policy engine gives for this request, today, from what the receipt says it was shown. */
    Set<String> rules(Mandate m, String agentId, Map<String, Object> r, Map<String, Object> spend) {
        var request = new PurchaseRequest("check", agentId, text(r, "mandateId"), text(r, "merchant"), text(r, "category"),
                "", number(r, "amountMinor"), text(r, "currency"), null, null, null,
                Instant.ofEpochMilli(number(r, "requestedAt")));
        var snapshot = new SpendSnapshot(number(spend, "spentMinor"), Math.toIntExact(number(spend, "lastHour")),
                (Boolean) spend.get("revoked"));
        return engine.evaluate(m, request, snapshot).reasons().stream().map(x -> x.code().name()).collect(Collectors.toSet());
    }

    static Mandate mandate(Map<String, Object> t) {
        return new Mandate(text(t, "id"), text(t, "agentId"), text(t, "name"), text(t, "currency"),
                Period.valueOf(text(t, "period")), number(t, "periodLimitMinor"), number(t, "autoApproveUpToMinor"),
                number(t, "perPurchaseMaxMinor"), names(t, "allowedMerchants"), names(t, "blockedMerchants"),
                names(t, "allowedCategories"), names(t, "blockedCategories"),
                Math.toIntExact(number(t, "maxPurchasesPerHour")), time(t, "quietStart"), time(t, "quietEnd"),
                (Boolean) t.get("active"));
    }

    /**
     * Parses text that claims to be canonical, and refuses it if writing it out again gives anything different. That
     * catches duplicate keys, 1.0 for 1 and stray spaces: ways to show a reader one thing and hash another.
     */
    static Map<String, Object> parse(String text) {
        Object v = JSON.readValue(text, Object.class);
        if (!Canon.of(v).equals(text)) throw new IllegalArgumentException("Not canonical");
        return map(v);
    }

    private static String hashOf(Bundle.Entry e) {
        try {
            return Proofs.receiptHash(e.prev(), e.body());
        } catch (RuntimeException ex) {
            return ""; // prev isn't hex: nothing it could match
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object v) {
        if (!(v instanceof Map<?, ?>)) throw new IllegalArgumentException("Expected an object");
        return (Map<String, Object>) v;
    }

    private static List<?> list(Map<String, Object> m, String key) {
        return (List<?>) java.util.Objects.requireNonNull(m.get(key), key);
    }

    private static Set<String> names(Map<String, Object> m, String key) {
        return list(m, key).stream().map(String.class::cast).collect(Collectors.toSet());
    }

    private static String text(Map<String, Object> m, String key) {
        return (String) java.util.Objects.requireNonNull(m.get(key), key);
    }

    /** A field that may be null but must be there. */
    private static String textOrNull(Map<String, Object> m, String key) {
        if (!m.containsKey(key)) throw new IllegalArgumentException("Missing " + key);
        return (String) m.get(key);
    }

    private static long number(Map<String, Object> m, String key) {
        return ((Number) java.util.Objects.requireNonNull(m.get(key), key)).longValue();
    }

    private static boolean isNumber(Object v, long expected) {
        return v instanceof Number n && n.longValue() == expected;
    }

    private static LocalTime time(Map<String, Object> m, String key) {
        String s = textOrNull(m, key);
        return s == null ? null : LocalTime.parse(s);
    }
}
