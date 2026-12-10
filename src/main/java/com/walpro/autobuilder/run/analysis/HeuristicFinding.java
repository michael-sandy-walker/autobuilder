package com.walpro.autobuilder.run.analysis;

public record HeuristicFinding(String description, Severity severity, String type, String path) {
    public enum Severity { INFO, WARNING, CRITICAL }
}