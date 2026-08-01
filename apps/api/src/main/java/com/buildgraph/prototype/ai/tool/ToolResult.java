package com.buildgraph.prototype.ai.tool;

import com.buildgraph.prototype.ai.engine_legacy.ConfidenceLevel;

import java.util.Map;

public record ToolResult(
        ToolStatus status,
        ConfidenceLevel confidence,
        String summary,
        Map<String, Object> details
) {
}
