package com.walpro.autobuilder.protocol.merge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MergeProtocolContractTest {

    @Test
    void isValidResponse_false_whenNull() {
        assertThat(MergeProtocolContract.isValidResponse(null)).isFalse();
    }

    @Test
    void isValidResponse_false_whenMissingOpening() {
        assertThat(MergeProtocolContract.isValidResponse("nope")).isFalse();
    }

    @Test
    void isValidResponse_false_whenMissingClosingBracket() {
        assertThat(MergeProtocolContract.isValidResponse("""
                ```java [src/main/java/A.java
                class A {}
                ```
                """)).isFalse();
    }

    @Test
    void isValidResponse_false_whenMissingClosingFence() {
        assertThat(MergeProtocolContract.isValidResponse("""
                ```java [src/main/java/A.java]
                class A {}
                """)).isFalse();
    }

    @Test
    void isValidResponse_false_whenEmptyMergedContent() {
        assertThat(MergeProtocolContract.isValidResponse("""
                ```java [src/main/java/A.java]
                   
                   
                ```
                """)).isFalse();
    }

    @Test
    void isValidResponse_true_whenWellFormedAndNonBlank() {
        assertThat(MergeProtocolContract.isValidResponse("""
                ```java [src/main/java/A.java]
                class A {}
                ```
                """)).isTrue();
    }

    @Test
    void userPrompt_namesSubgoalsByDescriptionWithoutTheirIds() {
        var variant = new com.walpro.autobuilder.agent.merge.model.FileVariant("class Entry {}",
                java.util.Set.of(com.walpro.autobuilder.model.SubgoalMetadata.of(
                        "5f0c6f34-2b7a-3d7e-9a51-0c3f3b0e8a11", "Record ledger entries")), "cycle-7", null);
        var context = com.walpro.autobuilder.core.lifecycle.CycleContextData.builder().build();

        String prompt = MergeProtocolContract.getUserPrompt("Entry.java", "", java.util.List.of(variant), context);

        org.assertj.core.api.Assertions.assertThat(prompt).contains("Subgoals: [Record ledger entries]")
                .doesNotContain("5f0c6f34");
    }
}