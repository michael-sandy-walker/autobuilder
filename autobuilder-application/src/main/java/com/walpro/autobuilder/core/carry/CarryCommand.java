package com.walpro.autobuilder.core.carry;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * T4-FG: the steps of a carry-through that need Autobuilder's own code, outside any run, started by
 * {@code scripts/carry_ticket.sh}. A small context like {@code ProposeCommand}'s: the model client and the step's parts,
 * the run's configuration files and profiles, no web server, no database.
 *
 * <pre>java -Dloader.main=com.walpro.autobuilder.core.carry.CarryCommand -cp autobuilder.jar \
 *      org.springframework.boot.loader.launch.PropertiesLauncher select &lt;repo&gt; &lt;rev&gt; &lt;attempt&gt; &lt;attempt dir&gt; \
 *      [--rule T4-FG] [--spring.* ...]</pre>
 *
 * <p>{@code conclude}: rules 4-6 -- decide from {@code evidence.json} ({@code scripts/carry_conclude.py}), append the
 * outcome to the ticket, record it. No model and no Spring context.
 *
 * <p>{@code select}: rule 1 and 3 -- choose, record, append, write {@code selection.json}. Exit 0 when a selection that
 * holds was recorded, 1 when none held (also recorded), 2 on wrong arguments.
 *
 * <p>Deliberately not a component, so the application's own scan never picks it up.
 */
@Import({LlmCircuitBreaker.class, LLMClient.class, TicketSelector.class})
public class CarryCommand {

    static final String ROADMAP = ".claude-memory/roadmap.md";

    public static void main(String[] args) {
        List<String> own = new ArrayList<>();
        List<String> spring = new ArrayList<>();
        String rule = "T4-FG";
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--rule") && i + 1 < args.length) rule = args[++i];
            else if (args[i].startsWith("--")) spring.add(args[i]);
            else own.add(args[i]);
        }
        if (own.size() == 3 && own.get(0).equals("conclude")) {
            // rules 4-6 need no model: the evidence decides, so no context is started.
            Path repo = Path.of(own.get(1)).toAbsolutePath().normalize();
            try {
                String id = CarryConclusion.conclude(repo, repo.resolve(ROADMAP), Path.of(own.get(2)));
                System.out.println("CARRY-CONCLUDE: decision=" + id);
                System.exit(0);
            } catch (RuntimeException e) {
                System.out.println("CARRY-CONCLUDE: failed -- " + e);
                System.exit(1);
            }
        }
        if (own.size() != 5 || !own.get(0).equals("select")) {
            System.err.println("usage: CarryCommand select <repo> <rev> <attempt> <attempt dir> [--rule <id>]\n"
                    + "       CarryCommand conclude <repo> <attempt dir>");
            System.exit(2);
        }
        Path repo = Path.of(own.get(1)).toAbsolutePath().normalize();
        int code;
        try (var ctx = new SpringApplicationBuilder(CarryCommand.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run(spring.toArray(String[]::new))) {
            PinnedRevision pinned = PinnedRevision.of(repo, own.get(2));
            TicketSelector.Selection s = ctx.getBean(TicketSelector.class).select(pinned, ROADMAP, rule);
            String id = CarrySelection.record(s, pinned, repo.resolve(ROADMAP), rule, own.get(3), Path.of(own.get(4)));
            System.out.println("CARRY-SELECT: decision=" + id + " ticket=" + s.ticket() + " valid=" + s.valid()
                    + " pinned=" + pinned.shortCommit()
                    + (s.objections().isEmpty() ? "" : " objections=" + s.objections()));
            code = s.valid() ? 0 : 1;
        } catch (RuntimeException e) {
            System.out.println("CARRY-SELECT: failed -- " + e);
            code = 1;
        }
        System.exit(code);
    }
}
