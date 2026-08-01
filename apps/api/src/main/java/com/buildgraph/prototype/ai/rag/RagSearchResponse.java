package com.buildgraph.prototype.ai.rag;

import java.util.List;

public record RagSearchResponse(
        List<RagEvidence> items,
        int page,
        int size,
        int total
) {
}
