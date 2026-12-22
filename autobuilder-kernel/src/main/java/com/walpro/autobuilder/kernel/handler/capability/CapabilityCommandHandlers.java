package com.walpro.autobuilder.kernel.handler.capability;

import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.*;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.ResourceReference;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.event.capability.*;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Capabilities change eligibility through admitted decisions recorded in the project journal. */
public final class CapabilityCommandHandlers {
    public static final EvidenceType CERTIFICATION_REPORT = new EvidenceType("kernel", "capability-certification", 1);
    public static final Permission REGISTER = new Permission("kernel", "register-capability");
    public static final Permission CERTIFY = new Permission("kernel", "certify-capability");
    public static final Permission PROMOTE = new Permission("kernel", "promote-capability");
    public static final Permission REVOKE = new Permission("kernel", "revoke-capability");

    private CapabilityCommandHandlers() {}

    public static List<CommandHandler<?>> all() {
        return List.of(handler(Register.class, CapabilityCommandHandlers::register),
                handler(Certify.class, CapabilityCommandHandlers::certify),
                handler(Promote.class, CapabilityCommandHandlers::promote),
                handler(Revoke.class, CapabilityCommandHandlers::revoke),
                handler(Suspend.class, CapabilityCommandHandlers::suspend),
                handler(Resume.class, CapabilityCommandHandlers::resume));
    }

    public static Optional<List<AccessRequirement>> access(KernelCommand command) {
        return switch (command) {
            case Register register -> access(REGISTER, register.descriptor().reference());
            case Certify certify -> access(CERTIFY, certify.capability());
            case Promote promote -> access(PROMOTE, promote.capability());
            case Revoke revoke -> access(REVOKE, revoke.capability());
            // Taking a version out of selection is a withdrawal; putting one back is a promotion.
            case Suspend suspend -> access(REVOKE, suspend.capability());
            case Resume resume -> access(PROMOTE, resume.capability());
            default -> Optional.empty();
        };
    }

    public static ResourceReference resource(CapabilityReference capability) {
        var id = capability.id().value();
        return new ResourceReference("capability-version", id.namespace().length() + ":" + id.namespace()
                + id.name().length() + ":" + id.name() + capability.version().value());
    }

    private static Optional<List<AccessRequirement>> access(Permission permission, CapabilityReference capability) {
        return Optional.of(List.of(new AccessRequirement(permission, resource(capability))));
    }

    private static KernelDecision register(Register command, KernelSnapshot snapshot, DecisionContext context) {
        var descriptor = command.descriptor();
        if (snapshot.capabilities().containsKey(descriptor.reference())) {
            return Rejected.of(RejectionCode.CAPABILITY_ALREADY_EXISTS);
        }
        if (descriptor.description() == null || descriptor.description().isBlank()
                || descriptor.provides().isEmpty() || descriptor.contracts().isEmpty()
                || command.implementation() == null || command.implementationDigest() == null) {
            return Rejected.of(RejectionCode.INVALID_COMMAND, "Capability requires an implementation and versioned contracts");
        }
        var registered = new RegisteredCapability(descriptor, command.implementation(), command.implementationDigest(),
                CapabilityDescriptorDigest.of(descriptor), context.actor(), new ActorId(command.metadata().commandId()),
                CapabilityStatus.REGISTERED, Optional.empty());
        if (snapshot.actors().containsKey(registered.executor())) return Rejected.of(RejectionCode.INVALID_COMMAND);
        return Accepted.of(new ActorRegistered(new Actor(registered.executor(), descriptor.description(), ActorType.CAPABILITY,
                Set.of(), true)), new CapabilityRegistered(registered));
    }

    private static KernelDecision certify(Certify command, KernelSnapshot snapshot, DecisionContext context) {
        var capability = snapshot.capabilities().get(command.capability());
        if (capability == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
        if (capability.status() == CapabilityStatus.REVOKED || capability.status() == CapabilityStatus.RETIRED) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        if (capability.descriptor().verification().isEmpty()) {
            return Rejected.of(RejectionCode.INVALID_COMMAND, "The capability does not declare how it is verified");
        }
        if (!independent(context, snapshot, capability)) return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY);
        if (!capability.implementationDigest().equals(command.testedImplementation())
                || !capability.descriptorDigest().equals(command.testedDescriptor())) {
            return Rejected.of(RejectionCode.EVIDENCE_VERSION_MISMATCH);
        }
        var report = command.report();
        if (report == null || report.payload() == null || !CERTIFICATION_REPORT.equals(report.type())
                || !report.subject().equals(new EvidenceSubject.CapabilitySubject(command.capability()))
                || !report.producer().equals(context.actor()) || report.recordedAt().isAfter(context.decisionTime())
                || !report.evaluatedVersions().equals(Map.of(capability.implementation().id(), capability.implementation().version()))
                || snapshot.containsEvidence(report.id()) || command.validUntil() == null
                || !context.decisionTime().isBefore(command.validUntil())) {
            return Rejected.of(RejectionCode.INVALID_EVIDENCE, "The certifier must report a check of this exact implementation");
        }
        var certification = new CapabilityCertification(command.metadata().commandId(), command.capability(),
                command.testedImplementation(), command.testedDescriptor(), Set.of(report.id()), context.evaluatedPolicies(),
                context.actor(), context.decisionTime(), command.validUntil());
        return Accepted.of(new EvidenceRecorded(report), new CapabilityCertified(certification));
    }

    private static KernelDecision promote(Promote command, KernelSnapshot snapshot, DecisionContext context) {
        var capability = snapshot.capabilities().get(command.capability());
        if (capability == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
        var certificate = capability.certification().orElse(null);
        if (capability.status() != CapabilityStatus.CERTIFIED || certificate == null
                || !certificate.certificationId().equals(command.certificationId())
                || context.decisionTime().isBefore(certificate.certifiedAt())
                || !context.decisionTime().isBefore(certificate.validUntil())) {
            return Rejected.of(RejectionCode.CAPABILITY_NOT_CERTIFIED);
        }
        if (!independent(context, snapshot, capability) || context.actor().equals(certificate.certifiedBy())) {
            return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY);
        }
        if (command.rationale() == null || command.rationale().isBlank()) return Rejected.of(RejectionCode.INVALID_COMMAND);
        var events = new java.util.ArrayList<com.walpro.autobuilder.kernel.event.DomainEvent>();
        events.add(new CapabilityPromoted(new CapabilityPromotion(command.capability(), certificate.certificationId(),
                context.actor(), context.evaluatedPolicies(), command.rationale(), context.decisionTime())));
        events.addAll(supersede(snapshot, command.capability()));
        return new com.walpro.autobuilder.kernel.decision.Accepted(events);
    }

    /** One version of a capability is selectable at a time: the others that are active are suspended, reversibly. */
    private static List<CapabilitySuspended> supersede(KernelSnapshot snapshot, CapabilityReference selected) {
        return snapshot.capabilities().values().stream()
                .map(registered -> registered.descriptor().reference())
                .filter(other -> other.id().equals(selected.id()) && !other.equals(selected))
                .filter(other -> snapshot.capabilities().get(other).status() == CapabilityStatus.ACTIVE)
                .map(other -> new CapabilitySuspended(other, "Superseded by version " + selected.version().value()))
                .toList();
    }

    private static KernelDecision suspend(Suspend command, KernelSnapshot snapshot, DecisionContext context) {
        var capability = snapshot.capabilities().get(command.capability());
        if (capability == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
        if (capability.status() != CapabilityStatus.ACTIVE) return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        if (command.rationale() == null || command.rationale().isBlank()) return Rejected.of(RejectionCode.INVALID_COMMAND);
        return Accepted.of(new CapabilitySuspended(command.capability(), command.rationale()));
    }

    /** As a promotion: an independent actor, a certificate that still holds; the other active versions step aside. */
    private static KernelDecision resume(Resume command, KernelSnapshot snapshot, DecisionContext context) {
        var capability = snapshot.capabilities().get(command.capability());
        if (capability == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
        var certificate = capability.certification().orElse(null);
        if (capability.status() != CapabilityStatus.SUSPENDED) return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        if (certificate == null || context.decisionTime().isBefore(certificate.certifiedAt())
                || !context.decisionTime().isBefore(certificate.validUntil())) {
            return Rejected.of(RejectionCode.CAPABILITY_NOT_CERTIFIED);
        }
        if (!independent(context, snapshot, capability) || context.actor().equals(certificate.certifiedBy())) {
            return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY);
        }
        if (command.rationale() == null || command.rationale().isBlank()) return Rejected.of(RejectionCode.INVALID_COMMAND);
        var events = new java.util.ArrayList<com.walpro.autobuilder.kernel.event.DomainEvent>();
        events.add(new CapabilityResumed(command.capability(), certificate.certificationId(), command.rationale()));
        events.addAll(supersede(snapshot, command.capability()));
        return new com.walpro.autobuilder.kernel.decision.Accepted(events);
    }

    private static KernelDecision revoke(Revoke command, KernelSnapshot snapshot, DecisionContext context) {
        var capability = snapshot.capabilities().get(command.capability());
        if (capability == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
        if (capability.status() == CapabilityStatus.REVOKED || capability.status() == CapabilityStatus.RETIRED) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        if (command.rationale() == null || command.rationale().isBlank()) return Rejected.of(RejectionCode.INVALID_COMMAND);
        return Accepted.of(new CapabilityRevoked(command.capability(), Set.of(), command.rationale()));
    }

    private static boolean independent(DecisionContext context, KernelSnapshot snapshot, RegisteredCapability capability) {
        return !capability.registeredBy().equals(context.actor()) && snapshot.actors().get(context.actor()).type() != ActorType.CAPABILITY;
    }

    private interface Decision<C extends KernelCommand> {
        KernelDecision decide(C command, KernelSnapshot snapshot, DecisionContext context);
    }

    private static <C extends KernelCommand> CommandHandler<C> handler(Class<C> type, Decision<C> decision) {
        return new CommandHandler<>() {
            @Override
            public Class<C> commandType() {
                return type;
            }

            @Override
            public KernelDecision handle(C command, KernelSnapshot snapshot, DecisionContext context) {
                return decision.decide(command, snapshot, context);
            }
        };
    }
}
