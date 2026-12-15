package com.walpro.autobuilder.run.build;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestRequirementTest {

    @Test
    void readsGenericTestWording_notFrameworkNames() {
        assertThat(TestRequirement.statedIn("provide JUnit 5 tests for every endpoint")).isTrue();
        assertThat(TestRequirement.statedIn("write a unit test for the service logic")).isTrue();
        assertThat(TestRequirement.statedIn("Expose a REST API with three resources")).isFalse();
        assertThat(TestRequirement.statedIn(null)).isFalse();
    }
}
