package com.walpro.autobuilder.run.build;

/** Per-line classification of a single diagnostic; surfaced for tests + downstream
 *  steering that wants the file/line/column. */
public record ClassifiedDiagnostic(String file, int line, int column, String message) {}
