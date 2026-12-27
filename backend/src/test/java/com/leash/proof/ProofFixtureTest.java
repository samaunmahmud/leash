package com.leash.proof;

import com.leash.config.PolicyConfig;
import com.leash.policy.Mandate;
import com.leash.policy.PolicyEngine;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Leash's Java against the Python reference: same bytes, same hashes, same verdicts. */
class ProofFixtureTest {

    static final ProofVerifier VERIFIER = new ProofVerifier(new PolicyEngine(PolicyConfig.ZONE));

    @TestFactory
    Stream<DynamicTest> canonicalBytesMatch() {
        return Fixture.list("canon").stream().map(c -> DynamicTest.dynamicTest(c.get("name").asString(), () -> {
            String out = Canon.of(Fixture.JSON.treeToValue(c.get("value"), Object.class));
            assertThat(out).isEqualTo(c.get("canonical").asString());
            assertThat(HexFormat.of().formatHex(out.getBytes(StandardCharsets.UTF_8))).isEqualTo(c.get("utf8Hex").asString());
        }));
    }

    @TestFactory
    Stream<DynamicTest> refusesTextThatIsNotCanonical() {
        return Fixture.list("notCanonical").stream().map(JsonNode::asString).map(text -> DynamicTest.dynamicTest("[" + text + "]",
                () -> assertThatThrownBy(() -> ProofVerifier.parse("{\"x\":" + text + "}")).isInstanceOf(RuntimeException.class)));
    }

    @Test
    void mandatesHashTheSame() {
        for (JsonNode c : Fixture.list("mandates")) {
            String terms = Proofs.terms(Fixture.JSON.treeToValue(c.get("mandate"), Mandate.class));
            assertThat(terms).isEqualTo(c.get("canonical").asString());
            assertThat(Proofs.mandateHash(terms)).isEqualTo(c.get("hash").asString());
        }
    }

    @Test
    void signedStatementsAreTheSameBytes() {
        assertThat(Proofs.genesis("chain-1")).isEqualTo(Fixture.ROOT.get("genesis").get("hash").asString());
        JsonNode m = Fixture.ROOT.get("statements").get("mandate");
        assertThat(HexFormat.of().formatHex(Proofs.mandateStatement(m.get("chain").asString(), m.get("anchorSeq").asLong(),
                m.get("anchorHash").asString(), m.get("mandateHash").asString()))).isEqualTo(m.get("hex").asString());
        JsonNode t = Fixture.ROOT.get("statements").get("tug");
        assertThat(HexFormat.of().formatHex(Proofs.tugStatement(t.get("chain").asString(), t.get("entryId").asString(),
                t.get("decisionHash").asString(), t.get("answer").asString()))).isEqualTo(t.get("hex").asString());
    }

    @TestFactory
    Stream<DynamicTest> signatures() {
        return Fixture.list("signatures").stream().map(c -> DynamicTest.dynamicTest(c.get("name").asString(), () ->
                assertThat(Signatures.valid(c.get("publicKey").asString(), c.get("signature").asString(),
                        HexFormat.of().parseHex(c.get("messageHex").asString()))).isEqualTo(c.get("valid").asBoolean())));
    }

    /** 300 random requests on and around every limit: the engine and the reference's reading of the rules agree. */
    @Test
    void policyEngineAgreesWithTheReference() {
        for (JsonNode c : Fixture.list("policy")) {
            Mandate m = ProofVerifier.mandate(map(c.get("mandate")));
            var codes = VERIFIER.rules(m, c.get("agentId").asString(), map(c.get("request")), map(c.get("spend")));
            List<String> expected = new ArrayList<>();
            c.get("codes").forEach(x -> expected.add(x.asString()));
            assertThat(new TreeSet<>(codes)).as(c.toString()).containsExactlyElementsOf(expected);
        }
    }

    @TestFactory
    Stream<DynamicTest> bundlesGetTheSameVerdict() {
        var cases = new ArrayList<>(List.of(Fixture.ROOT.get("good")));
        cases.addAll(Fixture.list("attacks"));
        cases.addAll(Fixture.list("undetectable"));
        return cases.stream().map(c -> DynamicTest.dynamicTest(c.get("name").asString(), () -> {
            var report = VERIFIER.verify(Fixture.bundle(c));
            List<String> expected = new ArrayList<>();
            c.get("problems").forEach(x -> expected.add(x.asString()));
            assertThat(report.problems().stream().map(p -> p.seq() + ":" + p.code()).toList()).isEqualTo(expected);
            assertThat(Fixture.JSON.valueToTree(report.summary()).toString())
                    .isEqualTo(Fixture.JSON.valueToTree(Fixture.JSON.treeToValue(c.get("summary"), ProofVerifier.Summary.class)).toString());
        }));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(JsonNode n) {
        return Fixture.JSON.treeToValue(n, Map.class);
    }
}
