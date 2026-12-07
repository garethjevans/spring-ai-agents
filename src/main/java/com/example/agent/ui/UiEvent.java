package com.example.agent.ui;

/** One progress event sent to the browser. {@code type}: node_started, node_completed, text, tool, interrupted, completed, failed. */
public record UiEvent(long seq, String type, String node, String text, Object data) {
}
