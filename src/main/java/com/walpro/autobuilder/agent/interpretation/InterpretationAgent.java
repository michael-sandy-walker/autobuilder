package com.walpro.autobuilder.agent.interpretation;

import com.walpro.autobuilder.run.evaluation.InterpretationOutcome;
import com.walpro.autobuilder.run.CycleContextData;

public interface InterpretationAgent {
    InterpretationOutcome interpret(CycleContextData context);
}
