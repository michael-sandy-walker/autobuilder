package com.walpro.autobuilder.run.goal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class GoalEntity implements GoalView {

    private String id;
    private String description;
    private String role;
    private GoalType type;
    @JsonIgnore
    private String parentId;
    private GoalStatus status;
    private Instant created;
    private Instant completed;
    private Instant givenUp;
    private String resolution;
    /** Working state only: counters, banks, attempt ids (see {@link WorkingState}). */
    private Map<String, Object> metadata = new WorkingState();
    private GoalKind kind;

    // The goal's definition besides its wording and parent; the journal is its source (T4-MD).
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private List<String> acceptanceCriteria = List.of();
    private SubgoalOrigin origin;
    private GoalPlanning planning = GoalPlanning.NONE;

    @JsonProperty("subGoals")
    private List<GoalEntity> subGoals = new ArrayList<>();

    public GoalEntity() {}

    public GoalEntity(String id, String description, String role, GoalType type, String parentId) {
        this.id = id;
        this.description = description;
        this.role = role;
        this.type = type;
        this.parentId = parentId;
        this.status = GoalStatus.ACTIVE;
        this.created = Instant.now();
    }
    
    public GoalEntity(String id, String description, String role, GoalType type,
    		GoalStatus status, Instant created, String parentId,
    		Map<String, Object> metadata) {
    	this.id = id;
    	this.description = description;
    	this.role = role;
    	this.type = type;
    	this.status = status != null ? status : GoalStatus.ACTIVE;
    	this.created = created != null ? created : Instant.now();
    	this.parentId = parentId;
    	setMetadata(metadata);
    }
    
    /**
     * Sets the working state. A goal stored before 2026-12-16 kept its definition in this map: those keys are taken
     * into the typed fields, the rest is the working state.
     */
    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = new WorkingState();
        if (metadata == null) return;
        var definition = new HashMap<String, Object>();
        metadata.forEach((key, value) -> {
            if (LegacyGoalDefinition.isDefinitionKey(key)) definition.put(key, value);
            else this.metadata.put(key, value);
        });
        LegacyGoalDefinition.takeInto(definition, this);
    }

    /** The declared criteria, in order; empty when the goal is judged on its objective. */
    public void setAcceptanceCriteria(List<String> acceptanceCriteria) {
        this.acceptanceCriteria = acceptanceCriteria == null ? List.of()
                : java.util.Collections.unmodifiableList(new ArrayList<>(acceptanceCriteria));
    }

    public void setPlanning(GoalPlanning planning) {
        this.planning = planning == null ? GoalPlanning.NONE : planning;
    }

    @JsonIgnore
    @Override
    public int getMergeCount() {
        Object val = metadata != null ? metadata.get("mergeCount") : null;
        return val instanceof Number n ? n.intValue() : 0;
    }

}
