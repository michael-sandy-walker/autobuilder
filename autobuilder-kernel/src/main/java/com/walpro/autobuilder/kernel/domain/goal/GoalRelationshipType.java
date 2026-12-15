package com.walpro.autobuilder.kernel.domain.goal;

public enum GoalRelationshipType {

    REQUIRED_SUBGOAL,
    OPTIONAL_SUBGOAL,
    DEPENDS_ON,
    SUPERSEDES,
    REFINES,
    CONFLICTS_WITH
}