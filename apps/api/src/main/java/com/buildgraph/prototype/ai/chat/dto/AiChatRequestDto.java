package com.buildgraph.prototype.ai.chat.dto;

public record AiChatRequestDto(
        String message,
        Long userInternalId
) {
}
