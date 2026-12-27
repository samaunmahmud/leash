package com.leash.audit;

import com.leash.proof.Bundle;
import com.leash.store.Db;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Stores the receipt chains. There's no update for a receipt: the only write is to add one at the end. */
@Repository
public class AuditRepository {

    public record Chain(String agentId, String chainId, long headSeq, String headHash) {}

    private final JdbcClient jdbc;

    public AuditRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Starts a chain if the agent has none. Two callers at once is fine: one insert wins and the other does nothing. */
    public void open(String agentId, String chainId, String genesis, Instant now) {
        jdbc.sql("INSERT INTO proof_chains (agent_id, chain_id, head_seq, head_hash, created_at) VALUES (?, ?, 0, ?, ?) "
                        + "ON CONFLICT DO NOTHING")
                .params(agentId, chainId, genesis, Db.ts(now)).update();
    }

    public Optional<Chain> chain(String agentId) {
        return jdbc.sql("SELECT * FROM proof_chains WHERE agent_id = ?").param(agentId).query(AuditRepository::map).optional();
    }

    /**
     * Reads the head and holds it until the transaction ends. A decision, a tug answer and a PayPal webhook can arrive
     * together; without the lock two receipts could claim the same place in the chain.
     */
    public Chain lock(String agentId) {
        return jdbc.sql("SELECT * FROM proof_chains WHERE agent_id = ? FOR UPDATE").param(agentId).query(AuditRepository::map).single();
    }

    public void append(String agentId, String type, String entryId, Bundle.Entry e) {
        jdbc.sql("INSERT INTO proof_entries (agent_id, seq, type, entry_id, prev_hash, hash, body) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(agentId, e.seq(), type, entryId, e.prev(), e.hash(), e.body()).update();
        jdbc.sql("UPDATE proof_chains SET head_seq = ?, head_hash = ? WHERE agent_id = ?")
                .params(e.seq(), e.hash(), agentId).update();
    }

    public void saveMandate(String agentId, String hash, String terms) {
        jdbc.sql("INSERT INTO proof_mandates (agent_id, hash, body) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(agentId, hash, terms).update();
    }

    public Map<String, String> mandates(String agentId) {
        Map<String, String> out = new TreeMap<>();
        jdbc.sql("SELECT hash, body FROM proof_mandates WHERE agent_id = ?").param(agentId)
                .query((rs, i) -> out.put(rs.getString("hash"), rs.getString("body"))).list();
        return out;
    }

    public List<Bundle.Entry> entries(String agentId) {
        return jdbc.sql("SELECT * FROM proof_entries WHERE agent_id = ? ORDER BY seq").param(agentId)
                .query(AuditRepository::mapEntry).list();
    }

    public List<Bundle.Entry> entriesFor(String entryId) {
        return jdbc.sql("SELECT * FROM proof_entries WHERE entry_id = ? ORDER BY seq").param(entryId)
                .query(AuditRepository::mapEntry).list();
    }

    public Optional<Bundle.Entry> entry(String agentId, long seq) {
        return jdbc.sql("SELECT * FROM proof_entries WHERE agent_id = ? AND seq = ?").params(agentId, seq)
                .query(AuditRepository::mapEntry).optional();
    }

    public Optional<Bundle.Entry> latest(String agentId, String type) {
        return jdbc.sql("SELECT * FROM proof_entries WHERE agent_id = ? AND type = ? ORDER BY seq DESC LIMIT 1")
                .params(agentId, type).query(AuditRepository::mapEntry).optional();
    }

    public Optional<Bundle.Entry> decisionFor(String entryId) {
        return jdbc.sql("SELECT * FROM proof_entries WHERE entry_id = ? AND type = 'DECISION'").param(entryId)
                .query(AuditRepository::mapEntry).optional();
    }

    /** The demo reset only: these agents' chains go with their ledger, and new ones (with new IDs) start. */
    public void deleteForAgents(Collection<String> agentIds) {
        if (agentIds.isEmpty()) return;
        for (String table : List.of("proof_entries", "proof_mandates", "proof_chains")) {
            jdbc.sql("DELETE FROM " + table + " WHERE agent_id IN (:ids)").param("ids", List.copyOf(agentIds)).update();
        }
    }

    private static Chain map(ResultSet rs, int row) throws SQLException {
        return new Chain(rs.getString("agent_id"), rs.getString("chain_id"), rs.getLong("head_seq"), rs.getString("head_hash"));
    }

    private static Bundle.Entry mapEntry(ResultSet rs, int row) throws SQLException {
        return new Bundle.Entry(rs.getLong("seq"), rs.getString("prev_hash"), rs.getString("hash"), rs.getString("body"));
    }
}
