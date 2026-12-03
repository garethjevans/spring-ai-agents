package com.example.agent;

import java.util.ArrayList;
import java.util.List;

import com.example.agent.CveApprovalAgent.ActionResult;
import com.example.agent.CveApprovalAgent.Decision;
import com.example.agent.CveGraphAgent.CveReport;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.test.ScriptedChatModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CveApprovalAgentTest {

    /** Records invocations so tests can prove whether the side effect ran. */
    static class RecordingActions implements BackportActions {

        final List<CveReport> calls = new ArrayList<>();

        @Override
        public List<String> openBackports(CveReport report) {
            calls.add(report);
            return BackportActions.dryRun().openBackports(report);
        }
    }

    private static ScriptedChatModel model() {
        return new ScriptedChatModel().reply(CveGraphAgentTest.FIX_INFO).reply(CveGraphAgentTest.REPORT);
    }

    /** Runs until the approval gate and returns the exception carrying the run id and payload. */
    private static InteractionRequiredException runToApproval(Agent<String, ActionResult> agent) {
        return catchInteraction(() -> agent.result("CVE-2099-0001"));
    }

    private static InteractionRequiredException catchInteraction(Runnable r) {
        try {
            r.run();
        }
        catch (InteractionRequiredException ex) {
            return ex;
        }
        throw new AssertionError("expected the run to pause for approval");
    }

    @Test
    void pausesForApprovalWithoutActing() {
        RecordingActions actions = new RecordingActions();
        Agent<String, ActionResult> agent = CveApprovalAgent.create(model(), actions, new InMemoryCheckpointStore());

        InteractionRequiredException pause = runToApproval(agent);

        assertThat(pause.getPayload()).isInstanceOf(CveReport.class);
        assertThat(((CveReport) pause.getPayload()).cveId()).isEqualTo("CVE-2099-0001");
        assertThat(actions.calls).isEmpty();
    }

    @Test
    void approvalRunsTheAction() {
        RecordingActions actions = new RecordingActions();
        Agent<String, ActionResult> agent = CveApprovalAgent.create(model(), actions, new InMemoryCheckpointStore());
        InteractionRequiredException pause = runToApproval(agent);
        CveReport report = (CveReport) pause.getPayload();

        ActionResult result = agent.resumeResult(pause.getRunId(), new Decision(true, "lgtm", report)).output();

        assertThat(result.approved()).isTrue();
        assertThat(actions.calls).hasSize(1);
        assertThat(result.actions()).singleElement().asString().contains("1.x").contains("abc123");
    }

    @Test
    void rejectionSkipsTheAction() {
        RecordingActions actions = new RecordingActions();
        Agent<String, ActionResult> agent = CveApprovalAgent.create(model(), actions, new InMemoryCheckpointStore());
        InteractionRequiredException pause = runToApproval(agent);
        CveReport report = (CveReport) pause.getPayload();

        ActionResult result = agent.resumeResult(pause.getRunId(), new Decision(false, "wrong repo", report)).output();

        assertThat(result.approved()).isFalse();
        assertThat(result.note()).isEqualTo("wrong repo");
        assertThat(result.actions()).isEmpty();
        assertThat(actions.calls).isEmpty();
    }

    @Test
    void reviewerCanAmendTheReport() {
        RecordingActions actions = new RecordingActions();
        Agent<String, ActionResult> agent = CveApprovalAgent.create(model(), actions, new InMemoryCheckpointStore());
        InteractionRequiredException pause = runToApproval(agent);
        CveReport original = (CveReport) pause.getPayload();
        CveReport amended = new CveReport(original.cveId(), original.repository(), original.fixCommit(),
                original.firstFixedRelease(), List.of());   // reviewer drops every backport

        ActionResult result = agent.resumeResult(pause.getRunId(), new Decision(true, "none needed", amended)).output();

        assertThat(result.actions()).isEmpty();
        assertThat(actions.calls).containsExactly(amended);
    }

    @Test
    void pausedRunSurvivesARestart(@TempDir Path dir) {
        // first "process": run until the approval gate, then throw the agent away
        ScriptedChatModel firstModel = model();
        RecordingActions actions = new RecordingActions();
        InteractionRequiredException pause = runToApproval(
                CveApprovalAgent.create(firstModel, actions, new FileCheckpointStore(dir.toFile())));
        CveReport report = (CveReport) pause.getPayload();

        // second "process": a brand-new agent and model (nothing scripted), same checkpoint directory
        ScriptedChatModel secondModel = new ScriptedChatModel();
        Agent<String, ActionResult> restarted = CveApprovalAgent.create(secondModel, actions,
                new FileCheckpointStore(dir.toFile()));
        ActionResult result = restarted.resumeResult(pause.getRunId(), new Decision(true, "ok", report)).output();

        assertThat(result.actions()).isNotEmpty();
        assertThat(secondModel.getPrompts()).as("earlier stages must not be re-run").isEmpty();
    }

    @Test
    void dryRunOnlyProposesBackportableLines() {
        CveReport report = new CveReport("CVE-2099-0001", "example/lib", "abc123", "2.0.1", List.of(
                new CveGraphAgent.Backport("2.x", "ALREADY_FIXED", ""),
                new CveGraphAgent.Backport("1.x", "BACKPORTABLE", ""),
                new CveGraphAgent.Backport("0.x", "NOT_BACKPORTABLE", "")));

        assertThat(BackportActions.dryRun().openBackports(report)).singleElement().asString().contains("1.x");
    }
}
