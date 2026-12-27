package com.leash.api;

import com.leash.MutableClock;
import com.leash.ledger.LedgerRepository;
import com.leash.mandate.DemoLeashes;
import com.leash.mandate.MandateService;
import com.leash.paypal.FakePayPalServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** Signed mandates end to end over HTTP: sign, spend, answer, pay, then try to change history. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProofFlowTest {

    static final FakePayPalServer fake = new FakePayPalServer();
    static final String LARDER = "/api/leashes/agent-larder";

    @DynamicPropertySource
    static void paypal(DynamicPropertyRegistry r) {
        r.add("leash.paypal.base-url", fake::baseUrl);
        r.add("leash.paypal.client-id", () -> "id");
        r.add("leash.paypal.client-secret", () -> "secret");
    }

    @AfterAll
    static void stop() {
        fake.close();
    }

    @Value("${local.server.port}")
    int port;

    @Autowired LedgerRepository repo;
    @Autowired MandateService leashes;
    @Autowired MutableClock clock;
    @Autowired JdbcClient jdbc;

    Http http;
    final OwnerKey owner = new OwnerKey();

    @BeforeEach
    void reset() {
        repo.deleteAll();
        DemoLeashes.all().forEach(leashes::seed);
        fake.reset();
        clock.reset();
        http = new Http(port);
    }

    JsonNode sign(OwnerKey key) {
        var res = http.post(LARDER + "/signature", Http.json(key.signCard(http.get(LARDER).json())));
        assertThat(res.status()).as(res.body()).isEqualTo(200);
        return res.json();
    }

    JsonNode buy(long amount, String description) {
        var body = PurchaseFlowTest.grocery(amount);
        body.put("description", description);
        var res = http.post("/api/purchases", Http.json(body));
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        return res.json();
    }

    JsonNode decisionReceipt(JsonNode purchase) {
        return http.get("/api/ledger/" + purchase.get("requestId").asString() + "/receipts").json().get(0);
    }

    String state() {
        return http.get(LARDER).json().get("proof").get("state").asString();
    }

    List<String> problems() {
        return StreamSupport.stream(http.get(LARDER + "/proof/verify").json().get("problems").spliterator(), false)
                .map(p -> p.get("seq").asInt() + ":" + p.get("code").asString()).toList();
    }

    List<String> types() {
        return StreamSupport.stream(http.get(LARDER + "/proof").json().get("entries").spliterator(), false)
                .map(e -> Http.JSON.readTree(e.get("body").asString()).get("type").asString()).toList();
    }

    @Test
    void aWholeStoryLeavesACompleteProof() {
        assertThat(state()).isEqualTo("UNSIGNED");
        assertThat(sign(owner).get("state").asString()).isEqualTo("SIGNED");

        buy(1_840, "Staples");
        var tug = buy(3_200, "Big shop");
        var answered = http.post("/api/tugs/" + tug.get("tugId").asString() + "/approve",
                Http.json(owner.signAnswer(decisionReceipt(tug), "APPROVED")));
        assertThat(answered.status()).as(answered.body()).isEqualTo(200);
        http.get("/api/ledger/" + tug.get("requestId").asString());

        assertThat(types()).containsExactly("MANDATE_SIGNED", "DECISION", "SETTLEMENT", "DECISION", "TUG_ANSWERED", "SETTLEMENT");
        assertThat(problems()).isEmpty();
        var summary = http.get(LARDER + "/proof/verify").json().get("summary");
        assertThat(summary.get("signedDecisions").asInt()).isEqualTo(2);
        assertThat(summary.get("signedAnswers").asInt()).isEqualTo(1);
        assertThat(summary.get("payments").asInt()).isEqualTo(2);
        assertThat(summary.get("keys").get(0).asString()).isEqualTo(owner.keyId);
        // The receipt carries PayPal's own order ID, so it can be matched against PayPal's records.
        var last = http.get("/api/ledger/" + tug.get("requestId").asString() + "/receipts").json().get(2);
        assertThat(last.get("body").asString()).contains(http.get("/api/ledger/" + tug.get("requestId").asString()).json().get("paypalOrderId").asString());
    }

    @Test
    void unsignedLeashesWorkExactlyAsBefore() {
        assertThat(buy(1_840, "Staples").get("outcome").asString()).isEqualTo("APPROVE");
        var tug = buy(3_200, "Big shop");
        assertThat(http.post("/api/tugs/" + tug.get("tugId").asString() + "/deny", "").status()).isEqualTo(200);
        assertThat(problems()).isEmpty();
        assertThat(http.get(LARDER + "/proof/verify").json().get("summary").get("signedDecisions").asInt()).isZero();
    }

    @Test
    void refusesSignaturesThatDoNotMatch() {
        var card = http.get(LARDER).json();
        Map<String, Object> good = owner.signCard(card);

        var otherRules = new HashMap<>(good);
        otherRules.put("mandateHash", "ab".repeat(32));
        assertThat(http.post(LARDER + "/signature", Http.json(otherRules)).status()).isEqualTo(409);

        var otherKey = new HashMap<>(good);
        otherKey.put("publicKey", new OwnerKey().publicKey);
        assertThat(http.post(LARDER + "/signature", Http.json(otherKey)).status()).isEqualTo(400);

        var noSuchReceipt = new HashMap<>(good);
        noSuchReceipt.put("anchorSeq", 99);
        assertThat(http.post(LARDER + "/signature", Http.json(noSuchReceipt)).status()).isEqualTo(400);

        assertThat(http.post("/api/leashes/agent-office/signature", Http.json(good)).status()).isIn(400, 409);
        assertThat(http.post(LARDER + "/signature", "{}").status()).isEqualTo(400);
        assertThat(state()).isEqualTo("UNSIGNED");
        assertThat(types()).isEmpty();
    }

    @Test
    void anOldSignatureCannotBeSentAgain() {
        var first = owner.signCard(http.get(LARDER).json());
        assertThat(http.post(LARDER + "/signature", Http.json(first)).status()).isEqualTo(200);
        assertThat(http.post(LARDER + "/signature", Http.json(first)).status()).isEqualTo(409);
        assertThat(types()).hasSize(1);
    }

    /** The point of signing: someone who can edit the database still can't loosen the leash. */
    @Test
    void aLeashLoosenedInTheDatabaseStopsPayingOnItsOwn() {
        sign(owner);
        jdbc.sql("UPDATE mandates SET auto_approve_up_to_minor = 6000 WHERE id = 'm-grocery'").update();
        assertThat(state()).isEqualTo("CHANGED");

        var res = buy(3_200, "Big shop");
        assertThat(res.get("outcome").asString()).isEqualTo("TUG");
        assertThat(res.get("reasons").toString()).contains("MANDATE_CHANGED");
        assertThat(fake.count("POST", "/v2/checkout/orders")).isZero();
        assertThat(problems()).isEmpty();

        sign(owner);
        assertThat(state()).isEqualTo("SIGNED");
        jdbc.sql("DELETE FROM tugs").update();
        jdbc.sql("DELETE FROM ledger_entries").update();
        assertThat(buy(3_100, "Another shop").get("outcome").asString()).isEqualTo("APPROVE");
    }

    @Test
    void aForgedSignatureRowDoesNotCount() {
        sign(owner);
        jdbc.sql("UPDATE proof_entries SET body = REPLACE(body, '\"signature\":\"', '\"signature\":\"A') WHERE type = 'MANDATE_SIGNED'").update();
        assertThat(state()).isEqualTo("CHANGED");
        assertThat(buy(1_000, "Milk").get("outcome").asString()).isEqualTo("TUG");
        assertThat(problems()).contains("1:ALTERED", "1:BAD_SIGNATURE");
    }

    @Test
    void editingAReceiptInTheDatabaseShows() {
        sign(owner);
        buy(1_840, "Staples");
        jdbc.sql("UPDATE proof_entries SET body = REPLACE(body, '\"amountMinor\":1840', '\"amountMinor\":840') WHERE seq = 2").update();
        assertThat(problems()).containsExactly("2:ALTERED");
    }

    @Test
    void aTugAnswerSignedByAnotherKeyOrForAnotherAnswerIsRefusedAndStaysPending() {
        sign(owner);
        var tug = buy(3_200, "Big shop");
        String approve = "/api/tugs/" + tug.get("tugId").asString() + "/approve";
        var receipt = decisionReceipt(tug);

        assertThat(http.post(approve, Http.json(new OwnerKey().signAnswer(receipt, "APPROVED"))).status()).isEqualTo(409);
        assertThat(http.post(approve, Http.json(owner.signAnswer(receipt, "DENIED"))).status()).isEqualTo(400);
        assertThat(http.post(approve, Http.json(Map.of("keyId", owner.keyId))).status()).isEqualTo(400);
        assertThat(http.get("/api/tugs").json().size()).isEqualTo(1);
        assertThat(fake.count("POST", "/v2/checkout/orders")).isZero();

        assertThat(http.post(approve, Http.json(owner.signAnswer(receipt, "APPROVED"))).status()).isEqualTo(200);
        assertThat(problems()).isEmpty();
    }

    /** Text from agents and pages reaches the receipts. None of it may stop a decision, or break the chain. */
    @Test
    void awkwardTextFromAnAgentIsRecordedSafely() {
        for (String s : List.of("Half an emoji \\ud83d here", "Quotes \\\" and \\\\ and \\u2028", "Caf\\u00e9 \\ud83e\\udd5a")) {
            String json = Http.json(PurchaseFlowTest.grocery(500)).replace("\"task\":\"", "\"task\":\"" + s + " ");
            assertThat(json).contains(s);
            assertThat(http.post("/api/purchases", json).status()).isEqualTo(201);
        }
        assertThat(problems()).isEmpty();
    }

    @Test
    void amountsABrowserCannotHoldAreRefused() {
        assertThat(http.post("/api/purchases", Http.json(PurchaseFlowTest.grocery(9_007_199_254_740_992L))).status()).isEqualTo(400);
        assertThat(http.post("/api/purchases", Http.json(PurchaseFlowTest.grocery(9_007_199_254_740_991L))).json()
                .get("outcome").asString()).isEqualTo("BLOCK");
        assertThat(problems()).isEmpty();
    }

    @Test
    void receiptsWrittenAtTheSameTimeDoNotCollide() throws Exception {
        sign(owner);
        var tugs = new ArrayList<JsonNode>();
        for (int i = 0; i < 2; i++) tugs.add(buy(2_600 + i, "Shop " + i));
        var calls = new ArrayList<Callable<Integer>>();
        for (var t : tugs) calls.add(() -> http.post("/api/tugs/" + t.get("tugId").asString() + "/approve", "").status());
        for (int i = 0; i < 6; i++) {
            int n = i;
            calls.add(() -> http.post("/api/purchases", Http.json(PurchaseFlowTest.grocery(100 + n))).status());
        }
        var pool = Executors.newFixedThreadPool(8);
        for (var f : pool.invokeAll(calls)) assertThat(f.get()).isIn(200, 201);
        pool.shutdown();
        assertThat(problems()).isEmpty();
        // 1 signature, 8 decisions, 2 answers, and at least the two answered tugs settled.
        assertThat(types()).hasSizeGreaterThanOrEqualTo(13);
    }

    @Test
    void aResetStartsANewChainWithANewId() {
        sign(owner);
        String before = http.get(LARDER).json().get("proof").get("chainId").asString();
        http.post("/api/demo/reset", "");
        var after = http.get(LARDER).json().get("proof");
        assertThat(after.get("chainId").asString()).isNotEqualTo(before);
        assertThat(after.get("state").asString()).isEqualTo("UNSIGNED");
        assertThat(after.get("headSeq").asLong()).isZero();
    }

    /** Rows from before this feature have no decision receipt, so nothing about them is claimed. */
    @Test
    void purchasesFromBeforeReceiptsStayOutOfTheChain() {
        var tug = buy(3_200, "Big shop");
        jdbc.sql("DELETE FROM proof_entries").update();
        jdbc.sql("DELETE FROM proof_chains").update();
        assertThat(http.post("/api/tugs/" + tug.get("tugId").asString() + "/approve", "").status()).isEqualTo(200);
        assertThat(http.get("/api/ledger/" + tug.get("requestId").asString() + "/receipts").json().size()).isZero();
    }
}
