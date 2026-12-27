package com.leash.audit;

import com.leash.ledger.EntryStatus;
import com.leash.ledger.LedgerEntry;
import com.leash.policy.Mandate;
import com.leash.policy.SpendSnapshot;
import com.leash.proof.Bundle;
import com.leash.proof.Canon;
import com.leash.proof.Proofs;
import com.leash.proof.Signatures;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Writes the receipts: one for each signature, decision, tug answer and change PayPal reports. Every write joins the
 * caller's transaction, so there can't be a decision without its receipt or a receipt for something that rolled back.
 */
@Service
public class AuditService {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Steps on the way, or already covered by the decision and tug receipts. */
    private static final Set<EntryStatus> NOT_SETTLEMENTS =
            EnumSet.of(EntryStatus.PROCESSING, EntryStatus.TUG_PENDING, EntryStatus.BLOCKED, EntryStatus.DENIED);

    public enum SignatureState {
        /** Nobody has signed this leash. It works as it always did; there's just no proof of who agreed to it. */
        UNSIGNED,
        /** The rules in force are exactly the ones that were signed. */
        SIGNED,
        /** Someone signed this leash, and the rules have changed since (or the signature no longer checks out). */
        CHANGED
    }

    /** What the dashboard shows on a leash card, and what the browser needs to sign: the chain and its newest receipt. */
    public record ProofStatus(SignatureState state, String keyId, Long signedAt, String chainId, long headSeq, String headHash) {}

    private record Signed(String keyId, String publicKey, String signature, String mandateHash, long anchorSeq,
                          String anchorHash, long at) {}

    private final AuditRepository repo;
    private final Clock clock;

    public AuditService(AuditRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    public void open(String agentId) {
        String id = UUID.randomUUID().toString();
        repo.open(agentId, id, Proofs.genesis(id), clock.instant());
    }

    // ── Signatures ──────────────────────────────────────────────────────────────────────────────────────────

    public ProofStatus status(Mandate m) {
        Signed s = lastSigned(m.agentId());
        var chain = repo.chain(m.agentId());
        return new ProofStatus(state(m, s), s == null ? null : s.keyId(), s == null ? null : s.at(),
                chain.map(AuditRepository.Chain::chainId).orElse(null), chain.map(AuditRepository.Chain::headSeq).orElse(0L),
                chain.map(AuditRepository.Chain::headHash).orElse(null));
    }

    public SignatureState state(Mandate m) {
        return state(m, lastSigned(m.agentId()));
    }

    /**
     * Compares the rules in force with the signed ones, and checks the signature again rather than trusting that it was
     * checked once: a leash edited straight in the database has to be noticed here, before it's spent under.
     */
    private SignatureState state(Mandate m, Signed s) {
        if (s == null) return SignatureState.UNSIGNED;
        boolean same = s.mandateHash().equals(Proofs.mandateHash(Proofs.terms(m)));
        String chainId = repo.chain(m.agentId()).map(AuditRepository.Chain::chainId).orElse("");
        return same && Signatures.valid(s.publicKey(), s.signature(),
                Proofs.mandateStatement(chainId, s.anchorSeq(), s.anchorHash(), s.mandateHash()))
                ? SignatureState.SIGNED : SignatureState.CHANGED;
    }

    /** What the browser sends after signing. The mandate itself isn't in it: the signature is checked against ours. */
    public record MandateSignature(String publicKey, String signature, String mandateHash, long anchorSeq) {}

    /** Records the owner's signature on the mandate as it is now. Refuses one for any other wording. */
    @Transactional
    public void sign(Mandate m, MandateSignature sig) {
        String terms = Proofs.terms(m);
        String hash = Proofs.mandateHash(terms);
        if (!hash.equals(sig.mandateHash())) {
            throw new IllegalStateException("The rules changed while you were signing. Check them and sign again.");
        }
        AuditRepository.Chain chain = locked(m.agentId());
        String anchorHash = sig.anchorSeq() == 0 ? Proofs.genesis(chain.chainId())
                : repo.entry(m.agentId(), sig.anchorSeq()).map(Bundle.Entry::hash)
                        .orElseThrow(() -> new IllegalArgumentException("The signature refers to a receipt that doesn't exist."));
        long lastSignedSeq = repo.latest(m.agentId(), "MANDATE_SIGNED").map(Bundle.Entry::seq).orElse(0L);
        if (sig.anchorSeq() < lastSignedSeq) {
            throw new IllegalStateException("This signature is older than the one on record. Reload and sign again.");
        }
        if (!Signatures.valid(sig.publicKey(), sig.signature(), Proofs.mandateStatement(chain.chainId(), sig.anchorSeq(), anchorHash, hash))) {
            throw new IllegalArgumentException("The signature doesn't match these rules.");
        }
        repo.saveMandate(m.agentId(), hash, terms);
        Map<String, Object> body = new HashMap<>();
        body.put("mandateHash", hash);
        body.put("anchorSeq", sig.anchorSeq());
        body.put("anchorHash", anchorHash);
        body.put("keyId", Signatures.keyId(sig.publicKey()));
        body.put("publicKey", sig.publicKey());
        body.put("signature", sig.signature());
        append(chain, "MANDATE_SIGNED", null, body);
    }

    // ── Receipts ────────────────────────────────────────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.MANDATORY)
    public void decided(LedgerEntry e, Mandate m, SpendSnapshot spend) {
        String terms = Proofs.terms(m);
        String hash = Proofs.mandateHash(terms);
        repo.saveMandate(e.agentId(), hash, terms);
        var r = e.request();
        Map<String, Object> request = new HashMap<>();
        request.put("merchant", Canon.repair(r.merchant()));
        request.put("category", Canon.repair(r.category()));
        request.put("description", Canon.repair(r.description()));
        request.put("amountMinor", r.amountMinor());
        request.put("currency", r.currency());
        request.put("mandateId", Canon.repair(r.mandateId()));
        request.put("task", Canon.repair(r.task()));
        request.put("reason", Canon.repair(r.reason()));
        request.put("sourceUrl", Canon.repair(r.sourceUrl()));
        request.put("requestedAt", r.requestedAt().toEpochMilli());
        Map<String, Object> body = new HashMap<>();
        body.put("entryId", e.id());
        body.put("mandateHash", hash);
        body.put("outcome", e.decision().outcome().name());
        body.put("reasons", e.decision().reasons().stream().map(x -> {
            Map<String, Object> reason = new HashMap<>();
            reason.put("code", x.code().name());
            reason.put("message", Canon.repair(x.message()));
            reason.put("evidence", Canon.repair(x.evidence()));
            return reason;
        }).toList());
        body.put("riskExplanation", Canon.repair(e.riskExplanation()));
        body.put("request", request);
        // What the engine was told about past spending, so anyone can run the same rules on the same inputs.
        body.put("spend", Map.of("spentMinor", spend.spentInPeriodMinor(), "lastHour", spend.purchasesLastHour(), "revoked", spend.agentRevoked()));
        append(locked(e.agentId()), "DECISION", e.id(), body);
    }

    /** The owner's signature on a tug answer: which key, and the signature over the decision's hash. */
    public record AnswerSignature(String keyId, String signature) {}

    /**
     * Records a tug answer. The signature is optional (the owner may be on a device without the key), and the receipt
     * says which it was. A signature that's there but wrong is refused outright rather than recorded as unsigned.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void answered(LedgerEntry e, String answer, AnswerSignature sig) {
        var decision = repo.decisionFor(e.id());
        if (decision.isEmpty()) {
            if (sig != null) throw new IllegalStateException("This purchase was made before Leash kept receipts, so its answer can't be signed.");
            return;
        }
        AuditRepository.Chain chain = locked(e.agentId());
        if (sig != null) {
            Signed owner = lastSigned(e.agentId());
            if (owner == null || !owner.keyId().equals(sig.keyId())) {
                throw new IllegalStateException("That isn't the key that signed this leash. Sign the leash on this device first.");
            }
            if (!Signatures.valid(owner.publicKey(), sig.signature(),
                    Proofs.tugStatement(chain.chainId(), e.id(), decision.get().hash(), answer))) {
                throw new IllegalArgumentException("The signature doesn't match this answer.");
            }
        }
        Map<String, Object> body = new HashMap<>();
        body.put("entryId", e.id());
        body.put("decisionHash", decision.get().hash());
        body.put("answer", answer);
        body.put("keyId", sig == null ? null : sig.keyId());
        body.put("signature", sig == null ? null : sig.signature());
        append(chain, "TUG_ANSWERED", e.id(), body);
    }

    /** Records where the money got to. Purchases from before receipts existed have no decision to point at, so none. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void settled(LedgerEntry e) {
        if (NOT_SETTLEMENTS.contains(e.status()) || repo.decisionFor(e.id()).isEmpty()) return;
        Map<String, Object> body = new HashMap<>();
        body.put("entryId", e.id());
        body.put("status", e.status().name());
        body.put("orderId", e.paypalOrderId());
        body.put("captureId", e.paypalCaptureId());
        body.put("refundId", e.paypalRefundId());
        append(locked(e.agentId()), "SETTLEMENT", e.id(), body);
    }

    private AuditRepository.Chain locked(String agentId) {
        open(agentId);
        return repo.lock(agentId);
    }

    private void append(AuditRepository.Chain chain, String type, String entryId, Map<String, Object> body) {
        long seq = chain.headSeq() + 1;
        body.put("v", 1);
        body.put("type", type);
        body.put("chain", chain.chainId());
        body.put("agentId", chain.agentId());
        body.put("seq", seq);
        body.put("at", clock.instant().toEpochMilli());
        String text = Canon.of(body);
        repo.append(chain.agentId(), type, entryId,
                new Bundle.Entry(seq, chain.headHash(), Proofs.receiptHash(chain.headHash(), text), text));
    }

    // ── Reading ─────────────────────────────────────────────────────────────────────────────────────────────

    /** Repeatable read: a receipt added halfway through would otherwise refer to a mandate that isn't in the file. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Bundle bundle(String agentId, String agentName) {
        String chainId = repo.chain(agentId).map(AuditRepository.Chain::chainId)
                .orElseThrow(() -> new com.leash.api.NotFoundException(agentId + " has no receipts yet"));
        return new Bundle(Proofs.FORMAT, Instant.now(clock).toString(), new Bundle.AgentRef(agentId, agentName),
                new Bundle.ChainRef(chainId), repo.mandates(agentId), repo.entries(agentId));
    }

    public List<Bundle.Entry> receiptsFor(String entryId) {
        return repo.entriesFor(entryId);
    }

    private Signed lastSigned(String agentId) {
        return repo.latest(agentId, "MANDATE_SIGNED").map(e -> {
            JsonNode b = JSON.readTree(e.body());
            return new Signed(b.get("keyId").asString(), b.get("publicKey").asString(), b.get("signature").asString(),
                    b.get("mandateHash").asString(), b.get("anchorSeq").asLong(), b.get("anchorHash").asString(), b.get("at").asLong());
        }).orElse(null);
    }
}
