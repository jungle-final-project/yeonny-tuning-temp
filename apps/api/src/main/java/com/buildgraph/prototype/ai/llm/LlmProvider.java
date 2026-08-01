package com.buildgraph.prototype.ai.llm;

public enum LlmProvider {
    OPENAI("openai");

    private final String storageValue;

    LlmProvider(String storageValue) {
        this.storageValue = storageValue;
    }

    public String storageValue() {
        return storageValue;
    }
}
