package com.walpro.autobuilder.core.deliberation;

import com.walpro.autobuilder.run.StrategyView;

import com.walpro.autobuilder.run.DeliberationResult;
public interface DeliberationProposer {
    DeliberationResult propose(StrategyView context);
}
