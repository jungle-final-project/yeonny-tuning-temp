package com.buildgraph.prototype.ai.chat;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.buildgraph.prototype.ai.chat.AiChatSessionController;
import com.buildgraph.prototype.ai.chat.memory.AiChatMemoryProgressStore;
import com.buildgraph.prototype.ai.chat.query.AiChatSessionQuery;
import com.buildgraph.prototype.user.CurrentUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(AiChatSessionController.class)
class AiChatSessionControllerTest {
    private static final String USER_TOKEN = "Bearer jwt-user-token";
    private static final CurrentUserService.CurrentUser USER = new CurrentUserService.CurrentUser(
            7L,
            "00000000-0000-4000-8000-000000001007",
            "user@example.com",
            "사용자",
            "USER",
            null
    );

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiChatSessionQuery aiChatSessionQuery;

    @MockitoBean
    private AiChatMemoryProgressStore aiChatMemoryProgressStore;

    @MockitoBean
    private CurrentUserService currentUserService;

    @BeforeEach
    void setUpAuth() {
        when(currentUserService.requireUser(null))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
        when(currentUserService.requireUser(USER_TOKEN)).thenReturn(USER);
    }

    @Test
    void resetStartsNewServerSessionForCurrentUser() throws Exception {
        mockMvc.perform(post("/api/ai/build-chat/session/reset")
                        .header("Authorization", USER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESET"));

        verify(aiChatSessionQuery).startNewSession(USER.internalId());
    }

    @Test
    void contextProgressReturnsCurrentSessionProgress() throws Exception {
        AiChatSessionState session = new AiChatSessionState(
                "10000000-0000-4000-8000-000000000001",
                java.util.Map.of()
        );
        when(aiChatSessionQuery.findOrCreate(USER.internalId())).thenReturn(session);
        when(aiChatMemoryProgressStore.findProgress(session.sessionId())).thenReturn(java.util.Map.of(
                "phase", "COMPRESSING",
                "usedTokens", 1720,
                "maxTokens", 1500,
                "remainingTokens", 0
        ));

        mockMvc.perform(get("/api/ai/build-chat/session/context-progress")
                        .header("Authorization", USER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("COMPRESSING"))
                .andExpect(jsonPath("$.usedTokens").value(1720))
                .andExpect(jsonPath("$.maxTokens").value(1500))
                .andExpect(jsonPath("$.remainingTokens").value(0));

        verify(aiChatMemoryProgressStore).findProgress(session.sessionId());
    }

    @Test
    void resetRequiresLogin() throws Exception {
        mockMvc.perform(post("/api/ai/build-chat/session/reset"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(aiChatSessionQuery);
    }
}