# spring-ai-agents

A Spring Boot / Gradle project using [Spring AI Agent](https://spring.io/blog/2026/12/03/spring-ai-agent-announcement) with an Anthropic Claude model.

Given a CVE ID, the agent:

1. looks the CVE up (OSV, falling back to NVD) and locates the affected GitHub repository,
2. checks whether a fix already exists and which release first contains it,
3. checks whether the fix was backported to older release lines and, if not, assesses whether it could be.

The report is streamed to the console using `agent.run(...)` and its event `Source`.

## Requirements

- JDK 21+
- An Anthropic API key in the `ANTHROPIC_KEY` environment variable (never commit it)
- Optional: `GITHUB_TOKEN` to avoid GitHub API rate limits

## Run

```
gradle bootRun --args="CVE-2022-22965"
```

To use the `ModelGraphAgent` version instead (two explicit stages with typed output, returns a `CveReport`):

```
gradle bootRun --args="--graph CVE-2022-22965"
```

The model is configured in `src/main/resources/application.properties` (`claude-sonnet-5-5`).

## Layout

- `Application.java` - builds the `ChatClientAgent` (system prompt + tools) and streams the run.
- `CveGraphAgent.java` - the same task as a `ModelGraphAgent`: `locate` (CVE -> `FixInfo`) then `assess` (-> `CveReport`), each a tool-call loop.
- `CveTools.java` - read-only tools: `lookupCve` (OSV/NVD) and `githubApi` (GitHub REST GET).

## Tests

```
gradle test
```

Tests run offline: `ScriptedChatModel` (from `spring-ai-agent-test`) stands in for Claude and a stub class stands in for the tools, so no API key or network is needed. They run in CI via `.github/workflows/ci.yml`.

## Behind a TLS-intercepting proxy

If you see `PKIX path building failed`, point the JVM at a truststore containing your system certificates:

```
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=$HOME/.truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12"
```

## Notes

Spring AI Agent is an experimental project (0.8.0). Backport assessments are produced by the model reading code via the GitHub API; they are not tested, so verify before relying on them.
