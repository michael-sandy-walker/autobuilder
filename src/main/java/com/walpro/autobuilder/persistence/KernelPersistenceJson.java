package com.walpro.autobuilder.persistence;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.KeyDeserializer;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeDeferred;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeRejected;
import com.walpro.autobuilder.kernel.event.mutation.LegacyLiveChangeObserved;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergePublished;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.goal.GoalDefinitionChanged;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRegistered;
import com.walpro.autobuilder.kernel.event.capability.CapabilityCertified;
import com.walpro.autobuilder.kernel.event.capability.CapabilityPromoted;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRevoked;
import com.walpro.autobuilder.kernel.event.execution.ExecutionRequested;
import com.walpro.autobuilder.kernel.event.execution.ExecutionStarted;
import com.walpro.autobuilder.kernel.event.execution.ExecutionCompleted;
import com.walpro.autobuilder.kernel.event.goal.GoalFulfilled;
import com.walpro.autobuilder.kernel.event.goal.GoalActivated;
import com.walpro.autobuilder.kernel.event.goal.GoalFailed;
import com.walpro.autobuilder.kernel.event.goal.GoalSubsumed;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessed;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessmentSuperseded;
import com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded;
import com.walpro.autobuilder.kernel.event.integration.IntegrationStarted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationCompleted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationFailed;
import com.walpro.autobuilder.kernel.event.integration.IntegrationRecovered;
import com.walpro.autobuilder.kernel.event.integration.IntegrationVerified;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;

import java.io.IOException;

/** Explicit JSON types shared by the journal and observation files. */
public final class KernelPersistenceJson {
    private KernelPersistenceJson() {}

    public static ObjectMapper createMapper() {
        return JsonMapper.builder()
                .disable(MapperFeature.AUTO_DETECT_IS_GETTERS)
                .addModule(new Jdk8Module())
                .addModule(new JavaTimeModule())
                .addModule(artifactKeys())
                .addMixIn(DomainEvent.class, StoredEvent.class)
                .addMixIn(EvidenceSubject.class, StoredEvidenceSubject.class)
                .addMixIn(ArtifactChange.class, StoredArtifactChange.class)
                .build();
    }

    private static SimpleModule artifactKeys() {
        var module = new SimpleModule("kernel-artifact-keys");
        module.addKeySerializer(ArtifactId.class, new JsonSerializer<>() {
            @Override
            public void serialize(ArtifactId id, JsonGenerator output, SerializerProvider serializers) throws IOException {
                output.writeFieldName(id.value().toString());
            }
        });
        module.addKeyDeserializer(ArtifactId.class, new KeyDeserializer() {
            @Override
            public ArtifactId deserializeKey(String key, DeserializationContext context) {
                return ArtifactId.of(key);
            }
        });
        return module;
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "payloadType")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ActorRegistered.class, name = "ActorRegistered"),
            @JsonSubTypes.Type(value = AuthorityGranted.class, name = "AuthorityGranted"),
            @JsonSubTypes.Type(value = LegacyMergeDeferred.class, name = "LegacyMergeDeferred"),
            @JsonSubTypes.Type(value = LegacyMergeRejected.class, name = "LegacyMergeRejected"),
            @JsonSubTypes.Type(value = LegacyLiveChangeObserved.class, name = "LegacyLiveChangeObserved"),
            @JsonSubTypes.Type(value = LegacyMergePublished.class, name = "LegacyMergePublished"),
            @JsonSubTypes.Type(value = MutationEvaluationObserved.class, name = "MutationEvaluationObserved"),
            @JsonSubTypes.Type(value = LegacyStateImported.class, name = "LegacyStateImported"),
            @JsonSubTypes.Type(value = ProjectBootstrapped.class, name = "ProjectBootstrapped"),
            @JsonSubTypes.Type(value = GoalCreated.class, name = "GoalCreated"),
            @JsonSubTypes.Type(value = GoalDefinitionChanged.class, name = "GoalDefinitionChanged"),
            @JsonSubTypes.Type(value = GoalDispositionRecorded.class, name = "GoalDispositionRecorded"),
            @JsonSubTypes.Type(value = GoalFulfilled.class, name = "GoalFulfilled"),
            @JsonSubTypes.Type(value = GoalActivated.class, name = "GoalActivated"),
            @JsonSubTypes.Type(value = GoalFailed.class, name = "GoalFailed"),
            @JsonSubTypes.Type(value = GoalSubsumed.class, name = "GoalSubsumed"),
            @JsonSubTypes.Type(value = CriterionAssessed.class, name = "CriterionAssessed"),
            @JsonSubTypes.Type(value = CriterionAssessmentSuperseded.class, name = "CriterionAssessmentSuperseded"),
            @JsonSubTypes.Type(value = EvidenceRecorded.class, name = "EvidenceRecorded"),
            @JsonSubTypes.Type(value = CapabilityRegistered.class, name = "CapabilityRegistered"),
            @JsonSubTypes.Type(value = CapabilityCertified.class, name = "CapabilityCertified"),
            @JsonSubTypes.Type(value = CapabilityPromoted.class, name = "CapabilityPromoted"),
            @JsonSubTypes.Type(value = CapabilityRevoked.class, name = "CapabilityRevoked"),
            @JsonSubTypes.Type(value = ExecutionRequested.class, name = "ExecutionRequested"),
            @JsonSubTypes.Type(value = ExecutionStarted.class, name = "ExecutionStarted"),
            @JsonSubTypes.Type(value = ExecutionCompleted.class, name = "ExecutionCompleted"),
            @JsonSubTypes.Type(value = IntegrationStarted.class, name = "IntegrationStarted"),
            @JsonSubTypes.Type(value = IntegrationCompleted.class, name = "IntegrationCompleted"),
            @JsonSubTypes.Type(value = IntegrationFailed.class, name = "IntegrationFailed"),
            @JsonSubTypes.Type(value = IntegrationRecovered.class, name = "IntegrationRecovered"),
            @JsonSubTypes.Type(value = IntegrationVerified.class, name = "IntegrationVerified"),
            @JsonSubTypes.Type(value = MutationProposed.class, name = "MutationProposed"),
            @JsonSubTypes.Type(value = MutationAccepted.class, name = "MutationAccepted")
    })
    private interface StoredEvent {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "subjectType")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = EvidenceSubject.ArtifactSubject.class, name = "artifact"),
            @JsonSubTypes.Type(value = EvidenceSubject.MutationSubject.class, name = "mutation"),
            @JsonSubTypes.Type(value = EvidenceSubject.IntegrationSubject.class, name = "integration"),
            @JsonSubTypes.Type(value = EvidenceSubject.GoalSubject.class, name = "goal"),
            @JsonSubTypes.Type(value = EvidenceSubject.CapabilitySubject.class, name = "capability")
    })
    private interface StoredEvidenceSubject {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "changeType")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ArtifactCreation.class, name = "creation"),
            @JsonSubTypes.Type(value = ArtifactModification.class, name = "modification"),
            @JsonSubTypes.Type(value = ArtifactDeletion.class, name = "deletion")
    })
    private interface StoredArtifactChange {}
}
