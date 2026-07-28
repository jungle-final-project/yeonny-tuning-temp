package com.buildgraph.prototype.agent.tool;

import com.buildgraph.prototype.agent.chat.ConfidenceLevel;

import java.util.Map;

public record ToolResult(
        ToolStatus status,
        ConfidenceLevel confidence,
        String summary,
        Map<String, Object> details
) {
}
