package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.investigate.LogInvestigator;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Import;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * T6-V: the propose step ({@link ProposeStep}) on a finished run's project, outside the run -- for a harness that
 * stops the run's JVM at its end and only afterwards knows the yardstick result. A small context: the model client and
 * the step's own parts, the same configuration files and profiles as a run, no web server, no database.
 *
 * <pre>java -Dloader.main=com.walpro.autobuilder.core.propose.ProposeCommand -Dautobuilder.log.root=&lt;dir&gt; \
 *      -cp autobuilder.jar org.springframework.boot.loader.launch.PropertiesLauncher &lt;project&gt; [--spring.* ...]</pre>
 *
 * <p>{@code --follow-reviews}: only follow the reviews appended since (T4-EZ), no new proposal.
 *
 * <p>Deliberately not a component, so the application's own scan never picks it up. Exit 0 when the step ran
 * (recorded drafts or "nothing to file"), 1 when it could not, 2 on wrong arguments.
 */
@Import({LlmCircuitBreaker.class, LLMClient.class, LogInvestigator.class, DraftChecker.class, TicketDrafter.class,
        com.walpro.autobuilder.core.investigate.TicketInvestigator.class, ProposeStep.class})
public class ProposeCommand {

    public static void main(String[] args) {
        if (args.length < 1 || !Files.isDirectory(Path.of(args[0]))) {
            System.err.println("usage: ProposeCommand <project directory> [--spring properties]");
            System.exit(2);
        }
        Path project = Path.of(args[0]).toAbsolutePath().normalize();
        String[] rest = Arrays.stream(args).skip(1).filter(a -> !a.equals("--follow-reviews")).toArray(String[]::new);
        boolean followOnly = Arrays.asList(args).contains("--follow-reviews");
        int code;
        try (var ctx = new SpringApplicationBuilder(ProposeCommand.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .properties("file.base-path=" + project, "autobuilder.propose.at-run-end=false")
                .run(rest)) {
            if (followOnly) {
                int n = ctx.getBean(ProposeStep.class).followReviews(project);
                System.out.println("PROPOSE: followed " + n + " review(s)");
                System.exit(0);
            }
            ProposeStep.Outcome o = ctx.getBean(ProposeStep.class).propose(project);
            System.out.println("PROPOSE: drafts=" + o.drafts() + " nothingToFile=" + o.nothingToFile()
                    + (o.note() == null ? "" : " note=" + o.note()));
            code = o.note() == null ? 0 : 1;
        } catch (RuntimeException e) {
            System.out.println("PROPOSE: failed -- " + e);
            code = 1;
        }
        System.exit(code);
    }
}
