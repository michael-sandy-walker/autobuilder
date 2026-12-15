package com.walpro.autobuilder.core.service.merge;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.model.MergeTrace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.merge.MergeResult;
@ExtendWith(MockitoExtension.class)
class CycleMergeTrackerTest {

    @Mock
    FileService fileService;

    @Mock
    MutationSnapshotService mutationSnapshotService;

    CycleMergeTracker tracker;

    @BeforeEach
    void setUp() {
        tracker = new CycleMergeTracker();
    }

    // -----------------------------
    // track
    // -----------------------------

    @Test
    void track_noops_whenResultNotSuccessful() {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()));

        MergeResult failed = MergeResult.asFailed("merge conflict");

        CycleContextData result = tracker.track(context, "pom.xml", failed);

        assertThat(result).isSameAs(context);
        assertThat(context.mergeTrace().mergedCycles()).isEmpty();
        assertThat(context.mergeTrace().postMergeContent()).isEmpty();
    }

    @Test
    void track_noops_whenNoMergeTrace() {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build(); // no mergeTrace

        MergeResult ok = MergeResult.asAdopted("prev", "curr", Set.of("c1"));

        CycleContextData result = tracker.track(context, "pom.xml", ok);

        assertThat(result).isSameAs(context);
        // nothing to assert on trace because it's null; just ensure no crash
    }

    @Test
    void track_appendsContributors_andWritesPreAndPostContent_onAdopted() {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(List.of("old")), new HashMap<>(), new HashMap<>()));

        MergeResult adopted = MergeResult.asAdopted("base", "merged", Set.of("c-new"));

        CycleContextData result = tracker.track(context, "pom.xml", adopted);

        assertThat(result).isSameAs(context);
        assertThat(context.mergeTrace().mergedCycles()).contains("old", "c-new");
        assertThat(context.mergeTrace().preMergeContent()).containsEntry("pom.xml", "base");
        assertThat(context.mergeTrace().postMergeContent()).containsEntry("pom.xml", "merged");
    }

    @Test
    void track_writesPreMergeContentOnlyOnce_perPath() {
        CycleMergeTracker tracker = new CycleMergeTracker();

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(List.of()), new HashMap<>(), new HashMap<>()));

        tracker.track(context, "pom.xml", MergeResult.asAdopted("base-1", "curr-1", Set.of("c1")));
        tracker.track(context, "pom.xml", MergeResult.asAdopted("base-2", "curr-2", Set.of("c2")));

        assertThat(context.mergeTrace().preMergeContent()).containsEntry("pom.xml", "base-1");
        assertThat(context.mergeTrace().postMergeContent()).containsEntry("pom.xml", "curr-2");
        assertThat(context.mergeTrace().mergedCycles()).contains("c1", "c2");
    }

    @Test
    void track_appendsContributors_andWritesPreAndPostContent_onMerged() {
        CycleMergeTracker tracker = new CycleMergeTracker();

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(List.of("old")), new HashMap<>(), new HashMap<>()));

        MergeResult merged = MergeResult.asMerged("base", "merged", Set.of("c-new"));

        CycleContextData result = tracker.track(context, "pom.xml", merged);

        assertThat(result).isSameAs(context);
        assertThat(context.mergeTrace().mergedCycles()).contains("old", "c-new");
        assertThat(context.mergeTrace().preMergeContent()).containsEntry("pom.xml", "base");
        assertThat(context.mergeTrace().postMergeContent()).containsEntry("pom.xml", "merged");
    }

    @Test
    void getMergedCycles_returnsEmptyList_whenMergeTraceNull() {
        CycleMergeTracker tracker = new CycleMergeTracker();

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build(); // mergeTrace null

        assertThat(tracker.getMergedCycles(context)).isEmpty();
    }

    @Test
    void getMergedCycles_returnsMergedCycles_whenMergeTracePresent() {
        CycleMergeTracker tracker = new CycleMergeTracker();

        List<String> mergedCycles = new ArrayList<>(List.of("c1", "c2"));

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .outputPath("output")
                .build()
                .withMergeTrace(new MergeTrace(mergedCycles, new HashMap<>(), new HashMap<>()));

        assertThat(tracker.getMergedCycles(context)).containsExactly("c1", "c2");
    }
}