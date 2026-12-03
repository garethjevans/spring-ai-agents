package com.example.agent;

import java.util.List;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.graph.builtins.ToolCallLoop;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.graph.Graph;

/**
 * The CVE research agent expressed as a {@link ModelGraphAgent}: two explicit stages, each a tool-call loop
 * with typed (structured) output, instead of one prompt that leaves the ordering to the model.
 *
 * <pre>
 *   CVE id --[locate]--> FixInfo --[assess]--> CveReport
 * </pre>
 */
public final class CveGraphAgent {

    /** Output of stage 1: where the bug lives and where it was fixed. */
    public record FixInfo(String repository, String fixCommit, String firstFixedRelease,
            List<String> affectedReleaseLines) {
    }

    /** Backport verdict for one release line. {@code verdict} is ALREADY_FIXED, BACKPORTABLE or NOT_BACKPORTABLE. */
    public record Backport(String releaseLine, String verdict, String reasoning) {
    }

    /** Final output of the graph. */
    public record CveReport(String cveId, String repository, String fixCommit, String firstFixedRelease,
            List<Backport> backports) {
    }

    static final String INSTRUCTIONS = """
            You are a vulnerability research agent working in two stages. Use your tools; never guess and
            say what you could not verify. Always answer with JSON only, matching the requested structure.
            """;

    static final String LOCATE_PROMPT = """
            Stage 1 of 2 - locate the fix for %s.
            Use lookupCve to find the affected project and its GitHub repository (owner/name), then use githubApi
            to find the commit that fixes it (not just the release-tagging commit) and the first release that
            contains it. List the release lines (e.g. 5.3.x) that are affected.
            """;

    static final String ASSESS_PROMPT = """
            Stage 2 of 2 - backport assessment.
            Findings so far:
              repository: %s
              fix commit: %s
              first fixed release: %s
              affected release lines: %s
            For each affected release line decide: ALREADY_FIXED (a release on that line contains the fix),
            BACKPORTABLE (not fixed; inspect the fix diff and the older branch/tag with githubApi and confirm
            the touched code exists and the patch would apply), or NOT_BACKPORTABLE. Give brief reasoning.
            Return the final report including the cveId, repository, fixCommit and firstFixedRelease.
            """;

    private CveGraphAgent() {
    }

    static Graph<String, FixInfo> locateGraph() {
        return ToolCallLoop.builder()
                .inputType(String.class, cveId -> LOCATE_PROMPT.formatted(cveId))
                .outputType(FixInfo.class)
                .build();
    }

    static Graph<FixInfo, CveReport> assessGraph() {
        return ToolCallLoop.builder()
                .inputType(FixInfo.class, f -> ASSESS_PROMPT.formatted(f.repository(), f.fixCommit(),
                        f.firstFixedRelease(), f.affectedReleaseLines()))
                .outputType(CveReport.class)
                .build();
    }

    public static Graph<String, CveReport> graph() {
        return Graph.sequence(AgentNodes.subgraph("locate", locateGraph()))
                .then(AgentNodes.subgraph("assess", assessGraph()))
                .build();
    }

    /** @param tools objects with {@code @Tool} methods, e.g. {@link CveTools} (or a stub in tests) */
    public static Agent<String, CveReport> create(ChatModel chatModel, Object... tools) {
        return ModelGraphAgent.builder(graph(), chatModel)
                .name("cve-graph")
                .description("Locates the fix for a CVE and assesses backports")
                .instructions(INSTRUCTIONS)
                .tools(tools)
                .build();
    }
}
