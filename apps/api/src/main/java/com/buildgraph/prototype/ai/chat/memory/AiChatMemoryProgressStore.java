package com.buildgraph.prototype.ai.chat.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
/* redis에 현 상황 대화 맥락 상황을 저장 및 불러오기를 진행하는 컴포넌트 */
public class AiChatMemoryProgressStore {
        
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    private static final String KEY_PREFIX = "ai:chat:context-progress:";
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final TypeReference<Map<String, Object>> MAP_TYPE =
            new TypeReference<>() {
            };

    public void saveProgress(
            String sessionId,
            String phase,
            int usedTokens,
            int maxTokens
    ) {
        Map<String, Object> progress = new LinkedHashMap<>();

        progress.put("phase", phase);
        progress.put("usedTokens", usedTokens);
        progress.put("maxTokens", maxTokens);
        progress.put("remainingTokens", Math.max(0, maxTokens - usedTokens));

        try {
            redisTemplate.opsForValue().set(
                    KEY_PREFIX + sessionId,
                    objectMapper.writeValueAsString(progress),
                    TTL
            );
        } catch (Exception error) {
            throw new IllegalStateException(
                    "대화 맥락 상황 업데이트에 실패하였습니다.",
                    error
            );
        }
    }

    public Map<String, Object> findProgress(String sessionId) {
        try {
            String value = redisTemplate.opsForValue().get(
                    KEY_PREFIX + sessionId
            );

            if (value == null || value.isBlank()) {
                return Map.of(
                        "phase", "IDLE",
                        "usedTokens", 0,
                        "maxTokens", 1500,
                        "remainingTokens", 1500
                );
            }

            return objectMapper.readValue(value, MAP_TYPE);
        } catch (Exception error) {
            throw new IllegalStateException(
                    "대화 맥락 현 상황에 대해 알아보지 못했습니다.",
                    error
            );
        }
    }   
}
