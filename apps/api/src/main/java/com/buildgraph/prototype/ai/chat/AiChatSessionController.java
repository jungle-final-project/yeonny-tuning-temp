package com.buildgraph.prototype.ai.chat;

import com.buildgraph.prototype.ai.chat.memory.AiChatMemoryProgressStore;
import com.buildgraph.prototype.ai.chat.query.AiChatSessionQuery;
import com.buildgraph.prototype.user.CurrentUserService;

import lombok.RequiredArgsConstructor;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/ai/build-chat/session")
public class AiChatSessionController {
    
    private final AiChatSessionQuery aiChatSessionQuery;
    private final CurrentUserService currentUserService;
    private final AiChatMemoryProgressStore aiChatMemoryProgressStore;

    @PostMapping("/reset")
    Map<String, Object> reset(
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        CurrentUserService.CurrentUser user = currentUserService.requireUser(authorization);
        aiChatSessionQuery.startNewSession(user.internalId());
        return Map.of("status", "RESET");
    }

    @GetMapping("/context-progress")
    Map<String, Object> contextProgress(
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        CurrentUserService.CurrentUser user =
                currentUserService.requireUser(authorization);

        String sessionId =
                aiChatSessionQuery
                        .findOrCreate(user.internalId())
                        .sessionId();

        return aiChatMemoryProgressStore.findProgress(sessionId);
    }
}