package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * A verifier measures whether a project's tree passes a check. It changes nothing in the sources it is given and
 * decides nothing: whether a failure is repaired, refuses a closure or rejects a candidate is the host's.
 * Version 5 adds which operations of a running artifact fail apart from the criteria asked.
 */
public interface VerificationCapability extends Capability<VerificationCapability.Request, VerificationCapability.Answer> {
    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("7c4d1e85-0b92-4a6f-93e1-5f8b2c7da410"), new ContractVersion("5")),
            new ContractReference(ContractId.of("d19a6b37-4e58-42c0-b7f5-08c3e6912a4d"), new ContractVersion("5")));

    /** What is asked of the tree. */
    enum Check {
        /** What the project is made of compiles; its tests are not looked at. */
        COMPILE,
        /** As {@link #COMPILE}, its tests included. */
        COMPILE_WITH_TESTS,
        /** It builds into its artifact, and an artifact meant to be started can be. */
        PACKAGE,
        /** Its packaged artifact starts and does what the specification states; one built earlier is not judged. */
        START,
        /** Its own tests run and none fails; a tree with no tests passes, and its {@link Suite} says that none was seen. */
        TESTS
    }

    /**
     * @param tree          the directory the project's files are in; build output may be written there, sources may not
     * @param cycle         the loop cycle this request belongs to, as the run's logs name it
     * @param specification what the project is to do, in its own words; empty when the check does not need it
     * @param criteria      the criteria to ask the running artifact, as the specification or the work states them
     * @param thorough      whether an answer may take minutes, as at the end of the work and not within a cycle
     */
    record Request(Check check, String tree, String cycle, String specification, List<String> criteria, boolean thorough) {
        public Request {
            criteria = criteria == null ? List.of() : List.copyOf(criteria);
        }

        public static Request packaging(String tree, String cycle) {
            return new Request(Check.PACKAGE, tree, cycle, "", List.of(), false);
        }

        public static Request compiling(String tree, String cycle, boolean withTests) {
            return new Request(withTests ? Check.COMPILE_WITH_TESTS : Check.COMPILE, tree, cycle, "", List.of(), false);
        }

        public static Request tests(String tree, String cycle) {
            return new Request(Check.TESTS, tree, cycle, "", List.of(), false);
        }
    }

    /**
     * What was seen of the tree while it was checked.
     *
     * @param serves          it started and answered everything the specification names as reachable
     * @param criteriaMet     the asked criteria seen to hold, in the words they were asked in
     * @param claimsMet       what was seen to hold, in the form the host compares claims in
     * @param criteriaRefuted the asked criteria seen not to hold; empty also when a failure is no single criterion's
     * @param askedMs         how long asking the criteria took, the start left out
     * @param suite           how the tree's tests ran
     * @param failingApart    the operations the specification names that fail, each as it writes them ("GET /loans"), when
     *                        the artifact runs, they are all that fails and no asked criterion is refuted or was kept from
     *                        being judged; empty in every other case, also when the failure is of something else
     */
    record Observed(boolean serves, List<String> criteriaMet, List<String> claimsMet, List<String> criteriaRefuted,
                    long askedMs, Suite suite, List<String> failingApart) {
        public static final Observed NOTHING = of(Suite.NOT_RUN);

        public Observed(boolean serves, List<String> criteriaMet, List<String> claimsMet, List<String> criteriaRefuted,
                        long askedMs) {
            this(serves, criteriaMet, claimsMet, criteriaRefuted, askedMs, List.of());
        }

        public Observed(boolean serves, List<String> criteriaMet, List<String> claimsMet, List<String> criteriaRefuted,
                        long askedMs, List<String> failingApart) {
            this(serves, criteriaMet, claimsMet, criteriaRefuted, askedMs, Suite.NOT_RUN, failingApart);
        }

        public static Observed of(Suite suite) {
            return new Observed(false, List.of(), List.of(), List.of(), 0, suite, List.of());
        }

        public Observed {
            criteriaMet = List.copyOf(criteriaMet);
            claimsMet = List.copyOf(claimsMet);
            criteriaRefuted = List.copyOf(criteriaRefuted);
            failingApart = List.copyOf(failingApart);
        }
    }

    /**
     * How the tree's tests ran.
     *
     * @param tests every test that ran, where the run is {@code REPORTED}; empty otherwise
     */
    record Suite(Run run, List<TestCase> tests) {
        public static final Suite NOT_RUN = new Suite(Run.NOT_RUN, List.of());

        public Suite {
            tests = List.copyOf(tests);
        }

        public enum Run {
            /** No test was started: they were not asked for, or do not build. */
            NOT_RUN,
            /** Cut off before its end; the tests that did finish are not the suite. */
            UNFINISHED,
            /** It ended and reported no single test: there is none, or the runner leaves no report. */
            UNREPORTED,
            REPORTED
        }
    }

    /**
     * One test as its runner reported it.
     *
     * @param message what a failing test said; null when it said nothing or did not fail
     * @param input   the row a failing invocation of a parameterized test ran with; null where there is none
     */
    record TestCase(String className, String method, Outcome outcome, String message, String input) {
        public enum Outcome { PASSED, FAILED, ERROR, SKIPPED }
    }

    sealed interface Answer {}

    record Passed(Observed seen) implements Answer {
        public Passed() {
            this(Observed.NOTHING);
        }
    }

    /**
     * @param reason what is wrong, in the words of the tool that found it where it has any. It says what was asked of
     *               the tree, and what that left out of what the specification writes: a failure of a simpler request
     *               reads as a failure of the stated one otherwise, and is looked for in the wrong place
     * @param files  the files the failure names, as the tool names them; empty when it names none
     * @param builds whether what the check needs of the tree was built, so that what fails is the artifact or a test
     * @param claim  which of the host's claims about the tree fails, where the verifier can tell; null otherwise
     * @param output what the failing tool printed, for a host that repairs from it: a compile check gives it, unshortened
     *               but for what the tool's runner cut; empty where the reason is all there is
     */
    record Failed(String reason, List<String> files, boolean builds, String claim, Observed seen, String output)
            implements Answer {
        public Failed {
            files = List.copyOf(files);
        }

        public Failed(String reason, List<String> files, boolean builds) {
            this(reason, files, builds, null, Observed.NOTHING);
        }

        public Failed(String reason, List<String> files, boolean builds, String claim, Observed seen) {
            this(reason, files, builds, claim, seen, "");
        }
    }

    /**
     * No answer could be had, which says nothing about the tree.
     *
     * @param cutOff whether the check was under way and stopped at its time limit
     */
    record NotMeasured(String why, boolean cutOff) implements Answer {
        public NotMeasured(String why) {
            this(why, false);
        }
    }
}
