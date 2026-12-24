package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.agent.evolution.BuiltInEvolution;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.CoverageReviewCapability;
import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability;
import com.walpro.autobuilder.capability.api.CriteriaJudgementCapability;
import com.walpro.autobuilder.capability.api.DiagnosisCapability;
import com.walpro.autobuilder.capability.api.EvaluationCapability;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability;
import com.walpro.autobuilder.capability.api.InputComparisonCapability;
import com.walpro.autobuilder.capability.api.InterpretationCapability;
import com.walpro.autobuilder.capability.api.InvestigationCapability;
import com.walpro.autobuilder.capability.api.MergeCapability;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability;
import com.walpro.autobuilder.capability.api.SpecificationReadingCapability;
import com.walpro.autobuilder.capability.api.StillDoneCapability;
import com.walpro.autobuilder.capability.api.TestReviewCapability;
import com.walpro.autobuilder.capability.api.TestWritingCapability;
import com.walpro.autobuilder.capability.api.TrialImplementationCapability;
import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityCertification;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptorDigest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityPromotion;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityStatus;
import com.walpro.autobuilder.kernel.domain.capability.RegisteredCapability;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.event.capability.CapabilityCertified;
import com.walpro.autobuilder.kernel.event.capability.CapabilityPromoted;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRegistered;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRevoked;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;

/**
 * Autobuilder's own capabilities -- planner, evolution, evaluator, merger, interpreter, verifier, criteria judge, scope reviewer, investigator, goal comparison,
 * test writer, trial implementer, test reviewer,
 * criteria grounder, specification reader, diagnostician, coverage reviewer,
 * input comparison, still-done judge -- in the project journal, beside the ones others propose. The host installs them itself: each is registered with an executor of its own, certified for
 * as long as this build runs and promoted.
 */
@Component
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the list of this build's own capabilities, fixed at start; what is installed is in the journal")
public final class BuiltInCapabilities {
    private final ProjectKernel project;
    private final List<Capability<?, ?>> builtIns;

    @Autowired
    public BuiltInCapabilities(ProjectKernel project, PlanningCapability planner, BuiltInEvolution evolution,
                               EvaluationCapability evaluator, MergeCapability merger,
                               InterpretationCapability interpreter, VerificationCapability verifier,
                               CriteriaJudgementCapability judge, ScopeReviewCapability scopeReviewer,
                               InvestigationCapability investigator, GoalEquivalenceCapability equivalence,
                               TestWritingCapability testWriter, TrialImplementationCapability trialImplementer,
                               TestReviewCapability testReviewer, CriteriaGroundingCapability grounder,
                               SpecificationReadingCapability specificationReader,
                               DiagnosisCapability diagnostician, CoverageReviewCapability coverageReviewer,
                               InputComparisonCapability inputComparison, StillDoneCapability stillDone) {
        this(project, List.of(planner, evolution, evaluator, merger, interpreter, verifier, judge, scopeReviewer,
                investigator, equivalence, testWriter, trialImplementer, testReviewer, grounder, specificationReader,
                diagnostician, coverageReviewer, inputComparison, stillDone));
    }

    BuiltInCapabilities(ProjectKernel project, List<Capability<?, ?>> builtIns) {
        this.project = project;
        this.builtIns = List.copyOf(builtIns);
    }

    /**
     * Records this build's version of each in the open journal; writes nothing when they are there. An earlier build's
     * version is revoked; a version someone revoked stays revoked.
     */
    public void install() throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var snapshot = project.view().state();
            var host = journal.readAfter(0, 1).getFirst().actor();
            var effects = new ArrayList<DomainEvent>();
            for (var builtIn : builtIns) {
                effects.addAll(replaceEarlierVersions(snapshot, builtIn));
                if (!snapshot.capabilities().containsKey(builtIn.descriptor().reference())) {
                    effects.addAll(installation(builtIn, host));
                }
            }
            JournalCandidateCapabilities.appendBootstrapEvents(journal, snapshot.revision(),
                    scopedId(project.projectId(), "command", "install-built-ins:" + snapshot.revision()), effects);
            return null;
        });
    }

    /** Whether this build carries exactly that version. */
    boolean contains(CapabilityReference reference) {
        return builtIns.stream().anyMatch(builtIn -> builtIn.descriptor().reference().equals(reference));
    }

    private static List<DomainEvent> replaceEarlierVersions(KernelSnapshot snapshot, Capability<?, ?> builtIn) {
        var reference = builtIn.descriptor().reference();
        var effects = new ArrayList<DomainEvent>();
        for (var registered : snapshot.capabilities().values()) {
            var other = registered.descriptor().reference();
            if (other.id().equals(reference.id()) && !other.equals(reference)
                    && registered.status() != CapabilityStatus.REVOKED && registered.status() != CapabilityStatus.RETIRED) {
                effects.add(new CapabilityRevoked(other, Set.of(), "Replaced by build " + reference.version().value()));
            }
        }
        return effects;
    }

    private List<DomainEvent> installation(Capability<?, ?> builtIn, ActorId host) throws IOException {
        var descriptor = builtIn.descriptor();
        var reference = descriptor.reference();
        var key = JournalCandidateCapabilities.key(reference);
        var implementation = JournalCandidateCapabilities.implementationOf(project.projectId(), builtIn);
        var executor = new ActorId(scopedId(project.projectId(), "actor", "built-in:" + key));
        var descriptorDigest = CapabilityDescriptorDigest.of(descriptor);
        var at = Instant.now();
        var certification = new CapabilityCertification(scopedId(project.projectId(), "certification", key),
                reference, implementation.digest(), descriptorDigest, Set.of(), Set.of(), host, at, Instant.MAX);
        return List.of(
                new ActorRegistered(new Actor(executor, descriptor.description(), ActorType.CAPABILITY, Set.of(), true)),
                new CapabilityRegistered(new RegisteredCapability(descriptor, implementation.artifact(),
                        implementation.digest(), descriptorDigest, host, executor, CapabilityStatus.REGISTERED,
                        Optional.empty())),
                new CapabilityCertified(certification),
                new CapabilityPromoted(new CapabilityPromotion(reference, certification.certificationId(), host, Set.of(),
                        descriptor.description() + ", installed with this build", at)));
    }
}
