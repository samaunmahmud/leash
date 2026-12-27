package com.leash.proof;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CanonTest {

    @Test
    void refusesWhatTheBrowserCannotRepresent() {
        for (Object v : List.of(1.5, 1.0f, Canon.MAX_INT + 1, -Canon.MAX_INT - 1, "\ud800", "a\udc00", new java.math.BigDecimal("1"), 'c')) {
            assertThatThrownBy(() -> Canon.of(v)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void repairsHalfCharactersAndLeavesTheRestAlone() {
        assertThat(Canon.repair("ok \ud83d\ude00")).isEqualTo("ok \ud83d\ude00");
        assertThat(Canon.repair("cut \ud83d")).isEqualTo("cut \ufffd");
        assertThat(Canon.repair("\ude00\ud83d")).isEqualTo("\ufffd\ufffd");
        assertThat(Canon.repair(null)).isNull();
    }
}
