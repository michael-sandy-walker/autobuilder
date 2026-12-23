package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.checkpoint.RestorePoints;
import com.walpro.autobuilder.core.coldread.UnderstandingService;
import com.walpro.autobuilder.core.merge.CapabilityImportService;
import com.walpro.autobuilder.core.merge.ProjectMatchService;
import com.walpro.autobuilder.core.merge.session.MergeSessionService;
import com.walpro.autobuilder.core.propose.ProposeStep;
import com.walpro.autobuilder.core.service.InputService;
import com.walpro.autobuilder.core.service.RunCoordinator;
import com.walpro.autobuilder.core.service.RunReadout;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-ML: the run's REST surface, one controller per group of endpoints, each over the service that owns the group. */
class ControllerSurfaceTest {

    /** What each controller may hold: the services of its group and nothing else. */
    static final Map<Class<?>, List<Class<?>>> SERVICES = Map.of(
            RunController.class, List.of(RunCoordinator.class, RunReadout.class),
            StatusController.class, List.of(RunReadout.class),
            RecoveryController.class, List.of(RestorePoints.class, RunCoordinator.class),
            InputController.class, List.of(InputService.class),
            CapabilityImportController.class, List.of(CapabilityImportService.class, InputService.class),
            IntegrationController.class, List.of(MergeSessionService.class, ProjectMatchService.class),
            UnderstandingController.class, List.of(UnderstandingService.class),
            ServicesController.class, List.of(UnderstandingService.class),
            ProposalController.class, List.of(ProposeStep.class));

    /** The surface the web page, the home screen, the Observatory and the scripts call. */
    private static final String ENDPOINTS = """
            DELETE /signals/{name}
            GET /capability-imports
            GET /capability-imports/{id}
            GET /checkpoints
            GET /cold-read
            GET /inputs/conflicts
            GET /inputs/conflicts/{id}/options
            GET /inputs/imports
            GET /inputs/pending
            GET /inputs/progress
            GET /live
            GET /live/events
            GET /merge-sessions/{id}
            GET /reverse-engineering/job
            GET /services
            GET /start-state
            GET /status
            GET /targets
            GET /usage
            POST /bootstrap
            POST /capability-imports
            POST /capability-imports/{id}/cancel
            POST /capability-imports/{id}/choices
            POST /capability-imports/{id}/import
            POST /coverage-review
            POST /cycle
            POST /evolve
            POST /goal
            POST /inputs
            POST /inputs/conflicts/{id}
            POST /inputs/conflicts/{id}/reopen
            POST /inputs/words
            POST /inputs/{id}/cancel
            POST /inputs/{id}/contradictions
            POST /inputs/{id}/keep
            POST /match-projects
            POST /merge-sessions
            POST /merge-sessions/{id}/edits
            POST /merge-sessions/{id}/integrate
            POST /merge-sessions/{id}/refine
            POST /pause
            POST /propose
            POST /propose/reviews
            POST /reset
            POST /resume
            POST /reverse-engineering
            POST /reverse-engineering/confirm
            POST /reverse-engineering/job
            POST /rewind
            POST /services
            POST /start
            PUT /signals/{name}
            """;

    @Test
    void theEndpointsAreTheOnesTheCallersKnow() {
        var served = SERVICES.keySet().stream().flatMap(ControllerSurfaceTest::endpoints).sorted().toList();

        assertThat(served).containsExactlyElementsOf(ENDPOINTS.lines().toList());
    }

    @Test
    void aControllerHoldsOnlyItsGroupsServices() {
        SERVICES.forEach((controller, services) -> assertThat(Arrays.stream(controller.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers())).map(Field::getType))
                .as(controller.getSimpleName()).containsExactlyInAnyOrderElementsOf(services));
    }

    private static Stream<String> endpoints(Class<?> controller) {
        assertThat(AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class).path())
                .containsExactly("/autobuilder");
        return Arrays.stream(controller.getDeclaredMethods())
                .map(method -> AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class))
                .filter(java.util.Objects::nonNull)
                .map(mapping -> mapping.method()[0] + " " + mapping.path()[0]);
    }
}
