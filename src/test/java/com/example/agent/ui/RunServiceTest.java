package com.example.agent.ui;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.example.agent.BackportActions;
import com.example.agent.CveApprovalAgent;
import com.example.agent.CveGraphAgent.CveReport;
import com.example.agent.ui.RunService.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.test.ScriptedChatModel;

import static com.example.agent.Fixtures.FIX_INFO;
import static com.example.agent.Fixtures.REPORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class RunServiceTest {

    final List<CveReport> acted = new CopyOnWriteArrayList<>();
    RunService service;

    RunService newService() {
        BackportActions recording = report -> {
            acted.add(report);
            return BackportActions.dryRun().openBackports(report);
        };
        ScriptedChatModel model = new ScriptedChatModel().reply(FIX_INFO).reply(REPORT);
        service = new RunService(CveApprovalAgent.create(model, recording, new InMemoryCheckpointStore()));
        return service;
    }

    @AfterEach
    void close() {
        if (service != null) {
            service.close();
        }
    }

    private void awaitStatus(String id, Status status) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(service.view(id).status()).isEqualTo(status));
    }

    @Test
    void runPausesForApprovalAndShowsProgress() {
        String id = newService().start("CVE-2099-0001");

        awaitStatus(id, Status.AWAITING_APPROVAL);

        RunView view = service.view(id);
        assertThat(view.pendingReport().repository()).isEqualTo("example/lib");
        assertThat(view.events()).extracting(UiEvent::type).contains("node_started", "node_completed", "interrupted");
        assertThat(view.events().stream().filter(e -> e.type().equals("node_started")).map(UiEvent::node))
                .containsSubsequence("locate", "assess");
        assertThat(acted).as("nothing happens before approval").isEmpty();
    }

    @Test
    void approvalCompletesTheRunWithOnlyTheKeptLines() {
        String id = newService().start("CVE-2099-0001");
        awaitStatus(id, Status.AWAITING_APPROVAL);

        service.decide(id, true, "ok", List.of("1.x"));

        awaitStatus(id, Status.COMPLETED);
        RunView view = service.view(id);
        assertThat(view.result().approved()).isTrue();
        assertThat(view.result().actions()).singleElement().asString().contains("1.x");
        assertThat(acted).singleElement().satisfies(r -> {
            assertThat(r.backports()).extracting(b -> b.releaseLine()).containsExactly("1.x");
            assertThat(r.fixCommit()).isEqualTo("abc123");   // the browser cannot change this
        });
        assertThat(view.events()).extracting(UiEvent::type).contains("decision", "completed");
    }

    @Test
    void rejectionCompletesWithoutActing() {
        String id = newService().start("CVE-2099-0001");
        awaitStatus(id, Status.AWAITING_APPROVAL);

        service.decide(id, false, "wrong repo", List.of("1.x", "2.x"));

        awaitStatus(id, Status.COMPLETED);
        assertThat(service.view(id).result().approved()).isFalse();
        assertThat(acted).isEmpty();
    }

    @Test
    void cannotDecideTwiceOrBeforeThePause() {
        String id = newService().start("CVE-2099-0001");
        awaitStatus(id, Status.AWAITING_APPROVAL);
        service.decide(id, false, "no", List.of());

        assertThatThrownBy(() -> service.decide(id, true, "again", List.of("1.x")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void lateSubscriberGetsHistoryThenLiveEvents() {
        String id = newService().start("CVE-2099-0001");
        awaitStatus(id, Status.AWAITING_APPROVAL);

        List<String> types = new ArrayList<>();
        Runnable unsubscribe = service.subscribe(id, e -> { synchronized (types) { types.add(e.type()); } });
        assertThat(types).contains("interrupted");               // replayed

        service.decide(id, true, "ok", List.of("1.x"));
        awaitStatus(id, Status.COMPLETED);
        assertThat(types).contains("decision", "completed");     // live
        unsubscribe.run();
    }

    @Test
    void rejectsInvalidCveIdsAndUnknownRuns() {
        newService();
        assertThatThrownBy(() -> service.start("nope")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.view("missing")).isInstanceOf(java.util.NoSuchElementException.class);
    }
}
