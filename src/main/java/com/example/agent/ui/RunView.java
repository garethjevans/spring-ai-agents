package com.example.agent.ui;

import java.util.List;

import com.example.agent.CveApprovalAgent.ActionResult;
import com.example.agent.CveGraphAgent.CveReport;

/** Snapshot of a run, enough to rebuild the page after a refresh. */
public record RunView(String runId, String cveId, RunService.Status status, CveReport pendingReport,
        ActionResult result, String error, List<UiEvent> events) {
}
