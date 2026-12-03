# spring-ai-agents

Simple Spring Boot / Gradle project using [Spring AI Agent](https://spring.io/blog/2026/12/03/spring-ai-agent-announcement) with an Anthropic Claude model.

The Anthropic API key is read from the `ANTHROPIC_KEY` environment variable (never commit it).

```
gradle bootRun --args="your question"
```
