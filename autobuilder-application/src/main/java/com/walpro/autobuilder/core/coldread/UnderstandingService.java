package com.walpro.autobuilder.core.coldread;

import com.walpro.autobuilder.core.service.ProjectLifecycle;
import com.walpro.autobuilder.core.services.ProjectServices;
import com.walpro.autobuilder.core.services.ServiceProposal;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What a project the loop did not build is, what it can be shown to do, and which services it needs to run.
 *
 * <p>Owns nothing: the job under way is {@link ReverseEngineeringJob}'s, the recorded answer about services
 * {@link ProjectServices}'. Reads the project's files. Commands both, in the order they depend on each other: an answer
 * about services lets a waiting job go on, and a confirmed seed releases the loop.
 */
@Service
@RequiredArgsConstructor
public class UnderstandingService {

    private final ColdReadService coldReadService;
    private final ColdReadVerification coldReadVerification;
    private final ReverseEngineeringService reverseEngineeringService;
    private final ReverseEngineeringJob job;
    private final ProjectServices projectServices;
    private final ProjectLifecycle lifecycle;

    // The target directory: its bootstrap/, output/, meta/ and logs/ (see the functional documentation).
    @Value("${file.base-path}")
    private String fileBasePath;

    /**
     * What is in this project's tree, as text.
     *
     * @param runTests also build it and run its own tests, in a copy: minutes of work, and it may reach for the network,
     *                 which is not something to do because somebody asked what a directory holds
     */
    public String coldRead(boolean runTests) {
        Path root = Path.of(fileBasePath, "output").toAbsolutePath().normalize();
        var verification = runTests ? coldReadVerification.verify(root) : null;
        return ColdReadReport.render(coldReadService.read(root), verification);
    }

    /** What the tree in {@code dir} can be shown to do; {@code work} null: worked on under this project's meta folder. */
    public ReverseEngineeringService.Account reverseEngineer(Path dir, Path work) throws IOException {
        return reverseEngineeringService.reverseEngineer(dir,
                work != null ? work : Path.of(fileBasePath, "meta", "reverse-engineering"));
    }

    /** Reverse engineering of this run's own project, as a job; false when one is already running. */
    public boolean startReverseEngineering() {
        return job.start();
    }

    public ReverseEngineeringJob.State reverseEngineeringState() {
        return job.state();
    }

    /** The seed the operator confirmed, made into the project's goals; the waiting loop is released once they exist. */
    public ReverseEngineeringConfirmation.Made confirm(String seed) throws IOException {
        return job.confirm(seed, lifecycle::goalProvided);
    }

    /** What was said about this project's services, if anything. */
    public Optional<ProjectServices.Decision> recordedServices() {
        return projectServices.recorded();
    }

    /** Forgets the answer; nothing is started any more. */
    public void withdrawServices() {
        projectServices.withdraw();
    }

    /** Recorded as not to be started; whether to reverse-engineer without them is left to the operator. */
    public void declineServices(List<ServiceProposal> services) {
        projectServices.record(new ProjectServices.Decision(false, services, Instant.now()));
        job.servicesAnswered();
    }

    /** Recorded as to be started; a job that waited for the answer starts again at once. */
    public void acceptServices(List<ServiceProposal> services) {
        projectServices.record(new ProjectServices.Decision(true, services, Instant.now()));
        if ("needs-services".equals(job.state().phase())) {
            job.servicesAnswered();
            job.start();
        }
    }
}
