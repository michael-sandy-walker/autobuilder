package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the tests a change is held to, from the wording of a requirement and before the change is made: first the
 * claims a requirement makes, then a test for one claim. Whether a test is accepted is the host's to find out.
 */
public interface TestWritingCapability extends Capability<TestWritingCapability.Request, TestWritingCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("cdd7d12b-9651-4524-99f3-f47fdb205e28"), new ContractVersion("1")),
            new ContractReference(ContractId.of("b869fc9c-4939-4ef7-98dd-d83b37a5b62c"), new ContractVersion("1")));

    /**
     * @param specification what the project is asked for
     * @param declarations  the sources without their bodies, by path: how the code is called, never what it does
     * @param tests         the tests the project has, by path
     */
    record Material(String specification, Map<String, String> declarations, Map<String, String> tests) {
        public Material {
            declarations = Collections.unmodifiableMap(new LinkedHashMap<>(declarations));
            tests = Collections.unmodifiableMap(new LinkedHashMap<>(tests));
        }
    }

    sealed interface Request {
        /** The loop cycle or the work this request belongs to, as the run's logs name it. */
        String cycle();
    }

    /** Which claims does {@code requirement} make that a test can check? */
    record Claims(String requirement, Material material, String cycle) implements Request {}

    /**
     * A test for one claim.
     *
     * @param requirement the requirement the claim is taken from
     * @param name        what the test's class, or its file without the ending, has to be called
     * @param earlier     an earlier test of this claim that did not pass; null at first
     */
    record Write(Claim claim, String requirement, Material material, String name, Earlier earlier, String cycle)
            implements Request {}

    /**
     * @param report what the build said about the test on an implementation that may itself be wrong; empty when nothing
     */
    record Earlier(String path, String content, String report) {}

    /** Where the expected outcome of a claim comes from. */
    enum Source {
        /** The requirement or the specification gives it. */
        STATED,
        /** A fact about the language runtime or its library, which a test computes from the runtime. */
        ENVIRONMENT
    }

    /**
     * One situation and one expected outcome.
     *
     * @param words the words that give the outcome
     */
    record Claim(String text, Source source, String words) {}

    sealed interface Answer {}

    /** The claims whose outcome the wording or the runtime fixes; empty when a test can check none. */
    record Found(List<Claim> claims) implements Answer {
        public Found {
            claims = List.copyOf(claims);
        }
    }

    /** @param path where the test goes, from the project's root */
    record Written(String path, String content) implements Answer {}

    /** No answer that can be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
