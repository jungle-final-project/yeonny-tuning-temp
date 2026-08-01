package com.buildgraph.prototype.ai.llm;

public record AiProfileDefinition(
        AiProfile profile,
        LlmProvider provider,
        String model,
        String reasoningEffort,
        int ragTopK,
        String promptVersion,
        int maxOutputTokens,
        int recentMessageLimit,
        boolean includeEvidenceChunkText,
        boolean includeToolResultPayload,
        boolean useCompactPrompt
) {
}
