package com.walpro.autobuilder.core.deliberation;

import com.walpro.autobuilder.run.CycleContextData;

import com.walpro.autobuilder.run.DeliberationResult;
public interface DeliberationProposer {
    DeliberationResult propose(CycleContextData context);
}
