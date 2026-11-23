package com.walpro.autobuilder.analysis.structure;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;

/**
 * T6-T: the one parser the framework reads a target's Java sources with, set to a language level that reads what
 * targets write.
 *
 * <p>Eleven places each built a parser of their own, at the library's default level, which reads
 * neither a record nor a text block: a source using either came back as a failed parse, and each caller took that
 * for "nothing declared here". The same fact cost the loop's own output a test in every ladder-grind run until
 * 2026-10-13 (a class written by the model parsed a record at the default level and got an empty answer); the
 * framework's readers of structure, wiring, grounding and merge regressions had it too, unobserved. One level, in
 * one place, the same as {@code JavaParserConfig} sets for the static parser.
 */
public final class JavaSources {

    /**
     * The language level every reader of Java source in the framework parses at -- the one place it is set.
     *
     * <p>It was JAVA_17, written out in 26 places, and the library (3.25.7) had no level that read a Java 21
     * pattern switch with a qualified type ({@code case Outer.Inner name ->}). A file using one came back as a
     * failed parse, and each reader took that for "nothing here": the evolution prompt's source block named
     * GoalPlannerService "too large to show here" in every prompt of the T4-FK carry-through
     * (2026-11-23_23-50-12) -- it was the file the ticket is about -- and the model, never shown a line of it,
     * answered with an empty file block to "read it first". At 3.26.4 and JAVA_21 all 1,161 of Autobuilder's own
     * source files parse; at JAVA_17 one did not. Targets are written for the JDK this framework runs on.
     */
    public static final ParserConfiguration.LanguageLevel LEVEL = ParserConfiguration.LanguageLevel.JAVA_21;

    private JavaSources() {
    }

    /** A parser of its own for the caller: a {@code JavaParser} keeps state while it parses. */
    public static JavaParser parser() {
        return new JavaParser(new ParserConfiguration().setLanguageLevel(LEVEL));
    }
}
