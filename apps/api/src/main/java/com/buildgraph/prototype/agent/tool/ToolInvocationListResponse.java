package com.buildgraph.prototype.agent.tool;

import java.util.List;

public record ToolInvocationListResponse(
        List<ToolInvocation> items,
        int page,
        int size,
        int total
) {
}
