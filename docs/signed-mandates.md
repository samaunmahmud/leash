# Signed mandates and receipts

Leash used to ask you to trust its ledger. Now you sign the rules with a key only your browser holds, Leash writes a
chained receipt for every decision, and anyone can check the result without Leash's server, database or word.

**The question it answers:** when an agent has spent money, can you show which rules you agreed to, what the agent asked
for, which rules fired, and which PayPal order followed?

## Why it's worth having

- An analysis of Google's Agent Payments Protocol lists an attacker who can
  ["deny a legitimately authorized transaction through weaknesses in evidence retention or mandate-chain auditability"](https://arxiv.org/abs/2608.23858).
- Mastercard's [Verifiable Intent](https://www.mastercard.com/global/en/news-and-trends/stories/2026/verifiable-intent.html),
  developed with Google, describes a tamper-resistant record of what a user authorised.
- Lawyers say [questions remain](https://www.debevoise.com/insights/publications/2026/12/consumer-ai-agents-in-financial-services-emerging)
  about how existing requirements apply to transactions a consumer's AI agent starts.

Leash's format is its own. It isn't AP2 or Verifiable Intent, it isn't compatible with either, and nobody outside this
project has reviewed it.

## Using it

1. On **Leashes**, press **Sign the rules**. The panel lists every rule you're about to sign. A new leash is signed when
   you confirm it.
2. Answer tugs with **Sign and approve** or **Sign and deny**. The signature names that one purchase and that one answer.
3. Open **Proof**. Your browser downloads the receipts and checks them itself. **Try changing a receipt** edits a copy in
   the tab so you can watch the check fail.
4. **Download proof** saves the whole history as one file. Check it later, or on another machine:
   - **Get the offline checker** saves `leash-verifier.html`, a single page that opens from disk. Its content security policy
     blocks every network request.
   - Or use Python, which shares no code with the app:

     ```bash
     pip install cryptography
     python3 tools/proof/leash_proof.py verify leash-proof.json
     ```

Get the checker before you need it, or from this repository. A checker downloaded from a server you've stopped trusting
is only as good as that server.

### What changes in how Leash decides

Signing is optional, and an unsigned leash decides as it did before. Once a leash is signed, a new rule applies: if the
rules in force aren't the ones you signed, or the signature no longer verifies, `MANDATE_CHANGED` turns every approval
into a tug until you sign again. Like the risk checks, it can only make a decision stricter.

## How it works

### The key

ECDSA P-256, made by WebCrypto in your browser, marked non-extractable and kept in IndexedDB. Scripts can ask it to sign
but can't read it out. Leash receives the public half only: if Leash held the private key too, a signature would prove
nothing against Leash.

There's no recovery. Clear the site's data and the key is gone; signing again makes a new one. Every key that has ever
signed is listed in the proof, and the Proof page marks which one belongs to the browser you're using.

### Canonical JSON

Java, TypeScript and Python must hash exactly the same bytes, so receipts and mandates are written in
[RFC 8785](https://www.rfc-editor.org/rfc/rfc8785) form: no spaces, keys in UTF-16 order, one way to escape each
character. Leash allows less than the RFC does. Numbers must be whole and within ±(2^53 − 1), the range JavaScript holds
exactly. Money is already in minor units, so nothing needs a decimal, and number formatting is where implementations
usually disagree. Amounts above that range are refused with a 400.

A receipt is stored as text and hashed as text. The verifier re-writes what it parsed and refuses any difference, so a
duplicate key or a stray space can't hide a second meaning.

### Hashes and signatures

Every hash is `SHA-256(label ‖ 0x00 ‖ data)`. The label says what the bytes are for, so a signature made over one kind of
thing can't be presented as another.

| Label | Data |
|---|---|
| `leash.genesis.v1` | The chain ID. This is the first receipt's `prev`. |
| `leash.mandate.v1` | The mandate's canonical text |
| `leash.receipt.v1` | The previous hash (32 raw bytes), then the receipt's canonical text |

Signatures are ECDSA P-256 with SHA-256, as 64 raw bytes (`r ‖ s`) in base64, over `label ‖ 0x00 ‖ canonical JSON`:

| Label | Signed statement |
|---|---|
| `leash.mandate-signature.v1` | `{anchorHash, anchorSeq, chain, mandateHash}` |
| `leash.tug-answer.v1` | `{answer, chain, decisionHash, entryId}` |

The **anchor** is the newest receipt your browser had seen when you signed. It does two jobs: an old signature can't be
brought back later to restore looser rules, and each signature also vouches that the history before it was what you saw.
A public key's ID is the SHA-256 of its SPKI bytes.

### Receipts

Each agent has one chain with a random ID. Receipts share `v`, `seq`, `chain`, `agentId`, `at` and `type`, and are written
in the same database transaction as the change they record.

| Type | What it adds |
|---|---|
| `MANDATE_SIGNED` | `mandateHash`, `anchorSeq`, `anchorHash`, `publicKey`, `keyId`, `signature` |
| `DECISION` | `entryId`, `mandateHash`, `request`, `spend` (spent so far, purchases in the last hour, revoked or not), `reasons`, `riskExplanation`, `outcome` |
| `TUG_ANSWERED` | `entryId`, `decisionHash`, `answer`, and `keyId` and `signature` if it was signed |
| `SETTLEMENT` | `entryId`, `status`, `orderId`, `captureId`, `refundId` |

A proof file (`leash.proof.v1`) holds the agent, the chain ID, the text of every mandate by hash, and the receipts.

### API

| Endpoint | |
|---|---|
| `POST /api/leashes/{agentId}/signature` | Store a signature. Leash verifies it first. |
| `GET /api/leashes/{agentId}/proof` | The proof file |
| `GET /api/leashes/{agentId}/proof/verify` | The server checking itself. Useful for monitoring, but not evidence. |
| `GET /api/ledger/{id}/receipts` | One purchase's receipts |

### Where the code is

| | |
|---|---|
| `backend/…/proof/` | Canonical JSON, hashes, signatures and verifier. Plain Java, no framework. |
| `backend/…/audit/` | Storing receipts and checking signatures as they arrive |
| `frontend/src/proof/` | The same in TypeScript, plus the browser key |
| `frontend/src/verifier/` | The offline page |
| `tools/proof/` | The Python reference, and the script that writes the shared fixture |

## What the verifier catches

It also re-runs the leash rules against each receipt's own request and running total, so a receipt that is intact but
wrong is caught too.

| Code | Meaning |
|---|---|
| `FORMAT` | A format this checker doesn't know |
| `MANDATE_TEXT` | A mandate's wording doesn't match its hash |
| `NOT_CANONICAL` | A receipt's text isn't in canonical form |
| `SEQUENCE` | A receipt is missing, repeated or moved |
| `BROKEN_LINK` | It doesn't follow from the receipt before |
| `ALTERED` | It was changed after it was written |
| `WRONG_CHAIN` | It belongs to another agent or chain |
| `BAD_ANCHOR` | The history isn't the one the owner signed over |
| `ROLLED_BACK` | An older signature was brought back after a newer one |
| `BAD_SIGNATURE` | The signature is invalid, or from another key |
| `MANDATE_MISSING` | The rules it cites aren't in the proof |
| `DUPLICATE` | One purchase decided or answered twice |
| `LOOSENED` | The decision is softer than its own reasons allow |
| `RULE_SKIPPED` | A rule should have fired and isn't mentioned |
| `UNSIGNED_APPROVAL` | Approved automatically under rules the owner hadn't signed, after they had signed some |
| `WRONG_ANSWER` | An answer to a different purchase, or one that never asked |
| `UNAUTHORISED_PAYMENT` | Money moved without an approval |
| `UNKNOWN_TYPE`, `MALFORMED` | A receipt this checker can't read |

## What it does not prove

- **That a person meant it.** A signature shows that a key signed. It can't show that somebody read the rules, or who was
  at the keyboard.
- **That the record is complete.** Someone with the database can drop receipts from the end, or rewrite everything after
  your last signature and recompute the hashes. The file alone still looks fine. Comparing with something older catches
  it: your browser remembers the last receipt it saw for each agent and warns you, and so does any proof you downloaded
  earlier. The shared fixture includes both cases, marked as undetectable, so this limit is tested too.
- **That the inputs were true.** The request, the running total and the times are what Leash wrote down. The agent
  doesn't sign its requests.
- **That PayPal agrees.** Order, capture and refund IDs are recorded, not confirmed. Look them up in PayPal.
- **That the key is yours, to a stranger.** Someone with the database could sign with a key of their own. You would see a
  key that isn't this browser's; a third party would have to ask you which key is yours.
- **Anything, if the page itself is hostile.** The dashboard's JavaScript comes from Leash. A compromised server could
  show you one set of rules and have your key sign another. The offline checker shows what was really signed, but only
  afterwards.
- **Legal standing.** This is evidence, not a legal opinion about it.

Purchases made before receipts existed, and the demo's seeded examples, have no receipts, and the Proof page says how
many rows that is. A demo reset deletes the demo agents'
chains and starts new ones. **Run demo** normally resets first, but not when this browser has signed a demo leash.

## How it's tested

`tools/proof/make_fixture.py` writes `testdata/proof-fixture.json`, and the Java and TypeScript tests both read it. All
three implementations have to agree on:

- 8 canonical texts byte for byte, and 24 texts that must be refused
- 15 signature cases
- 300 requests, and which leash rules fire for each
- 4 valid histories, 27 attacks with the exact problems each must raise, and the 2 undetectable ones

Beyond the fixture, a Java test makes 4,000 random one-character edits and 4,000 random reorderings, and the verifier must
object to each. Others run the whole flow through the API, and run axe on every new panel.

To rebuild the fixture (the output is the same every time):

```bash
pip install cryptography
python3 tools/proof/make_fixture.py
```
