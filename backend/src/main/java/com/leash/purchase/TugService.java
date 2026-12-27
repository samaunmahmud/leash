package com.leash.purchase;

import com.leash.api.NotFoundException;
import com.leash.audit.AuditService;
import com.leash.ledger.EntryStatus;
import com.leash.ledger.LedgerEntry;
import com.leash.ledger.LedgerRepository;
import com.leash.ledger.LedgerRepository.Tug;
import com.leash.ledger.LedgerService;
import com.leash.mandate.MandateService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/** The human side of a tug: see what's waiting, then approve (pay) or deny. */
@Service
public class TugService {

    /** A tug with the purchase it's about. */
    public record TugView(Tug tug, LedgerEntry entry) {}

    private final LedgerRepository repo;
    private final LedgerService ledger;
    private final PaymentService payments;
    private final MandateService leashes;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public TugService(LedgerRepository repo, LedgerService ledger, PaymentService payments, MandateService leashes,
                      AuditService audit, TransactionTemplate tx) {
        this.repo = repo;
        this.ledger = ledger;
        this.payments = payments;
        this.leashes = leashes;
        this.audit = audit;
        this.tx = tx;
    }

    public List<TugView> list(String status) {
        return repo.tugs(status).stream().map(t -> new TugView(t, ledger.get(t.entryId()))).toList();
    }

    /**
     * Approves and pays. The tug's PENDING → APPROVED switch is a single conditional UPDATE, so a double click or
     * two open tabs can't both pay. A snapped-back agent can't be paid through an old tug: re-leash it first.
     */
    public TugView approve(String tugId, AuditService.AnswerSignature signature) {
        Tug tug = require(tugId);
        LedgerEntry entry = ledger.get(tug.entryId());
        if (leashes.get(entry.agentId()).agent().revoked()) {
            throw new IllegalStateException("This agent was snapped back. Re-leash it before approving its tugs.");
        }
        LedgerEntry processing = answer(tug, "APPROVED", signature, EntryStatus.PROCESSING, "Approved by you.");
        payments.pay(processing);
        return new TugView(require(tugId), ledger.get(entry.id()));
    }

    /** Denies. The pending amount stops counting toward the length straight away. */
    public TugView deny(String tugId, AuditService.AnswerSignature signature) {
        Tug tug = require(tugId);
        LedgerEntry entry = answer(tug, "DENIED", signature, EntryStatus.DENIED, "You said no.");
        return new TugView(require(tugId), entry);
    }

    /**
     * The answer, its receipt and the new status, all or nothing. Kept apart from paying, so no transaction is held
     * open while PayPal is called, and a bad signature leaves the tug waiting.
     */
    private LedgerEntry answer(Tug tug, String answer, AuditService.AnswerSignature signature, EntryStatus status, String detail) {
        return tx.execute(t -> {
            if (!repo.resolveTug(tug.id(), answer, ledger.now())) {
                throw new IllegalStateException("This tug was already answered (" + require(tug.id()).status() + ").");
            }
            LedgerEntry entry = ledger.get(tug.entryId());
            audit.answered(entry, answer, signature);
            return ledger.update(entry.withStatus(status, detail, ledger.now()));
        });
    }

    private Tug require(String id) {
        return repo.findTug(id).orElseThrow(() -> new NotFoundException("No tug " + id));
    }
}
