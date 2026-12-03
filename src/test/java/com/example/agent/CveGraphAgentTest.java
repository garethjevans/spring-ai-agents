package com.example.agent;

import java.util.ArrayList;
import java.util.List;

import com.example.agent.CveGraphAgent.CveReport;
import org.junit.jupiter.api.Test;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the graph against a scripted model and stub tools: no network, no API key. */
class CveGraphAgentTest {

    static final String FIX_INFO = """
            {"repository":"example/lib","fixCommit":"abc123","firstFixedRelease":"2.0.1",
             "affectedReleaseLines":["1.x","2.x"]}""";

    static final String REPORT = """
            {"cveId":"CVE-2099-0001","repository":"example/lib","fixCommit":"abc123","firstFixedRelease":"2.0.1",
             "backports":[
               {"releaseLine":"2.x","verdict":"ALREADY_FIXED","reasoning":"2.0.1 contains the fix"},
               {"releaseLine":"1.x","verdict":"BACKPORTABLE","reasoning":"same code, patch applies"}]}""";

    /** Same tool names as {@link CveTools}, but canned and recording their calls. */
    static class StubTools {

        final List<String> calls = new ArrayList<>();

        @Tool(description = "Look up a CVE")
        public String lookupCve(@ToolParam(description = "CVE id") String cveId) {
            calls.add("lookupCve:" + cveId);
            return "{\"id\":\"" + cveId + "\",\"affected\":[{\"repo\":\"https://github.com/example/lib\"}]}";
        }

        @Tool(description = "GitHub API GET")
        public String githubApi(@ToolParam(description = "path") String path) {
            calls.add("githubApi:" + path);
            return "{}";
        }
    }

    @Test
    void runsBothStagesAndReturnsTypedReport() {
        ScriptedChatModel model = new ScriptedChatModel()
                .replyWithToolCall("lookupCve", "{\"cveId\":\"CVE-2099-0001\"}")  // stage 1: tool call
                .reply(FIX_INFO)                                                    // stage 1: structured answer
                .reply(REPORT);                                                     // stage 2: structured answer
        StubTools tools = new StubTools();

        Agent<String, CveReport> agent = CveGraphAgent.create(model, tools);
        CveReport report = agent.result("CVE-2099-0001").output();

        assertThat(report.cveId()).isEqualTo("CVE-2099-0001");
        assertThat(report.repository()).isEqualTo("example/lib");
        assertThat(report.firstFixedRelease()).isEqualTo("2.0.1");
        assertThat(report.backports()).extracting(CveGraphAgent.Backport::verdict)
                .containsExactly("ALREADY_FIXED", "BACKPORTABLE");
        assertThat(tools.calls).containsExactly("lookupCve:CVE-2099-0001");
    }

    @Test
    void stageTwoReceivesStageOneFindings() {
        ScriptedChatModel model = new ScriptedChatModel().reply(FIX_INFO).reply(REPORT);

        CveGraphAgent.create(model, new StubTools()).result("CVE-2099-0001");

        List<String> prompts = model.getPrompts().stream().map(p -> p.getContents()).toList();
        assertThat(prompts).hasSize(2);
        assertThat(prompts.get(0)).contains("Stage 1 of 2").contains("CVE-2099-0001");
        assertThat(prompts.get(1)).contains("Stage 2 of 2").contains("example/lib").contains("abc123")
                .contains("2.0.1").contains("1.x");
    }

    @Test
    void graphBuilds() {
        assertThat(CveGraphAgent.graph().getNodes()).isNotEmpty();
    }
}
