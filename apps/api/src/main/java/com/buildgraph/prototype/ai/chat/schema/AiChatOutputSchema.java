package com.buildgraph.prototype.ai.chat.schema;

import java.util.List;
import java.util.Map;

import com.buildgraph.prototype.common.MockData;

public final class AiChatOutputSchema {

    private AiChatOutputSchema() {
    }

    public static Map<String, Object> schema() {
        return MockData.map(
                "type", "object",
                "additionalProperties", false,
                "properties", MockData.map(
                        "conversationMode", MockData.map("type", "boolean"),
                        "replyMessage", MockData.map("type", "string"),
                        "action", actionSchema(),
                        "contextPatch", contextPatchSchema()
                ),
                "required", List.of(
                        "conversationMode",
                        "replyMessage",
                        "action",
                        "contextPatch"
                )
        );
    }

    private static Map<String, Object> actionSchema() {
        return MockData.map(
                "type", List.of("object", "null"),
                "additionalProperties", false,
                "properties", MockData.map(
                        "type", actionTypeSchema(),
                        "selectedCategory", categorySchema()
                ),
                "required", List.of(
                        "type",
                        "selectedCategory"
                )
        );
    }

    private static Map<String, Object> actionTypeSchema() {
        return MockData.map(
                "type", "string",
                "enum", List.of(
                        "FULL_BUILD_RECOMMEND",
                        "PART_RECOMMEND",
                        "BUILD_MODIFY"
                )
        );
    }

    private static Map<String, Object> categorySchema() {
        return MockData.map(
                "type", List.of("string", "null"),
                "enum", java.util.Arrays.asList(
                        "CPU", "MOTHERBOARD", "RAM", "GPU",
                        "STORAGE", "PSU", "CASE", "COOLER",
                        null
                )
        );
    }

    private static Map<String, Object> constraintsSchema() {
        return MockData.map(
                "type", "array",
                "items", MockData.map(
                        "type", "object",
                        "additionalProperties", false,
                        "properties", MockData.map(
                                "scope", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "BUILD",
                                                "CPU", "MOTHERBOARD", "RAM", "GPU",
                                                "STORAGE", "PSU", "CASE", "COOLER"
                                        )
                                ),
                                "field", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "price",
                                                "totalPrice",
                                                "manufacturer",
                                                "performance",
                                                "capacity",
                                                "power",
                                                "size"
                                        )
                                ),
                                "operator", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "EQ",
                                                "LTE",
                                                "GTE",
                                                "AROUND",
                                                "BETWEEN",
                                                "GREATER_THAN_CURRENT"
                                        )
                                ),
                                "value", MockData.map(
                                        "type", List.of(
                                                "string",
                                                "integer",
                                                "number",
                                                "array",
                                                "boolean",
                                                "null"
                                        )
                                )
                        ),
                        "required", List.of(
                                "scope",
                                "field",
                                "operator",
                                "value"
                        )
                )
        );
    }

    private static Map<String, Object> preferencesSchema() {
        return MockData.map(
                "type", "array",
                "items", MockData.map(
                        "type", "object",
                        "additionalProperties", false,
                        "properties", MockData.map(
                                "trait", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "PERFORMANCE",
                                                "PARALLELISM",
                                                "POWER_EFFICIENCY",
                                                "VALUE",
                                                "CAPACITY",
                                                "SPEED",
                                                "EXPANSION",
                                                "VRAM",
                                                "COOLING",
                                                "SPACE_EFFICIENCY"
                                        )
                                ),
                                "importance", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "HIGH",
                                                "MEDIUM",
                                                "LOW"
                                        )
                                ),
                                "source", MockData.map(
                                        "type", "string",
                                        "enum", List.of(
                                                "EXPLICIT",
                                                "INFERRED"
                                        )
                                )
                        ),
                        "required", List.of(
                                "trait",
                                "importance",
                                "source"
                        )
                )
        );
    }

    private static Map<String, Object> contextPatchSchema() {
        return MockData.map(
                "type", "object",
                "additionalProperties", false,
                "properties", MockData.map(
                        "budget", MockData.map(
                                "type", List.of("integer", "null")
                        ),
                        "usageTags", MockData.map(
                                "type", "array",
                                "items", MockData.map("type", "string")
                        ),
                        "constraints", constraintsSchema(),
                        "preferences", preferencesSchema()
                ),
                "required", List.of(
                        "budget",
                        "usageTags",
                        "constraints",
                        "preferences"
                )
        );
    }
}
