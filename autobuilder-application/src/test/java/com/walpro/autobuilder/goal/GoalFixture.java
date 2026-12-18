package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * T4-MD step 8, tests only: the goal package as a run wires it -- one tree, its commands, its sync, the work intake,
 * the closure's claims and refusals, the requirements view and the progression -- built from what the goal planner
 * was built from, for the tests written against the planner before it was deleted. It decides nothing: each read and
 * write below is its owner's, named as the planner named it; a setter hands the collaborator to every owner that reads
 * it. A mocked fixture has none of these; the {@code testsupport} helpers give it owners that answer as it is stubbed.
 */
public class GoalFixture {

    public final GoalTree tree;
    public final GoalCommands commands;
    public final GoalTreeSync sync;
    public final WorkItemIntake workItems;
    public final ClosureRefusals refusals;
    public final RequirementsView requirements;
    public final ClosureClaims claims;
    public final GoalProgression progression;
    final GoalSelection current;
    final FileService fileService;
    final GoalGraphService goalGraphService;
    final GoalPlannerConfigProperties goalPlannerConfig;
    final GoalLifecycleCommands journalGoals;

    public GoalFixture(FileService fileService, GoalGraphService goalGraphService, GoalPlannerConfigProperties config,
                       GoalLifecycleCommands journalGoals) {
        this(fileService, goalGraphService, config, journalGoals, new GoalTree(fileService, config));
    }

    public GoalFixture(FileService fileService, GoalGraphService goalGraphService, GoalPlannerConfigProperties config,
                       GoalLifecycleCommands journalGoals, GoalTree tree) {
        this(fileService, goalGraphService, config, journalGoals, tree,
                new GoalCommands(journalGoals, tree, goalGraphService,
                        com.walpro.autobuilder.goal.purpose.PurposeService.fileOnly(fileService), config));
    }

    public GoalFixture(FileService fileService, GoalGraphService goalGraphService, GoalPlannerConfigProperties config,
                       GoalLifecycleCommands journalGoals, GoalTree tree, GoalCommands commands) {
        this.tree = tree;
        this.current = tree.current;
        this.fileService = fileService;
        this.goalGraphService = goalGraphService;
        this.goalPlannerConfig = config;
        this.journalGoals = journalGoals;
        this.commands = commands;
        if (commands.purpose() != null) commands.purpose().setTree(tree);
        this.sync = new GoalTreeSync(journalGoals, tree, commands, goalGraphService, config);
        this.workItems = new WorkItemIntake(tree, commands, goalGraphService);
        this.refusals = new ClosureRefusals(tree, commands);
        this.requirements = new RequirementsView(tree, commands.purpose(), fileService);
        this.claims = new ClosureClaims(tree, commands, workItems, refusals, requirements);
        this.progression = new GoalProgression(tree, commands, workItems, claims, refusals, requirements,
                goalGraphService, fileService);
    }

    public com.walpro.autobuilder.goal.purpose.PurposeService purpose() {
        return commands.purpose();
    }

    // ---- collaborators, handed to every owner that reads them ----

    public void setClosureClaimVerifier(com.walpro.autobuilder.build.ClosureClaimVerifier v) {
        claims.setClosureClaimVerifier(v);
        progression.setClosureClaimVerifier(v);
    }

    public void setPackageGate(com.walpro.autobuilder.build.PackageGate gate) {
        claims.setPackageGate(gate);
        progression.setPackageGate(gate);
    }

    public void setEndpointSurfaceQuery(com.walpro.autobuilder.structure.EndpointSurfaceQuery q) {
        workItems.setEndpointSurfaceQuery(q);
        requirements.setEndpointSurfaceQuery(q);
        progression.setEndpointSurfaceQuery(q);
    }

    public void setExercisableCriterionQuery(com.walpro.autobuilder.build.ExercisableCriterionQuery q) {
        requirements.setExercisableCriterionQuery(q);
        progression.setExercisableCriterionQuery(q);
    }

    public void setGoalSimilarityService(GoalSimilarityService s) {
        workItems.setGoalSimilarityService(s);
        progression.setGoalSimilarityService(s);
    }

    public void setCoverageRetrospectiveService(com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService s) {
        workItems.setCoverageRetrospectiveService(s);
    }

    public void setCriteriaVerificationService(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService s) {
        progression.setCriteriaVerificationService(s);
    }

    public void setGoalAdoptionService(GoalAdoptionService s) {
        progression.setGoalAdoptionService(s);
    }

    public void setObjectiveMetClosure(ObjectiveMetClosure c) {
        progression.setObjectiveMetClosure(c);
    }

    public void setSuiteMeasure(com.walpro.autobuilder.build.OperatorSuiteMeasure m) {
        progression.setSuiteMeasure(m);
    }

    public void setTestRunGate(com.walpro.autobuilder.build.TestRunGate gate) {
        progression.setTestRunGate(gate);
    }

    public void setBootGate(com.walpro.autobuilder.build.BootGate gate) {
        progression.setBootGate(gate);
    }

    public void setBrokenTestQuarantine(com.walpro.autobuilder.build.BrokenTestQuarantine q) {
        progression.setBrokenTestQuarantine(q);
    }

    public void setValueObservationProbe(com.walpro.autobuilder.build.ValueObservationProbe p) {
        progression.setValueObservationProbe(p);
    }

    public void setProtectedPaths(com.walpro.autobuilder.build.ProtectedPaths p) {
        progression.setProtectedPaths(p);
    }

    public void setSpecBehaviourQuery(com.walpro.autobuilder.structure.SpecEndpointBehaviourQuery q) {
        requirements.setSpecBehaviourQuery(q);
    }

    public void setInputComparison(InputComparison c) {
        requirements.setInputComparison(c);
    }

    public void setStuckLayer(com.walpro.autobuilder.build.StuckReporter s) {
        refusals.setStuckLayer(s);
    }

    public void setReopenWhenSuiteMoved(boolean on) {
        progression.setReopenWhenSuiteMoved(on);
    }

    public void setPlanningCallback(PlanningCallback callback) {
        progression.setPlanningCallback(callback);
    }

    // ---- reads (the tree's) ----

    public GoalView getGoalById(String id) { return tree.getGoalById(id); }
    public GoalView getRootGoal() { return tree.getRootGoal(); }
    public List<GoalView> getAllGoals() { return tree.getAllGoals(); }
    public List<GoalView> getSubGoals(String parentId) { return tree.getSubGoals(parentId); }
    public GoalView getCurrentSubGoal() { return tree.getCurrentSubGoal(); }
    public GoalView peekCurrentSubGoal() { return tree.peekCurrentSubGoal(); }
    public String getCurrentSubGoalId() { return tree.getCurrentSubGoalId(); }
    public List<GoalView> getRemainingGoals() { return tree.getRemainingGoals(); }
    public List<GoalView> getCompletedGoals() { return tree.getCompletedGoals(); }
    public List<GoalView> getAbandonedGoals() { return tree.getAbandonedGoals(); }
    public void setCurrentCycleContext(CycleContextData ctx) { tree.setCurrentCycleContext(ctx); }
    public CycleContextData getCurrentCycleContext() { return tree.getCurrentCycleContext(); }
    public int getGoalMetadataInt(GoalView goal, String key) { return tree.getGoalMetadataInt(goal, key); }
    public int getGoalMetadataInt(String goalId, String key) { return tree.getGoalMetadataInt(goalId, key); }
    public String getGoalMetadataString(String goalId, String key) { return tree.getGoalMetadataString(goalId, key); }
    public Map<Integer, Boolean> getCriteriaPassStatus(GoalView goal) { return tree.getCriteriaPassStatus(goal); }
    public Map<Integer, Integer> getCriteriaFailStreak(GoalView goal) { return tree.getCriteriaFailStreak(goal); }
    public int countUnmetCriteria(String goalId) { return tree.countUnmetCriteria(goalId); }
    public boolean allCriteriaDefinedAndBanked(String goalId) { return tree.allCriteriaDefinedAndBanked(goalId); }
    public boolean hasAcceptanceCriteria(String goalId) { return tree.hasAcceptanceCriteria(goalId); }
    public boolean isExtraOriginSubgoal(String goalId) { return tree.isExtraOriginSubgoal(goalId); }
    public boolean hasNoActiveDescendants(String goalId) { return tree.hasNoActiveDescendants(goalId); }
    public int countCompletedSubgoalsWithMerges() { return tree.countCompletedSubgoalsWithMerges(); }
    public List<com.walpro.autobuilder.run.ChannelRequest> getSubgoalRequests(GoalView goal) { return tree.getSubgoalRequests(goal); }
    GoalEntity goalEntity(String id) { return tree.goalEntity(id); }
    GoalEntity rootGoalEntity() { return tree.rootGoalEntity(); }
    GoalEntity currentSubGoalEntity() { return tree.currentSubGoalEntity(); }
    List<GoalEntity> allGoalEntities() { return tree.allGoalEntities(); }
    List<GoalEntity> subGoalEntities(String parentId) { return tree.subGoalEntities(parentId); }
    List<GoalEntity> remainingGoalEntities() { return tree.remainingGoalEntities(); }
    List<GoalEntity> completedGoalEntities() { return tree.completedGoalEntities(); }
    List<GoalEntity> abandonedGoalEntities() { return tree.abandonedGoalEntities(); }

    // ---- writes (the commands') ----

    public void incrementGoalMetadataInt(String goalId, String key) { commands.incrementGoalMetadataInt(goalId, key); }
    public void resetGoalMetadataInt(String goalId, String key) { commands.resetGoalMetadataInt(goalId, key); }
    public void setGoalMetadataStrings(String goalId, String key, List<String> values) { commands.setGoalMetadataStrings(goalId, key, values); }
    public void incrementGoalMergeCount(String goalId) { commands.incrementGoalMergeCount(goalId); }
    public void recordMergedFiles(String goalId, Collection<String> paths) { commands.recordMergedFiles(goalId, paths); }
    public void saveCriteriaFailStreak(String goalId, Map<Integer, Integer> streak) { commands.saveCriteriaFailStreak(goalId, streak); }
    public void saveSubgoalRequests(String goalId, List<com.walpro.autobuilder.run.ChannelRequest> r) { commands.saveSubgoalRequests(goalId, r); }
    public AttemptIds ensureAttemptIdsForCurrentScope() { return commands.ensureAttemptIdsForCurrentScope(); }
    public GoalCommands.SubGoalRepair repairCurrentSubGoalIfStale() { return commands.repairCurrentSubGoalIfStale(); }
    public void pruneCompletedBranches() { commands.pruneCompletedBranches(); }

    // ---- work items, requirements, progression ----

    public CoverageReviewResult triggerManualCoverageReview() { return workItems.triggerManualCoverageReview(); }
    public int countClosureEdgeInjections() { return workItems.countClosureEdgeInjections(); }
    public boolean injectObservedBehaviouralDefect(String d) { return workItems.injectObservedBehaviouralDefect(d); }
    public boolean injectObservedBehaviouralDefect(String d, List<String> refuted) { return workItems.injectObservedBehaviouralDefect(d, refuted); }
    public boolean injectObservedBehaviouralDefect(String d, List<String> refuted, String claim) { return workItems.injectObservedBehaviouralDefect(d, refuted, claim); }
    public boolean requireEntryPointNow(Map<String, String> outputFiles) { return workItems.requireEntryPointNow(outputFiles); }
    WorkItemIntake workItems() { return workItems; }
    ClosureClaims closureClaims() { return claims; }
    public List<String> requirementsWorthObserving() { return requirements.requirementsWorthObserving(); }
    public boolean seedIsEarned() { return requirements.seedIsEarned(); }
    public List<String> specDerivedRequirements() { return requirements.specDerivedRequirements(); }
    public List<String> specBoundBehaviouralCriteria() { return requirements.specBoundBehaviouralCriteria(); }
    public List<String> writtenRequirementLines() { return requirements.writtenRequirementLines(); }
    public com.walpro.autobuilder.run.goal.InputEvent decidedInput(String goalId) { return requirements.decidedInput(goalId); }
    public boolean isOpenStructuralRepairLeaf(String goalId) { return requirements.isOpenStructuralRepairLeaf(goalId); }
    public Map<String, String> outputNow() { return requirements.outputNow(); }
    public int assertGoalTreeIntegrity() { return progression.assertGoalTreeIntegrity(); }
}
