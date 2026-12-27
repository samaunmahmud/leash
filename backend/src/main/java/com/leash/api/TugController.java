package com.leash.api;

import com.leash.audit.AuditService.AnswerSignature;
import com.leash.purchase.TugService;
import com.leash.purchase.TugService.TugView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/tugs")
public class TugController {

    private final TugService tugs;

    public TugController(TugService tugs) {
        this.tugs = tugs;
    }

    /** Pending tugs by default; {@code ?status=all} for history. */
    @GetMapping
    public List<TugView> list(@RequestParam(defaultValue = "PENDING") String status) {
        String s = status.toUpperCase(Locale.ROOT);
        if (!s.equals("ALL") && !s.equals("PENDING") && !s.equals("APPROVED") && !s.equals("DENIED")) {
            throw new IllegalArgumentException("status must be PENDING, APPROVED, DENIED or all");
        }
        return tugs.list(s.equals("ALL") ? null : s);
    }

    @com.leash.auth.DemoScoped(com.leash.auth.DemoScoped.Target.TUG)
    @PostMapping("/{id}/approve")
    public TugView approve(@PathVariable String id, @RequestBody(required = false) Answer body) {
        return tugs.approve(id, signature(body));
    }

    @com.leash.auth.DemoScoped(com.leash.auth.DemoScoped.Target.TUG)
    @PostMapping("/{id}/deny")
    public TugView deny(@PathVariable String id, @RequestBody(required = false) Answer body) {
        return tugs.deny(id, signature(body));
    }

    /** Optional: the owner's signature on this answer, when they're on the device that holds their key. */
    public record Answer(String keyId, String signature) {}

    private static AnswerSignature signature(Answer a) {
        if (a == null || (a.keyId() == null && a.signature() == null)) return null;
        if (a.keyId() == null || a.signature() == null) throw new IllegalArgumentException("Send both keyId and signature, or neither");
        return new AnswerSignature(a.keyId(), a.signature());
    }
}
