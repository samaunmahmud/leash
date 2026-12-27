package com.leash.api;

import com.leash.audit.AuditService;
import com.leash.auth.DemoScoped;
import com.leash.mandate.MandateService;
import com.leash.policy.PolicyEngine;
import com.leash.proof.Bundle;
import com.leash.proof.ProofVerifier;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Signing a leash, and reading back the evidence. See docs/signed-mandates.md. */
@RestController
public class ProofController {

    private final AuditService audit;
    private final MandateService leashes;
    private final ProofVerifier verifier;

    public ProofController(AuditService audit, MandateService leashes, PolicyEngine engine) {
        this.audit = audit;
        this.leashes = leashes;
        this.verifier = new ProofVerifier(engine);
    }

    public record SignatureBody(@NotBlank @Size(max = 200) String publicKey, @NotBlank @Size(max = 100) String signature,
                                @NotBlank @Size(max = 64) String mandateHash, @PositiveOrZero long anchorSeq) {}

    @DemoScoped(DemoScoped.Target.AGENT)
    @PostMapping("/api/leashes/{agentId}/signature")
    public AuditService.ProofStatus sign(@PathVariable String agentId, @Valid @RequestBody SignatureBody body) {
        return leashes.sign(agentId, new AuditService.MandateSignature(body.publicKey(), body.signature(), body.mandateHash(), body.anchorSeq()));
    }

    /** The whole chain and every mandate it refers to: enough to check this agent's history with no access to Leash. */
    @GetMapping("/api/leashes/{agentId}/proof")
    public Bundle proof(@PathVariable String agentId) {
        return audit.bundle(agentId, leashes.get(agentId).agent().name());
    }

    /**
     * The server's own check, for monitoring. It can only say the records are consistent with themselves: to check
     * Leash rather than ask it, download the proof and use the verifier page or tools/proof/leash_proof.py.
     */
    @GetMapping("/api/leashes/{agentId}/proof/verify")
    public ProofVerifier.Report verify(@PathVariable String agentId) {
        return verifier.verify(proof(agentId));
    }

    /** One purchase's receipts: the decision, the tug answer, and what PayPal did. Empty if it predates receipts. */
    @GetMapping("/api/ledger/{id}/receipts")
    public List<Bundle.Entry> receipts(@PathVariable String id) {
        return audit.receiptsFor(id);
    }
}
