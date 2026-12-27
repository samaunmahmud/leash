package com.leash.api;

import com.leash.ledger.LedgerService;
import com.leash.mandate.MandateInput;
import com.leash.mandate.MandateService;
import com.leash.mandate.MandateService.Leash;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/leashes")
public class LeashController {

    private final MandateService leashes;
    private final LedgerService ledger;
    private final com.leash.agent.AgentKeys keys;
    private final com.leash.config.LeashProperties props;
    private final com.leash.audit.AuditService audit;

    public LeashController(MandateService leashes, LedgerService ledger, com.leash.agent.AgentKeys keys,
                           com.leash.config.LeashProperties props, com.leash.audit.AuditService audit) {
        this.leashes = leashes;
        this.ledger = ledger;
        this.keys = keys;
        this.props = props;
        this.audit = audit;
    }

    /**
     * Issues (or rotates) this agent's key and returns it once, with the MCP URL. The old key stops working at once.
     * Owner only: with {@code LEASH_OWNER_PASSPHRASE} set (or in public demo mode) it needs the passphrase.
     */
    @com.leash.auth.OwnerOnly
    @PostMapping("/{agentId}/key")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentKey issueKey(@PathVariable String agentId) {
        var issued = keys.issue(agentId);
        return new AgentKey(agentId, issued.key(), issued.prefix(), props.publicUrl() + "/mcp");
    }

    public record AgentKey(String agentId, String key, String prefix, String mcpUrl) {}

    /** A leash plus how much of its length is used this period: what a leash card shows. */
    /** @param proof whether the owner signed these rules, and the newest receipt
     *  @param keyPrefix the start of the agent's live key, or null if it has none (never the key itself) */
    public record LeashCard(com.leash.agent.Agent agent, com.leash.policy.Mandate mandate, String sourceText,
                            LedgerService.Usage usage, String keyPrefix, com.leash.audit.AuditService.ProofStatus proof) {
        static LeashCard of(Leash l, LedgerService ledger, com.leash.agent.AgentKeys keys, com.leash.audit.AuditService audit) {
            return new LeashCard(l.agent(), l.mandate(), l.sourceText(), ledger.usage(l.mandate()),
                    keys.prefixFor(l.agent().id()).orElse(null), audit.status(l.mandate()));
        }
    }

    @GetMapping
    public List<LeashCard> list() {
        return leashes.list().stream().map(l -> LeashCard.of(l, ledger, keys, audit)).toList();
    }

    @GetMapping("/{agentId}")
    public LeashCard get(@PathVariable String agentId) {
        return LeashCard.of(leashes.get(agentId), ledger, keys, audit);
    }

    @com.leash.auth.OwnerOnly
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Leash create(@Valid @RequestBody NewLeash body) {
        return leashes.create(body.agentName(), body.kind(), body.mandate());
    }

    @com.leash.auth.OwnerOnly
    @PutMapping("/{agentId}/mandate")
    public Leash updateMandate(@PathVariable String agentId, @Valid @RequestBody MandateInput body) {
        return leashes.updateMandate(agentId, body);
    }

    /** Snap back: revoke the agent instantly. */
    @com.leash.auth.DemoScoped(com.leash.auth.DemoScoped.Target.AGENT)
    @PostMapping("/{agentId}/snap")
    public Leash snap(@PathVariable String agentId) {
        return leashes.snap(agentId);
    }

    /** Undo a snap back. */
    @com.leash.auth.DemoScoped(com.leash.auth.DemoScoped.Target.AGENT)
    @PostMapping("/{agentId}/releash")
    public Leash releash(@PathVariable String agentId) {
        return leashes.releash(agentId);
    }

    public record NewLeash(@NotBlank String agentName, String kind, @NotNull @Valid MandateInput mandate) {}
}
