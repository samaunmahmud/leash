package com.leash.purchase;

import com.leash.audit.AuditService;
import com.leash.ledger.EntryStatus;
import com.leash.ledger.LedgerEntry;
import com.leash.ledger.LedgerRepository;
import com.leash.ledger.LedgerService;
import com.leash.mandate.MandateService;
import com.leash.policy.Decision;
import com.leash.policy.Outcome;
import com.leash.policy.PolicyEngine;
import com.leash.policy.PurchaseRequest;
import com.leash.policy.Reason;
import com.leash.policy.RuleCode;
import com.leash.policy.SpendSnapshot;
import com.leash.risk.RiskChecker;
import com.leash.risk.RiskContext;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The core loop: an agent asks, Leash decides, the ledger records, PayPal pays (or a tug waits, or nothing happens).
 *
 * <p>Order matters and is the product's promise:
 * <ol>
 *   <li>The deterministic engine decides from the mandate and the ledger.</li>
 *   <li>If the owner signed the leash and the rules have changed since, an approval becomes a tug.</li>
 *   <li>Risk checks may only escalate that decision (APPROVE → TUG → BLOCK), never relax it.</li>
 *   <li>Exactly one ledger entry is written per request, blocked ones included.</li>
 *   <li>Only then is money touched, and only for APPROVE.</li>
 * </ol>
 */
@Service
public class PurchaseService {

    private final MandateService leashes;
    private final PolicyEngine engine;
    private final RiskChecker risk;
    private final LedgerService ledger;
    private final LedgerRepository repo;
    private final PaymentService payments;
    private final PageSource pages;
    private final AuditService audit;

    /**
     * One lock per agent: two requests from the same agent are decided one after the other, so they can't both see
     * the same remaining length and both get approved. (Single instance; several instances would need a DB lock.)
     */
    private final ConcurrentHashMap<String, Object> agentLocks = new ConcurrentHashMap<>();

    public PurchaseService(MandateService leashes, PolicyEngine engine, RiskChecker risk, LedgerService ledger,
                           LedgerRepository repo, PaymentService payments, PageSource pages,
                           AuditService audit) {
        this.leashes = leashes;
        this.engine = engine;
        this.risk = risk;
        this.ledger = ledger;
        this.repo = repo;
        this.payments = payments;
        this.pages = pages;
        this.audit = audit;
    }

    public PurchaseResult request(PurchaseCommand cmd) {
        var leash = leashes.get(cmd.agentId());
        String requestId = cmd.requestId() == null || cmd.requestId().isBlank()
                ? "req-" + UUID.randomUUID().toString().substring(0, 12)
                : cmd.requestId();

        LedgerEntry entry;
        synchronized (agentLocks.computeIfAbsent(cmd.agentId(), k -> new Object())) {
            var existing = repo.find(requestId);
            if (existing.isPresent()) {
                if (!existing.get().agentId().equals(cmd.agentId())) {
                    throw new IllegalArgumentException("requestId " + requestId + " is already used by another agent");
                }
                return PurchaseResult.of(existing.get(), true);
            }

            Instant now = ledger.now();
            var r = new PurchaseRequest(requestId, cmd.agentId(),
                    cmd.mandateId() == null || cmd.mandateId().isBlank() ? leash.mandate().id() : cmd.mandateId(),
                    cmd.merchant().trim(), cmd.category().trim().toLowerCase(Locale.ROOT), cmd.description().trim(),
                    cmd.amountMinor(), cmd.currency().toUpperCase(Locale.ROOT), cmd.task(), cmd.reason(),
                    cmd.sourceUrl(), now);

            SpendSnapshot spend = ledger.snapshot(leash.mandate(), leash.agent().revoked(), now);
            Decision decision = engine.evaluate(leash.mandate(), r, spend);
            // A revoked agent gets nothing else looked at, not even risk checks.
            String riskExplanation = null;
            if (!leash.agent().revoked()) {
                if (audit.state(leash.mandate()) == AuditService.SignatureState.CHANGED) {
                    decision = decision.escalate(List.of(new Reason(RuleCode.MANDATE_CHANGED,
                            "These rules aren't the ones you signed, so nothing is paid without you until you sign them again.")));
                }
                var ctx = new RiskContext(r, pages.textFor(r.sourceUrl(), cmd.pageText()), leash.mandate(),
                        history(cmd.agentId(), now));
                var assessment = risk.assessWithExplanation(ctx);
                decision = decision.escalate(assessment.reasons());
                riskExplanation = assessment.explanation();
            }

            EntryStatus status = switch (decision.outcome()) {
                case BLOCK -> EntryStatus.BLOCKED;
                case TUG -> EntryStatus.TUG_PENDING;
                // Recorded as PROCESSING (which counts toward the length) before PayPal is called, so the lock can be
                // released while PayPal works without another request slipping past the limit.
                case APPROVE -> EntryStatus.PROCESSING;
            };
            var tug = decision.outcome() == Outcome.TUG
                    ? new LedgerRepository.Tug("tug-" + requestId, requestId, "PENDING", now, null)
                    : null;
            entry = ledger.create(
                    new LedgerEntry(requestId, r, decision, riskExplanation, status, null, null, null, null, null, null, now, now), tug,
                    leash.mandate(), spend);
        }

        if (entry.decision().outcome() == Outcome.APPROVE) {
            entry = payments.pay(entry);
        }
        return PurchaseResult.of(ledger.get(entry.id()), false);
    }

    /** The agent's last 90 days, minus blocked attempts (an attack shouldn't teach Leash what "normal" is). */
    private List<RiskContext.Past> history(String agentId, Instant now) {
        return repo.since(agentId, now.minus(Duration.ofDays(90))).stream()
                .filter(e -> e.status() != EntryStatus.BLOCKED)
                .map(e -> new RiskContext.Past(e.request().merchant(), e.request().category(), e.request().description(),
                        e.request().amountMinor(), e.request().requestedAt()))
                .toList();
    }
}
