package com.buildgraph.prototype.ai.tool;

import java.util.List;

public record ToolInvocationListResponse(
        List<ToolInvocation> items,
        int page,
        int size,
        int total
) {
}
