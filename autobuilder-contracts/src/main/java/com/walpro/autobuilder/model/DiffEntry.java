package com.walpro.autobuilder.model;

public record DiffEntry(DiffType type, String path, String oldContent, String newContent, int linesAdded, int linesDeleted) {}