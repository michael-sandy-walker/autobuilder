package com.walpro.autobuilder.settings;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "autobuilder.kernel.capability-execution")
public class CapabilityExecutionProperties {
    /** T4-MO: where proposed candidate providers arrive, as jars; one folder for every project. */
    private String directory = System.getProperty("user.home") + "/.autobuilder/capabilities";

    /** Explicit writable paths per installed provider, identified by namespace:name@version. */
    private Map<String, List<String>> writablePaths = Map.of();
}
