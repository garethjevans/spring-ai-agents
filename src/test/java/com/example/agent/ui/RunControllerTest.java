package com.example.agent.ui;

import java.time.Duration;

import com.example.agent.BackportActions;
import com.example.agent.CveApprovalAgent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static com.example.agent.Fixtures.FIX_INFO;
import static com.example.agent.Fixtures.REPORT;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RunControllerTest {

    RunService service;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        ScriptedChatModel model = new ScriptedChatModel().reply(FIX_INFO).reply(REPORT);
        service = new RunService(CveApprovalAgent.create(model, BackportActions.dryRun(), new InMemoryCheckpointStore()));
        mvc = MockMvcBuilders.standaloneSetup(new RunController(service)).build();
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private String startRun() throws Exception {
        String body = mvc.perform(post("/runs").contentType(MediaType.APPLICATION_JSON).content("{\"cveId\":\"CVE-2099-0001\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll(".*\"runId\":\"([^\"]+)\".*", "$1");
    }

    private void awaitStatus(String id, String status) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                mvc.perform(get("/runs/" + id)).andExpect(jsonPath("$.status").value(status)));
    }

    @Test
    void startPauseApproveFlow() throws Exception {
        String id = startRun();
        awaitStatus(id, "AWAITING_APPROVAL");
        mvc.perform(get("/runs/" + id)).andExpect(jsonPath("$.pendingReport.repository").value("example/lib"));

        mvc.perform(post("/runs/" + id + "/decision").contentType(MediaType.APPLICATION_JSON)
                .content("{\"approved\":true,\"note\":\"ok\",\"includeLines\":[\"1.x\"]}"))
                .andExpect(status().isAccepted());

        awaitStatus(id, "COMPLETED");
        mvc.perform(get("/runs/" + id)).andExpect(jsonPath("$.result.approved").value(true));
    }

    @Test
    void errorsMapToHttpStatuses() throws Exception {
        mvc.perform(post("/runs").contentType(MediaType.APPLICATION_JSON).content("{\"cveId\":\"nope\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/runs/missing")).andExpect(status().isNotFound());

        String id = startRun();
        // deciding while the run is still working (or already decided) is a conflict
        awaitStatus(id, "AWAITING_APPROVAL");
        String reject = "{\"approved\":false,\"note\":\"no\",\"includeLines\":[]}";
        mvc.perform(post("/runs/" + id + "/decision").contentType(MediaType.APPLICATION_JSON).content(reject))
                .andExpect(status().isAccepted());
        mvc.perform(post("/runs/" + id + "/decision").contentType(MediaType.APPLICATION_JSON).content(reject))
                .andExpect(status().isConflict());
    }
}
