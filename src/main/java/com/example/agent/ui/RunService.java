package com.example.agent.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.example.agent.CveApprovalAgent.ActionResult;
import com.example.agent.CveApprovalAgent.Decision;
import com.example.agent.CveGraphAgent.Backport;
import com.example.agent.CveGraphAgent.CveReport;
import com.example.agent.CveTools;
import io.spring.streamsource.Source;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunEvent.RunCompletedEvent;
import org.springframework.ai.agent.RunEvent.RunFailedEvent;
import org.springframework.ai.agent.RunEvent.RunInterruptedEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.graph.NodeEvent.NodeCompletedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.agent.tools.ToolEvent.ToolCallStartedEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Runs the approval agent in the background and keeps each run's event history so any number of browsers can
 * (re)connect, replay what happened and follow live. A run waiting for approval is just a stored state plus the
 * agent's checkpoint; nothing is blocked.
 */
@Service
@Profile("ui")
public class RunService implements AutoCloseable {

    public enum Status { RUNNING, AWAITING_APPROVAL, COMPLETED, FAILED }

    /** Only these top-level graph nodes are shown as stages; inner tool-loop nodes are noise. */
    static final Set<String> STAGES = Set.of("locate", "assess", "approve", "act");

    private static final class RunState {
        final String cveId;
        final RunIdentification id;
        Status status = Status.RUNNING;
        CveReport pending;
        ActionResult result;
        String error;
        final List<UiEvent> events = new ArrayList<>();
        final List<Consumer<UiEvent>> listeners = new ArrayList<>();

        RunState(String cveId, RunIdentification id) {
            this.cveId = cveId;
            this.id = id;
        }

        synchronized UiEvent emit(String type, String node, String text, Object data) {
            UiEvent e = new UiEvent(events.size(), type, node, text, data);
            events.add(e);
            listeners.forEach(l -> l.accept(e));
            return e;
        }
    }

    private final Agent<String, ActionResult> agent;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, RunState> runs = new ConcurrentHashMap<>();

    public RunService(Agent<String, ActionResult> cveApprovalAgent) {
        this.agent = cveApprovalAgent;
    }

    /** @return the run id */
    public String start(String cveId) {
        if (cveId == null || !CveTools.CVE_ID.matcher(cveId).matches()) {
            throw new IllegalArgumentException("Invalid CVE id");
        }
        AgentRun<ActionResult> run = agent.run(cveId);
        RunState state = new RunState(cveId, run.getRunId());
        runs.put(state.id.runId(), state);
        pump(state, run);
        return state.id.runId();
    }

    public RunView view(String runId) {
        RunState s = require(runId);
        synchronized (s) {
            return new RunView(runId, s.cveId, s.status, s.pending, s.result, s.error, List.copyOf(s.events));
        }
    }

    /**
     * Resume a run that is waiting for approval.
     *
     * @param includeLines release lines the reviewer kept; the report is rebuilt server-side from the stored one,
     *                     so the browser can drop lines but cannot change the repository or fix commit
     */
    public void decide(String runId, boolean approved, String note, List<String> includeLines) {
        RunState s = require(runId);
        CveReport report;
        synchronized (s) {
            if (s.status != Status.AWAITING_APPROVAL) {
                throw new IllegalStateException("Run is not awaiting approval: " + s.status);
            }
            report = s.pending;
            s.status = Status.RUNNING;
            s.pending = null;
        }
        List<String> keep = includeLines == null ? List.of() : includeLines;
        List<Backport> kept = report.backports().stream().filter(b -> keep.contains(b.releaseLine())).toList();
        CveReport amended = new CveReport(report.cveId(), report.repository(), report.fixCommit(),
                report.firstFixedRelease(), kept);
        s.emit("decision", null, (approved ? "Approved" : "Rejected") + (note == null || note.isBlank() ? "" : ": " + note),
                null);
        pump(s, agent.resumeRun(s.id, new Decision(approved, note, amended)));
    }

    /** Replays history to the listener, then delivers live events. @return unsubscribe */
    public Runnable subscribe(String runId, Consumer<UiEvent> listener) {
        RunState s = require(runId);
        synchronized (s) {
            s.events.forEach(listener);
            s.listeners.add(listener);
        }
        return () -> {
            synchronized (s) {
                s.listeners.remove(listener);
            }
        };
    }

    private RunState require(String runId) {
        RunState s = runs.get(runId);
        if (s == null) {
            throw new java.util.NoSuchElementException("Unknown run " + runId);
        }
        return s;
    }

    private void pump(RunState s, AgentRun<ActionResult> run) {
        executor.submit(() -> {
            String node = null;
            try (run; Source<AgentEvent> events = run.events()) {
                while (events.receiveNext()) {
                    switch (events.next()) {
                        case NodeStartedEvent n when STAGES.contains(n.node()) -> {
                            node = n.node();
                            s.emit("node_started", node, null, null);
                        }
                        case NodeCompletedEvent n when STAGES.contains(n.node()) ->
                            s.emit("node_completed", n.node(), null, null);
                        case ToolCallStartedEvent t -> s.emit("tool", node, t.name() + " " + t.arguments(), null);
                        case ModelFrameEvent(var path, TextDelta(var text)) -> s.emit("text", node, text, null);
                        case RunInterruptedEvent i -> {
                            synchronized (s) {
                                s.pending = (CveReport) i.payload();
                                s.status = Status.AWAITING_APPROVAL;
                            }
                            s.emit("interrupted", "approve", null, s.pending);
                        }
                        case RunCompletedEvent c -> {
                            synchronized (s) {
                                s.result = (ActionResult) c.output();
                                s.status = Status.COMPLETED;
                            }
                            s.emit("completed", "act", null, s.result);
                        }
                        case RunFailedEvent f -> fail(s, String.valueOf(f.error().getMessage()));
                        default -> { }
                    }
                }
                synchronized (s) {
                    if (s.status == Status.RUNNING) {
                        fail(s, "Run ended unexpectedly");
                    }
                }
            }
            catch (Exception ex) {
                fail(s, ex.toString());
            }
        });
    }

    private void fail(RunState s, String message) {
        synchronized (s) {
            s.status = Status.FAILED;
            s.error = message;
        }
        s.emit("failed", null, message, null);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
