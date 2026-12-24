package com.walpro.autobuilder.core.deliberation;

import com.walpro.autobuilder.run.Signals;

import com.walpro.autobuilder.run.DeliberationResult;
public record DeliberationDecision(
        Signals signals,
        DeliberationResult result
) { }
