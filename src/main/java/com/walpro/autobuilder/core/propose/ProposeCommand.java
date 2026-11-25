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
 * <p>{@code --follow-reviews}: only follow the reviews appended since (T4-EZ), no new proposal. With "-" as the
 * project, only the reviews of Autobuilder's own roadmap decisions (T6-X: the Observatory follows a review of one of
 * those at once, and such a decision belongs to no project).
 *
 * <p>Deliberately not a component, so the application's own scan never picks it up. Exit 0 when the step ran
 * (recorded drafts or "nothing to file"), 1 when it could not, 2 on wrong arguments.
 */
@Import({LlmCircuitBreaker.class, LLMClient.class, LogInvestigator.class, DraftChecker.class, TicketDrafter.class,
        com.walpro.autobuilder.core.investigate.TicketInvestigator.class, ProposeStep.class})
public class ProposeCommand {

    public static void main(String[] args) throws java.io.IOException {
        // T4-FJ: "-" as the project = an operator's finding with no project ({@code --finding <file> [--about <id>]})
        if (args.length < 1 || !(args[0].equals("-") || Files.isDirectory(Path.of(args[0])))) {
            System.err.println("usage: ProposeCommand <project directory | -> [--follow-reviews | --finding <file> [--about <id>]] [--spring properties]");
            System.exit(2);
        }
        Path project = args[0].equals("-") ? null : Path.of(args[0]).toAbsolutePath().normalize();
        java.util.List<String> all = Arrays.asList(args);
        String findingFile = all.contains("--finding") ? all.get(all.indexOf("--finding") + 1) : null;
        String about = all.contains("--about") ? all.get(all.indexOf("--about") + 1) : null;
        java.util.Set<String> own = new java.util.HashSet<>(java.util.List.of("--follow-reviews", "--finding", "--about"));
        java.util.List<String> restList = new java.util.ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--finding") || args[i].equals("--about")) { i++; continue; }
            if (!own.contains(args[i])) restList.add(args[i]);
        }
        String[] rest = restList.toArray(String[]::new);
        boolean followOnly = all.contains("--follow-reviews");
        if (project == null && findingFile == null && !followOnly) {
            System.err.println("ProposeCommand: '-' as the project only with --finding or --follow-reviews");
            System.exit(2);
        }
        int code;
        try (var ctx = new SpringApplicationBuilder(ProposeCommand.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .properties("file.base-path=" + (project == null ? System.getProperty("java.io.tmpdir") : project),
                        "autobuilder.propose.at-run-end=false")
                .run(rest)) {
            if (findingFile != null) {
                String text = Files.readString(Path.of(findingFile));
                var made = ctx.getBean(ProposeStep.class).fromOperator(project, text, about);
                System.out.println("PROPOSE: finding " + made.map(e -> e.kind() + " " + e.id() + " -- " + e.decision())
                        .orElse("stays a proposal (see the record)"));
                System.exit(0);
            }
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
