package com.buildgraph.prototype.ai.llm;

import java.util.Map;

public record QuoteRequirementAnalysisRequest(
        String requirementId,
        String message,
        Map<String, Object> optionalInputs,
        Map<String, Object> fallbackContext
) {
}
