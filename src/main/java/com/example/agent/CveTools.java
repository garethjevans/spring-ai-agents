package com.example.agent;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** Read-only tools the CVE agent uses to research a vulnerability. */
public class CveTools {

    public static final Pattern CVE_ID = Pattern.compile("CVE-\\d{4}-\\d{4,}");
    private static final int MAX_CHARS = 30_000;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Tool(description = "Look up a CVE in the OSV database (https://osv.dev). Returns JSON with the summary, "
            + "affected packages and version ranges, fixed versions and reference URLs (often fix commits/PRs).")
    public String lookupCve(@ToolParam(description = "CVE id, e.g. CVE-2024-12345") String cveId) {
        if (!CVE_ID.matcher(cveId).matches()) {
            return "Invalid CVE id: " + cveId;
        }
        String osv = get("https://api.osv.dev/v1/vulns/" + cveId, null);
        if (!osv.startsWith("HTTP 404")) {
            return osv;
        }
        // OSV doesn't know every CVE; fall back to NVD.
        return get("https://services.nvd.nist.gov/rest/json/cves/2.0?cveId=" + cveId, null);
    }

    @Tool(description = "Perform a read-only GET against the GitHub REST API. Useful paths: "
            + "repos/{owner}/{repo}, repos/{owner}/{repo}/tags, repos/{owner}/{repo}/releases, "
            + "repos/{owner}/{repo}/branches, repos/{owner}/{repo}/commits/{sha}, "
            + "repos/{owner}/{repo}/compare/{base}...{head}, repos/{owner}/{repo}/pulls/{n}, "
            + "search/commits?q=..., search/issues?q=..., repos/{owner}/{repo}/contents/{path}?ref={ref}. "
            + "Output is truncated.")
    public String githubApi(@ToolParam(description = "API path without host, e.g. repos/spring-projects/spring-framework/tags") String path) {
        if (path.contains("..") && !path.contains("...") || path.startsWith("http")) {
            return "Path must be a relative GitHub API path";
        }
        String token = System.getenv("GITHUB_TOKEN");
        return get("https://api.github.com/" + path.replaceFirst("^/", ""), token);
    }

    private String get(String url, String bearer) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Accept", "application/vnd.github+json").header("User-Agent", "spring-ai-agents-cve-demo");
        if (bearer != null && !bearer.isBlank()) {
            req.header("Authorization", "Bearer " + bearer);
        }
        try {
            HttpResponse<String> res = http.send(req.GET().build(), HttpResponse.BodyHandlers.ofString());
            String body = res.body();
            if (body.length() > MAX_CHARS) {
                body = body.substring(0, MAX_CHARS) + "\n...[truncated]";
            }
            return res.statusCode() / 100 == 2 ? body : "HTTP " + res.statusCode() + ": " + body;
        }
        catch (IOException ex) {
            return "Request failed: " + ex.getMessage();
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "Interrupted";
        }
    }
}
