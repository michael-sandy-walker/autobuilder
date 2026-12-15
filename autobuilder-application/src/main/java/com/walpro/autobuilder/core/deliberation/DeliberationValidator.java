package com.walpro.autobuilder.core.deliberation;

import com.walpro.autobuilder.run.DeliberationResult;
public interface DeliberationValidator {
    DeliberationResult validate(DeliberationResult result);
}
