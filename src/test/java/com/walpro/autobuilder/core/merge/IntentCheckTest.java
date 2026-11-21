package com.walpro.autobuilder.core.merge;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** T1-GV: structure first; a removed type's behaviour asked of a model, counted only when the named file exists. */
class IntentCheckTest {

    private static final String FRAME = "app/src/main/java/com/example/RainbowFrame.java";
    private static final String CANVAS = "app/src/main/java/com/example/screensaver/FlowerFieldCanvas.java";
    private static final String CANVAS_TEXT = "package com.example.screensaver;\nclass FlowerFieldCanvas { void paint() { } }\n";
    private static final String FRAME_TEXT = "package com.example;\npublic class RainbowFrame { public static void main(String[] a) { } }\n";

    private static IntentCheck.Asker answering(InputComparison.StillDone verdict, String where, AtomicInteger asked) {
        return (type, intent, original, code) -> {
            asked.incrementAndGet();
            return new InputComparison.StillDoneVerdict(verdict, where, "reason");
        };
    }

    private static List<IntentCheck.Missing> check(Map<String, String> tree, Set<String> starts, String original,
                                                   IntentCheck.Asker asker, List<String> notes) {
        return IntentCheck.missing("Use gradient as it is", List.of(FRAME), Set.of(FRAME, CANVAS), tree, starts, p -> original, asker, notes::add);
    }

    @Test
    void aPresentTypeNobodyUses_isMissing_andTheLinesSayWhatIsMissingAndWhatWouldAnswerIt() {
        AtomicInteger asked = new AtomicInteger();
        var missing = check(Map.of(FRAME, FRAME_TEXT, CANVAS, CANVAS_TEXT), Set.of(), FRAME_TEXT,
                answering(InputComparison.StillDone.DONE, CANVAS, asked), new ArrayList<>());
        assertThat(missing).hasSize(1);
        assertThat(missing.get(0).missing()).isEqualTo("RainbowFrame (" + FRAME + ") is not used by the project's own code");
        assertThat(missing.get(0).criterion()).isEqualTo("The project's own code calls RainbowFrame (" + FRAME + ")");
        assertThat(asked).hasValue(0); // a type that is still there is structure's to answer
    }

    @Test
    void aPresentTypeTheBuildStarts_isUsed() {
        assertThat(check(Map.of(FRAME, FRAME_TEXT, CANVAS, CANVAS_TEXT), Set.of("com.example.RainbowFrame"), FRAME_TEXT,
                null, new ArrayList<>())).isEmpty();
    }

    @Test
    void aRemovedType_whoseBehaviourIsDoneInAnExistingSource_isUsed() {
        AtomicInteger asked = new AtomicInteger();
        List<String> notes = new ArrayList<>();
        assertThat(check(Map.of(CANVAS, CANVAS_TEXT), Set.of(), FRAME_TEXT,
                answering(InputComparison.StillDone.DONE, "`" + CANVAS + "`", asked), notes)).isEmpty();
        assertThat(asked).hasValue(1);
        assertThat(notes).singleElement().asString().contains("counted as used");
    }

    @Test
    void aRemovedType_isMissing_whenGone_unknown_orDoneInAFileThatIsNotThere() {
        Map<String, String> tree = Map.of(CANVAS, CANVAS_TEXT);
        for (var asker : List.of(
                answering(InputComparison.StillDone.GONE, null, new AtomicInteger()),
                answering(InputComparison.StillDone.UNKNOWN, null, new AtomicInteger()),
                answering(InputComparison.StillDone.DONE, "app/src/main/java/com/example/Invented.java", new AtomicInteger()),
                answering(InputComparison.StillDone.DONE, null, new AtomicInteger()))) {
            var missing = check(tree, Set.of(), FRAME_TEXT, asker, new ArrayList<>());
            assertThat(missing).singleElement().satisfies(m -> {
                assertThat(m.missing()).isEqualTo("RainbowFrame (" + FRAME + ") is no longer in the project, and what it"
                        + " did was not found in the project's code");
                assertThat(m.criterion()).isEqualTo("The project's code still does what RainbowFrame (" + FRAME + ") did");
            });
        }
    }

    @Test
    void aRemovedType_withoutItsTextOrAModel_isMissing_andNothingIsAsked() {
        AtomicInteger asked = new AtomicInteger();
        List<String> notes = new ArrayList<>();
        assertThat(check(Map.of(CANVAS, CANVAS_TEXT), Set.of(), null,
                answering(InputComparison.StillDone.DONE, CANVAS, asked), notes)).hasSize(1);
        assertThat(asked).hasValue(0);
        assertThat(notes).singleElement().asString().contains("not known");
        assertThat(check(new HashMap<>(Map.of(CANVAS, CANVAS_TEXT)), Set.of(), FRAME_TEXT, null, new ArrayList<>())).hasSize(1);
    }
}
