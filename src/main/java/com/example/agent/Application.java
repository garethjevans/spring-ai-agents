package com.example.agent;

import io.spring.streamsource.Source;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import com.example.agent.CveApprovalAgent.ActionResult;
import com.example.agent.CveApprovalAgent.Decision;
import com.example.agent.CveGraphAgent.CveReport;
import java.util.Scanner;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {

    private static final String INSTRUCTIONS = """
            You are a vulnerability research agent. Given a CVE id, do the following using your tools:
            1. Look up the CVE (lookupCve) and identify the affected project and its GitHub repository
               (from OSV package/ranges or reference URLs). If it is not a GitHub project, say so and stop.
            2. Determine whether a fix already exists: look for fix commits/PRs in the references, and
               confirm via githubApi (commit, PR, tags/releases) which release first contains the fix.
            3. Determine which older release lines are affected and whether the fix was already backported
               (e.g. released in older maintenance branches/tags). If not, assess whether the fix could be
               backported: inspect the fix diff, check if the touched files/code exist on the older
               branches (compare/contents), and note risks such as API or dependency differences.
            Be efficient with tool calls and never guess; say what you could not verify.
            Finish with a short report with sections: Repository, Fix status, Affected versions,
            Backport assessment (per release line: already fixed / backportable / not backportable, with reasons).
            """;

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Bean
    Agent<String, String> cveAgent(ChatModel chatModel) {
        ChatClient client = ChatClient.builder(chatModel)
                .defaultSystem(INSTRUCTIONS)
                .defaultTools(new CveTools())
                .build();
        return ChatClientAgent.of(client);
    }

    @Bean
    Agent<String, CveReport> cveGraphAgent(ChatModel chatModel) {
        return CveGraphAgent.create(chatModel, new CveTools());
    }

    /** In-memory by default; set cve.checkpoint-dir to persist paused runs (the UI profile does). */
    @Bean
    CheckpointStore checkpointStore(@Value("${cve.checkpoint-dir:}") String dir) {
        return dir.isBlank() ? new InMemoryCheckpointStore() : new FileCheckpointStore(new java.io.File(dir));
    }

    @Bean
    Agent<String, ActionResult> cveApprovalAgent(ChatModel chatModel, CheckpointStore store) {
        // dry-run actions: swap in a real BackportActions once you want this to write to GitHub/Jira
        return CveApprovalAgent.create(chatModel, BackportActions.dryRun(), store, new CveTools());
    }

    @Bean
    @Profile("!ui")
    CommandLineRunner run(Agent<String, String> cveAgent, Agent<String, CveReport> cveGraphAgent,
            Agent<String, ActionResult> cveApprovalAgent) {
        return args -> {
            boolean graph = args.length == 2 && args[0].equals("--graph");
            boolean approve = args.length == 2 && args[0].equals("--approve");
            String cve = args.length > 0 ? args[args.length - 1] : "";
            if (!(args.length == 1 || graph || approve) || !CveTools.CVE_ID.matcher(cve).matches()) {
                System.err.println("Usage: bootRun --args=\"[--graph|--approve] CVE-YYYY-NNNN\"");
                return;
            }
            if (approve) {
                // human in the loop: the run pauses at the approval node, then resumes with the reviewer's answer
                try {
                    System.out.println(cveApprovalAgent.result(cve).output());
                }
                catch (InteractionRequiredException pause) {
                    CveReport report = (CveReport) pause.getPayload();
                    System.out.println(report);
                    System.out.print("\nProceed with backport actions? [y/N] ");
                    Scanner in = new Scanner(System.in);
                    boolean yes = in.hasNextLine() && in.nextLine().trim().equalsIgnoreCase("y");
                    Decision decision = new Decision(yes, yes ? "approved at the console" : "rejected at the console",
                            report);
                    System.out.println(cveApprovalAgent.resumeResult(pause.getRunId(), decision).output());
                }
                return;
            }
            if (graph) {
                // ModelGraphAgent: typed result from a two-stage graph
                System.out.println(cveGraphAgent.result(cve).output());
                return;
            }
            // agent.run(...) returns immediately; events are streamed as the model produces them
            try (AgentRun<String> run = cveAgent.run("Analyse " + cve)) {
                Source<AgentEvent> events = run.events();
                while (events.receiveNext()) {
                    if (events.next() instanceof ModelFrameEvent(var path, TextDelta(var text))) {
                        System.out.print(text);
                        System.out.flush();
                    }
                }
                System.out.println();
            }
        };
    }
}
