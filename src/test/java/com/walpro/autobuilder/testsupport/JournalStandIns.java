package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.adapter.LegacyEvaluationObserver;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * T4-MN: stand-ins for the project journal where a role's own judgement is under test.
 *
 * <p>The evaluation always records its decision with the project journal, whose answer is the verdict (T4-MG). A
 * test of the evaluation's own judgement gets a journal that captures no candidate and accepts exactly what the
 * evaluation proposes; the verdict then follows the app's rule for the rest (an unaccepted proposal on a built
 * candidate is REJECTED, on an unbuilt one NOT_EVALUATED). Tests of the journal's own decision use the real observer.
 */
public final class JournalStandIns {
    private JournalStandIns() {}

    public static LegacyEvaluationObserver followsTheProposal() {
        var observer = mock(LegacyEvaluationObserver.class, withSettings().strictness(Strictness.LENIENT));
        when(observer.beforeProbe(any())).thenReturn(Optional.empty());
        when(observer.afterReprobe(any(), any(), any())).thenReturn(Optional.empty());
        when(observer.recordDecision(any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            MutationAcceptanceState proposed = call.getArgument(5);
            return new LegacyEvaluationObserver.JournalVerdict(proposed == MutationAcceptanceState.ACCEPTED,
                    List.of("the evaluation proposed " + proposed));
        });
        return observer;
    }

    /** The evolution's provider path, answering nothing: the built-in model is asked, and no journal proposal made. */
    public static com.walpro.autobuilder.adapter.JournalCandidateCapabilities noProviderPath() {
        var capabilities = mock(com.walpro.autobuilder.adapter.JournalCandidateCapabilities.class,
                withSettings().strictness(Strictness.LENIENT));
        try {
            when(capabilities.propose(any(), any())).thenReturn(Optional.empty());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return capabilities;
    }
}
