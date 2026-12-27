package com.leash.proof;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tries to break the claim "any later edit is detectable" instead of confirming it: thousands of random edits to a good
 * proof, looking for one the verifier lets through.
 */
class ProofTamperTest {

    static final Bundle GOOD = Fixture.bundle(Fixture.ROOT.get("good"));

    static boolean passes(List<Bundle.Entry> entries) {
        return ProofFixtureTest.VERIFIER.verify(new Bundle(GOOD.format(), GOOD.exportedAt(), GOOD.agent(), GOOD.chain(),
                GOOD.mandates(), entries)).ok();
    }

    @Test
    void theUntouchedProofPasses() {
        assertThat(passes(GOOD.entries())).isTrue();
    }

    @Test
    void noSingleCharacterEditGetsThrough() {
        Random rng = new Random(1);
        for (int n = 0; n < 4_000; n++) {
            var entries = new ArrayList<>(GOOD.entries());
            int i = rng.nextInt(entries.size());
            var e = entries.get(i);
            int at = rng.nextInt(e.body().length());
            char was = e.body().charAt(at);
            char now = (char) (32 + rng.nextInt(95));
            if (now == was) continue;
            String body = e.body().substring(0, at) + now + e.body().substring(at + 1);
            entries.set(i, new Bundle.Entry(e.seq(), e.prev(), e.hash(), body));
            assertThat(passes(entries)).as("receipt %d: '%s' to '%s' at %d", i + 1, was, now, at).isFalse();
        }
    }

    /** Dropping, repeating or moving receipts, except cutting the end off, which a file on its own can't show. */
    @Test
    void noReorderingGetsThrough() {
        Random rng = new Random(2);
        for (int n = 0; n < 4_000; n++) {
            var entries = new ArrayList<>(GOOD.entries());
            for (int k = rng.nextInt(3); k >= 0; k--) {
                var e = entries.remove(rng.nextInt(entries.size()));
                if (rng.nextInt(3) > 0) entries.add(rng.nextInt(entries.size() + 1), e);
                if (rng.nextInt(3) == 0) entries.add(rng.nextInt(entries.size() + 1), e);
            }
            boolean onlyCutShort = entries.equals(GOOD.entries().subList(0, Math.min(entries.size(), GOOD.entries().size())));
            assertThat(passes(entries)).isEqualTo(onlyCutShort);
        }
    }

    /**
     * The stronger attacker: full write access to the database, recomputing every hash after the edit. Anything before
     * the owner's last signature is still caught, because the signature covers the old hash and only their browser can
     * make a new one.
     */
    @Test
    void rehashingAfterAnEditIsCaughtUpToTheLastSignature() {
        int lastSigned = 12; // the receipt holding the last signature in the good proof; it's anchored to receipt 11
        for (int i = 0; i < lastSigned - 1; i++) {
            var entries = new ArrayList<>(GOOD.entries());
            var e = entries.get(i);
            String body = e.body().replaceFirst("\"at\":(\\d+)", "\"at\":1");
            assertThat(body).isNotEqualTo(e.body());
            String prev = e.prev();
            for (int j = i; j < entries.size(); j++) {
                var x = entries.get(j);
                String text = j == i ? body : x.body();
                String hash = Proofs.receiptHash(prev, text);
                entries.set(j, new Bundle.Entry(x.seq(), prev, hash, text));
                prev = hash;
            }
            assertThat(passes(entries)).as("rewritten from receipt %d", i + 1).isFalse();
        }
    }
}
