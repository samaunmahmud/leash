package com.leash.proof;

import java.util.List;
import java.util.Map;

/**
 * Everything needed to check one agent's history without Leash: what the dashboard downloads as leash-proof.json.
 *
 * <p>Mandates and receipts travel as the exact text that was hashed, not as nested JSON, so re-formatting the file
 * can't break a hash.
 *
 * @param mandates the rules' canonical text, by hash
 */
public record Bundle(String format, String exportedAt, AgentRef agent, ChainRef chain, Map<String, String> mandates,
                     List<Entry> entries) {

    public record AgentRef(String id, String name) {}

    public record ChainRef(String id) {}

    /** @param prev the hash of the receipt before (or the chain's genesis value) */
    public record Entry(long seq, String prev, String hash, String body) {}
}
