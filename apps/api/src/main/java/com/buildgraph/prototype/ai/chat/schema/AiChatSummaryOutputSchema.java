package com.buildgraph.prototype.ai.chat.schema;

import java.util.List;
import java.util.Map;

public class AiChatSummaryOutputSchema {
    private AiChatSummaryOutputSchema() {
    }

    public static Map<String, Object> schema() {
        return Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "summary", Map.of(
                                "type", "string"
                        )
                ),
                "required", List.of("summary")
        );
    }
}
