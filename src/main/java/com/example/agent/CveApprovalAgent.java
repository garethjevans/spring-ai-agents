package com.example.agent;

import java.util.List;

import com.example.agent.CveGraphAgent.CveReport;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;

/**
 * {@link CveGraphAgent} plus a human-in-the-loop gate before anything with side effects:
 *
 * <pre>
 *   CVE id -> locate -> assess -> [approve: run pauses] -> act
 * </pre>
 *
 * The run suspends at {@code approve} with the {@link CveReport} as payload. The reviewer resumes it with a
 * {@link Decision}; {@code act} only performs {@link BackportActions} when {@code approved} is true.
 */
public final class CveApprovalAgent {

    /** The reviewer's answer. Carries the (possibly amended) report forward to the act stage. */
    public record Decision(boolean approved, String note, CveReport report) {
    }

    public record ActionResult(boolean approved, String note, List<String> actions) {
    }

    private CveApprovalAgent() {
    }

    public static Graph<String, ActionResult> graph(BackportActions actions) {
        Node<CveReport, Decision> approve = AgentNodes.interrupt("approve", CveReport.class, Decision.class,
                report -> report); // the payload shown to the reviewer

        Node<Decision, ActionResult> act = Node.builder("act")
                .inputType(Decision.class)
                .outputType(ActionResult.class)
                .action(d -> d.approved()
                        ? new ActionResult(true, d.note(), actions.openBackports(d.report()))
                        : new ActionResult(false, d.note(), List.of()))
                .build();

        return Graph.sequence(AgentNodes.subgraph("locate", CveGraphAgent.locateGraph()))
                .then(AgentNodes.subgraph("assess", CveGraphAgent.assessGraph()))
                .then(approve)
                .then(act)
                .build();
    }

    /**
     * @param store where the paused run is saved; resuming needs it. Use an in-memory store within one process,
     *              or a file store so a run can wait for a reviewer across restarts
     */
    public static Agent<String, ActionResult> create(ChatModel chatModel, BackportActions actions,
            CheckpointStore store, Object... tools) {
        return ModelGraphAgent.builder(graph(actions), chatModel)
                .enable(new CheckpointFeature(store))
                .name("cve-approval")
                .description("Locates the fix for a CVE, assesses backports and acts after human approval")
                .instructions(CveGraphAgent.INSTRUCTIONS)
                .tools(tools)
                .build();
    }
}
