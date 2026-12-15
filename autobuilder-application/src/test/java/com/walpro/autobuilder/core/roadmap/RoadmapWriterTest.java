package com.walpro.autobuilder.core.roadmap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-EZ: Autobuilder writes its roadmap as the sessions do -- new tickets in their tier, notes appended, markers set. */
public class RoadmapWriterTest {

    public static Path roadmap(Path dir) throws Exception {
        Files.writeString(dir.resolve("roadmap-overview.md"), """
                # Index

                ## Tier 1 — Correctness (2)

                - [x] `T1-AZ` -- old
                - [ ] `T1-B` -- open one

                ## Tier 2 — Steering quality (0)

                ## Tier 4 — New systems (1)

                - [ ] `T4-EZ` -- umbrella
                """);
        return Files.writeString(dir.resolve("roadmap.md"), """
                # Roadmap

                ## Tier 1 — Correctness

                - [x] **T1-AZ: old** -- **filed**
                  - body
                    - nested
                - [ ] **T1-B: open one**
                  - why

                ## Tier 2 — Steering quality

                ## Tier 4 — New systems

                - [ ] **T4-EZ: umbrella**
                  - note

                ## Proposed chains
                """);
    }

    @Test
    void theNextIdIsOnePastTheHighestOfItsTier() throws Exception {
        Path r = roadmap(Files.createTempDirectory("rw"));
        assertThat(new RoadmapWriter(r).nextId(1)).isEqualTo("T1-BA");
        assertThat(new RoadmapWriter(r).nextId(4)).isEqualTo("T4-FA");
        assertThat(new RoadmapWriter(r).nextId(6)).isEqualTo("T6-A");
        assertThat(RoadmapWriter.increment("ZZ")).isEqualTo("AAA");
        assertThat(RoadmapWriter.increment("GX")).isEqualTo("GY");
    }

    @Test
    void aCreatedTicketEndsItsTierSection_andHeadsItsTierInTheIndex(@TempDir Path dir) throws Exception {
        Path r = roadmap(dir);
        String id = new RoadmapWriter(r).create(1, "a check judged wrongly — twice", "", "filed by Autobuilder",
                List.of("**Observed:** x\ny", "**DoD:** z"), "a check judged wrongly");

        assertThat(id).isEqualTo("T1-BA");
        String text = Files.readString(r);
        assertThat(text).contains("""
                - [ ] **T1-B: open one**
                  - why

                - [ ] **T1-BA: a check judged wrongly -- twice** -- **filed by Autobuilder**
                  - **Observed:** x y
                  - **DoD:** z

                ## Tier 2""");
        String index = Files.readString(dir.resolve("roadmap-overview.md"));
        assertThat(index).contains("## Tier 1 — Correctness (3)\n\n- [ ] `T1-BA` -- a check judged wrongly\n- [x] `T1-AZ`");
        assertThat(new RoadmapWriter(r).find("T1-BA")).get().satisfies(t -> assertThat(t.live()).isTrue());
    }

    @Test
    void aNoteIsAppendedAtTheEndOfTheTicket_andAMarkChangesOnlyTheMarker(@TempDir Path dir) throws Exception {
        Path r = roadmap(dir);
        RoadmapWriter w = new RoadmapWriter(r);
        assertThat(w.append("T1-AZ", "**later:** seen again")).isTrue();
        assertThat(Files.readString(r)).contains("  - body\n    - nested\n  - **later:** seen again\n- [ ] **T1-B");
        assertThat(w.mark("T1-B", 'r', "**retracted:** the review disagreed")).isTrue();
        assertThat(Files.readString(r)).contains("- [r] **T1-B: open one**\n  - why\n  - **retracted:** the review disagreed");
        assertThat(Files.readString(dir.resolve("roadmap-overview.md"))).contains("- [r] `T1-B` -- open one");
        assertThat(w.append("T9-NONE", "x")).isFalse();
        assertThat(w.find("T1-B")).get().satisfies(t -> assertThat(t.live()).isFalse());
    }

    @Test
    void aNoteGoesAfterABodyWithBlankLinesInside_notIntoTheMiddleOfIt(@TempDir Path dir) throws Exception {
        Path r = Files.writeString(dir.resolve("roadmap.md"), """
                ## Tier 2 — Steering

                - [>] **T2-FF: a deferred one**
                  - **The diagnostic, verbatim:**

                    ```
                    incompatible types

                    ```
                  - **Field:** none
                - [x] **T2-FD: next**
                """);
        new RoadmapWriter(r).append("T2-FF", "**later:** seen again");
        assertThat(Files.readString(r)).contains("  - **Field:** none\n  - **later:** seen again\n- [x] **T2-FD: next**");
    }

    @Test
    void modelTextIsWrittenInAscii() {
        assertThat(RoadmapWriter.oneLine("“quoted” → café ✓ 中"))
                .isEqualTo("\"quoted\" -> cafe ok");
    }
}
