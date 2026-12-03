package com.example.agent;

import java.util.List;

import com.example.agent.CveGraphAgent.CveReport;

/** The side-effecting step that only runs once a human has approved. */
public interface BackportActions {

    /** @return a description of each action taken */
    List<String> openBackports(CveReport report);

    /** Default: records what would be done but changes nothing. Swap for a real GitHub/Jira implementation. */
    static BackportActions dryRun() {
        return report -> report.backports().stream()
                .filter(b -> "BACKPORTABLE".equals(b.verdict()))
                .map(b -> "WOULD open backport PR of %s to %s (%s)".formatted(report.fixCommit(),
                        b.releaseLine(), report.repository()))
                .toList();
    }
}
