package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.service.RunCoordinator;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * T4-ML: a command refused because the cycle under way did not end in time -- nothing was applied, and nothing will
 * be later. The same shape as every other refusal.
 */
@RestControllerAdvice(basePackageClasses = CycleStillRunningAdvice.class)
public class CycleStillRunningAdvice {

    @ExceptionHandler(RunCoordinator.CycleStillRunning.class)
    public ResponseEntity<Map<String, Object>> cycleStillRunning(RunCoordinator.CycleStillRunning e) {
        return ResponseEntity.status(409).body(Map.of("ok", false, "message", e.getMessage()));
    }
}
