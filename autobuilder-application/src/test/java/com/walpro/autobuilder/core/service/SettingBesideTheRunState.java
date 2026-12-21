package com.walpro.autobuilder.core.service;

import org.springframework.beans.factory.annotation.Value;

/**
 * A known violation for {@code ArchitectureRulesTest}: a class of the run package that binds its own settings, one as
 * a field and one as a constructor parameter, instead of reading {@link RunSettings}.
 */
public final class SettingBesideTheRunState {

    @Value("${autobuilder.example.limit:5}")
    private int limit;

    private final boolean enabled;

    SettingBesideTheRunState(@Value("${autobuilder.example.enabled:true}") boolean enabled) {
        this.enabled = enabled;
    }

    int limit() {
        return enabled ? limit : 0;
    }
}
