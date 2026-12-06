package com.walpro.autobuilder.persistence;

import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.content.ContentId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T4-MB: project journals written by the 2026-12-04 builds still read and replay through the kernel contracts alone
 * (file journal, reducer, replaying repository; no Spring, no legacy view), and an event schema this build does not
 * read is refused without touching the stored bytes.
 */
class ArchivedJournalReplayTest {

    private static final Path ARCHIVE = Path.of("docs/kernel-evidence/2026-12-04");

    record Archived(String name, long revision, int goals, Map<MutationStatus, Long> mutations,
                    Map<IntegrationStatus, Long> integrations) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Archived> archives() {
        return Stream.of(
                new Archived("fenced-publication", 24, 3, Map.of(MutationStatus.VERIFIED, 2L),
                        Map.of(IntegrationStatus.VERIFIED, 2L)),
                new Archived("journal-selected-merges", 12, 3, Map.of(MutationStatus.APPLIED, 2L), Map.of()),
                new Archived("test-gate-acceptance", 12, 3, Map.of(MutationStatus.APPLIED, 2L), Map.of()),
                new Archived("restart-carried-candidate", 9, 2,
                        Map.of(MutationStatus.APPLIED, 1L, MutationStatus.PROPOSED, 1L), Map.of()));
    }

    @ParameterizedTest
    @MethodSource("archives")
    void anArchivedJournalReplaysToItsCommittedState(Archived archived, @TempDir Path work) throws IOException {
        var journal = new FileEventJournal(copy(archived.name(), work));

        KernelSnapshot state = new ReplayingStateRepository(KernelSnapshot.empty(), journal, new KernelEventReducer()).load();

        assertThat(state.revision()).isEqualTo(archived.revision());
        assertThat(state.goals()).hasSize(archived.goals());
        assertThat(counts(state.mutations().values(), Mutation::status)).isEqualTo(archived.mutations());
        assertThat(counts(state.integrations().values(), Integration::status)).isEqualTo(archived.integrations());
    }

    @ParameterizedTest
    @MethodSource("archives")
    void anArchivedJournalSurvivesARewriteByThisBuildUnchangedInMeaning(Archived archived, @TempDir Path work)
            throws IOException {
        var journal = new FileEventJournal(copy(archived.name(), work));
        List<EventEnvelope> stored = journal.parse(journal.readBytes());

        var rewritten = KernelPersistenceJson.createMapper().writeValueAsBytes(stored);

        assertThat(journal.parse(rewritten)).isEqualTo(stored);
    }

    @ParameterizedTest
    @MethodSource("archives")
    void everyArchivedContentBlobMatchesItsDigestAndIsNamedByTheJournal(Archived archived)
            throws IOException, NoSuchAlgorithmException {
        var directory = ARCHIVE.resolve(archived.name());
        var events = Files.readString(directory.resolve("project-events.json"));
        List<Path> blobs;
        try (var files = Files.list(directory.resolve("content"))) {
            blobs = files.toList();
        }
        assertThat(blobs).isNotEmpty();
        var store = new FileContentStore(directory.resolve("content"));
        for (Path blob : blobs) {
            var name = blob.getFileName().toString();
            byte[] read;
            var reference = new ContentReference(new ContentId(new ContentDigest("sha256", name)),
                    "application/octet-stream", Files.size(blob));
            try (var content = store.retrieve(reference)) {
                read = content.readAllBytes();
            }
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(read));
            assertThat(digest).as("digest of %s read through the content store", blob).isEqualTo(name);
            assertThat(events).as("journal reference to %s", name).contains(name);
        }
    }

    @Test
    void aJournalWithAFutureEventSchemaIsRefusedOnReadAndAppendWithoutChangingIt(@TempDir Path work) throws IOException {
        var file = copy("fenced-publication", work);
        var original = new FileEventJournal(file).readAfter(0, Integer.MAX_VALUE);
        editNth(file, "\"sequence\"\\s*:\\s*5\\s*,\\s*\"schemaVersion\"\\s*:\\s*1\\b", 1,
                "\"sequence\":5,\"schemaVersion\":2");
        byte[] before = Files.readAllBytes(file);
        var journal = new FileEventJournal(file);

        assertThatThrownBy(() -> journal.readAfter(0, Integer.MAX_VALUE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported event schema version 2 for AuthorityGranted at sequence 5");
        var next = original.getLast();
        assertThatThrownBy(() -> journal.appendAtomically(next.commandId(), next.sequence(), List.of(next)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported event schema version 2");
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
    }

    @Test
    void anEnvelopeWithAFutureSchemaIsRefusedBeforeItReachesASupportedJournal(@TempDir Path work) throws IOException {
        var file = copy("fenced-publication", work);
        var journal = new FileEventJournal(file);
        var last = journal.readAfter(0, Integer.MAX_VALUE).getLast();
        byte[] before = Files.readAllBytes(file);
        var future = withSchema(last, last.sequence() + 1, 2);
        var replayedCommandInFuture = withSchema(last, last.sequence(), 2);

        assertThatThrownBy(() -> journal.appendAtomically(future.commandId(), last.sequence(), List.of(future)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported event schema version 2");
        assertThatThrownBy(() -> journal.appendAtomically(last.commandId(), last.sequence() - 1,
                List.of(replayedCommandInFuture)))
                .as("a duplicate of a committed command is still refused when its schema is unsupported")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported event schema version 2");
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
    }

    @Test
    void anEventTypeThisBuildDoesNotKnowIsRefusedByName(@TempDir Path work) throws IOException {
        var file = copy("fenced-publication", work);
        editNth(file, "\"payloadType\"\\s*:\\s*\"AuthorityGranted\"", 1, "\"payloadType\" : \"FutureEvent\"");

        assertThatThrownBy(() -> new FileEventJournal(file).readAfter(0, Integer.MAX_VALUE))
                .hasStackTraceContaining("FutureEvent");
    }

    @Test
    void replayRefusesAFutureEventSchemaHandedToItDirectly(@TempDir Path work) throws IOException {
        var first = new FileEventJournal(copy("fenced-publication", work)).readAfter(0, 1).getFirst();
        var future = withSchema(first, first.sequence(), 2);

        assertThatThrownBy(() -> new KernelEventReducer().apply(KernelSnapshot.empty(), future))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported event schema version 2 for ProjectBootstrapped at sequence 1");
    }

    private static EventEnvelope withSchema(EventEnvelope event, long sequence, int schemaVersion) {
        return new EventEnvelope(event.eventId(), event.commandId(), event.correlationId(), event.causationId(), sequence,
                schemaVersion, event.eventType(), event.actor(), event.occurredAt(), event.payload());
    }

    /**
     * Rewrites the {@code n}th match in the stored text. A text edit leaves every other byte as the archive wrote it;
     * a JSON tree round trip would turn high-precision instants (Instant.MAX expiries) into doubles.
     */
    private static void editNth(Path file, String regex, int n, String replacement) throws IOException {
        var text = Files.readString(file);
        var matcher = Pattern.compile(regex).matcher(text);
        for (int i = 0; i < n; i++) {
            assertThat(matcher.find()).as("match %d of %s", i + 1, regex).isTrue();
        }
        Files.writeString(file, text.substring(0, matcher.start()) + replacement + text.substring(matcher.end()));
    }

    private static Path copy(String archive, Path work) throws IOException {
        var target = work.resolve("project-events.json");
        Files.copy(ARCHIVE.resolve(archive).resolve("project-events.json"), target);
        return target;
    }

    private static <T, K> Map<K, Long> counts(java.util.Collection<T> values, Function<T, K> key) {
        return values.stream().collect(Collectors.groupingBy(key, Collectors.counting()));
    }
}
