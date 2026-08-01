package com.buildgraph.prototype.ai.llm;

public record LlmResponseResult(
        String text,
        LlmProvider provider,
        String model,
        String reasoningEffort,
        long latencyMs,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Integer reasoningTokens
) {
}
