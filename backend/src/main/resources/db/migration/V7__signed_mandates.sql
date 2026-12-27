-- Signed mandates and the receipt chain (docs/signed-mandates.md). The ledger says what happened; these tables are the
-- evidence for it. Rows are only ever added, except by the demo reset, which starts the demo leashes' chains again.

-- One chain per agent, so one agent's proof can be shared without showing what the others bought.
CREATE TABLE proof_chains (
    agent_id    VARCHAR(64) PRIMARY KEY REFERENCES agents (id),
    chain_id    VARCHAR(64) NOT NULL UNIQUE,              -- random: a chain that was wiped can't pass as its successor
    head_seq    BIGINT      NOT NULL,                     -- the row that's locked while a receipt is added
    head_hash   CHAR(64)    NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE proof_entries (
    agent_id    VARCHAR(64) NOT NULL REFERENCES agents (id),
    seq         BIGINT      NOT NULL,
    type        VARCHAR(24) NOT NULL,                     -- MANDATE_SIGNED / DECISION / TUG_ANSWERED / SETTLEMENT
    entry_id    VARCHAR(80),                              -- the ledger entry it's about, if any
    prev_hash   CHAR(64)    NOT NULL,
    hash        CHAR(64)    NOT NULL,
    body        TEXT        NOT NULL,                     -- the exact canonical text that was hashed
    PRIMARY KEY (agent_id, seq)
);

CREATE INDEX proof_entries_entry ON proof_entries (entry_id);
CREATE INDEX proof_entries_type ON proof_entries (agent_id, type, seq);

-- The full wording of every mandate a receipt refers to, by hash. Editing a leash doesn't lose the old rules.
CREATE TABLE proof_mandates (
    agent_id    VARCHAR(64) NOT NULL REFERENCES agents (id),
    hash        CHAR(64)    NOT NULL,
    body        TEXT        NOT NULL,
    PRIMARY KEY (agent_id, hash)
);
