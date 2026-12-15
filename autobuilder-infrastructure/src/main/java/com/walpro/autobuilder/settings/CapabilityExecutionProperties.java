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

    /**
     * T4-MO: providers that may write any file of the project, identified by namespace:name (every version). Unlike the
     * built-in, an answer of theirs the journal does not admit is not taken: the next provider is asked.
     */
    private List<String> wholeProject = List.of();

    /** T4-MO slice 4: the built-in's evolution with the model reasoning first. */
    private ReasoningEvolution reasoningEvolution = new ReasoningEvolution();

    @Data
    public static class ReasoningEvolution {
        /** Off: the provider is not in the application, so it is never asked, even when promoted. */
        private boolean enabled = true;
        /** The reasoning effort its evolution call asks for ("low", "medium", "high"). */
        private String effort = "medium";
    }
}
