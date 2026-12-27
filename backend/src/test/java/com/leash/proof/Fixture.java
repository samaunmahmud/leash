package com.leash.proof;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;

/** The worked examples tools/proof/make_fixture.py wrote. The frontend's tests read the same file. */
final class Fixture {
    private Fixture() {}

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final JsonNode ROOT = JSON.readTree(Path.of("..", "testdata", "proof-fixture.json").toFile());

    static List<JsonNode> list(String name) {
        return StreamSupport.stream(ROOT.get(name).spliterator(), false).toList();
    }

    static Bundle bundle(JsonNode n) {
        return JSON.treeToValue(n.get("bundle"), Bundle.class);
    }
}
