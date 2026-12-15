package com.walpro.autobuilder.build;

/**
 * Whether the operator declared the project's own test suite an authority -- the evaluator, the heuristics and the
 * operator's suite measure read the suite only then. T4-MN: owned here, implemented by the goal side's
 * {@code DeclaredTestSuite}, so its readers do not depend on the planner.
 */
public interface DeclaredSuite {

    boolean isDeclared();
}
