package com.buildgraph.prototype.ai.chat.memory;

import static com.buildgraph.prototype.ai.chat.AiChatUtil.json;
import static com.buildgraph.prototype.ai.chat.AiChatUtil.parseJsonObject;
import com.buildgraph.prototype.ai.chat.schema.AiChatSummaryOutputSchema;

import java.util.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.buildgraph.prototype.ai.chat.AiChatClient;
import com.buildgraph.prototype.ai.chat.query.AiChatMessageQuery;
import com.buildgraph.prototype.ai.chat.query.AiChatSessionQuery;
import com.buildgraph.prototype.ai.llm.AiProfileDefinition;
import com.buildgraph.prototype.ai.llm.LlmResponseResult;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AiChatMemoryService {

    private static final Logger log = LoggerFactory.getLogger(AiChatMemoryService.class);

    private final AiChatMessageQuery aiChatMessageQuery;
    private final AiChatSessionQuery aiChatSessionQuery;
    private final AiChatMemoryTokenizer aiChatMemoryTokenizer;
    private final AiChatMemoryProgressStore aiChatMemoryProgressStore;
    private final AiChatClient aiChatClient;

    private static final int COMPRESSION_TOKEN_THRESHOLD = 1_000;
    private static final int RECENT_MESSAGE_WONT_COMPRESSED = 2;

    private static final String SUMMARY_SYSTEM_PROMPT = """
            당신은 PC 견적 상담 대화의 맥락을 압축한다.

            기존 요약과 새 대화를 하나의 최신 요약으로 합친다.
            사용자의 현재 목표, 예산의 적용 대상, 부품 카테고리,
            제조사, 용도, 선호, 변경 요청과 아직 해결되지 않은 질문을 보존한다.
            이전 내용과 충돌하면 최근 대화를 우선한다.
            불필요한 인사와 반복 표현은 제거한다.
            """;

    /* 메시지를 저장하는 함수(토큰 수도 셈) */
    public void saveMessage(String sessionId, String role, String content) {
        int amountOfTokens = aiChatMemoryTokenizer.countTokens(content);

        aiChatMessageQuery.saveMessage(
                sessionId,
                role,
                content,
                amountOfTokens);
    }

    /* 해당 세션 ID로 N개의 최신 메시지를 가져온다 */
    public List<Map<String, Object>> loadUnsummarizedMessages(String sessionId) {
        return aiChatMessageQuery.findUnsummarizedMessages(sessionId);
    }

    /* 메시지를 불러와서 총 token을 기준으로 초과했는지 유무를 판단 */
    private boolean shouldCompress(List<Map<String, Object>> messages) {
        int totalTokens = messages.stream()
                .mapToInt(message -> ((Number) message.get("token_count")).intValue())
                .sum();

        return totalTokens > COMPRESSION_TOKEN_THRESHOLD;
    }

    /* 메시지 중 압축될 메시지만 선택해 반환 */
    private List<Map<String, Object>> selectMessagesToCompress(
            List<Map<String, Object>> messages) {
        int endIndex = Math.max(
                0,
                messages.size() - RECENT_MESSAGE_WONT_COMPRESSED);

        return new ArrayList<>(
                messages.subList(0, endIndex));
    }

    /* 메시지 Context 압축 함수 */
    private String compressMessages(
            String existingSummary,
            List<Map<String, Object>> messagesToCompress,
            AiProfileDefinition profile) {
        /* LLM에 들어갈 객체(기존 요약본, 압축될 메시지들) */
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("existingSummary", existingSummary == null ? "" : existingSummary);
        input.put("messages", messagesToCompress);

        LlmResponseResult result = aiChatClient.generateLLMresponse(
                SUMMARY_SYSTEM_PROMPT,
                json(input),
                "ai_chat_context_summary",
                AiChatSummaryOutputSchema.schema(),
                profile.model(),
                profile.reasoningEffort(),
                800);

        Map<String, Object> response = parseJsonObject(result.text());

        Object summary = response.get("summary");

        if (!(summary instanceof String text) || text.isBlank()) {
            throw new IllegalStateException("대화 압축 결과가 비어 있습니다.");
        }

        return text.trim();
    }

    /* 메시지 압축 오케스트레이션 함수 */
    public void prepareContext(
            String sessionId,
            Map<String, Object> llmContext,
            AiProfileDefinition profile) {
        /* 로직 흐름은 다음 아래와 같다:
           1. 이전 압축본과 압축 안된 대화록을 가져온다
           2. 대화록의 token 합이 충분하다면? => 압축 실행
           3. 압축할 LLM 호출
           4. 새 압축본은 기존 압축본에 덮어씌운다
           5. llmContext에는 최신 메시지 2개 + 새 압축본을 넣어 둔다 */
        String conversationSummary = aiChatSessionQuery.findConversationSummary(sessionId);
        List<Map<String, Object>> unsummarizedMessages = aiChatMessageQuery.findUnsummarizedMessages(sessionId);

        /* 사용된 토큰 구하기 => redis 저장 */
        int usedTokens = aiChatMemoryTokenizer.countTokens(conversationSummary)
                + sumTokens(unsummarizedMessages);

        aiChatMemoryProgressStore.saveProgress(
                sessionId,
                "CHECKING",
                usedTokens,
                COMPRESSION_TOKEN_THRESHOLD);

        if (shouldCompress(unsummarizedMessages)) {
            List<Map<String, Object>> messagesToCompress = selectMessagesToCompress(unsummarizedMessages);

            if (!messagesToCompress.isEmpty()) {
                // 압축 전 LLM에 주입될 대화 메모리의 전체 토큰 수
                int beforeTokens = usedTokens;
                // 압축 대상이 결정되기 전 요약되지 않은 메시지 수
                int beforeMessageCount = unsummarizedMessages.size();

                /* 압축 상태 redis 저장 */
                aiChatMemoryProgressStore.saveProgress(
                        sessionId,
                        "COMPRESSING",
                        usedTokens,
                        COMPRESSION_TOKEN_THRESHOLD);
                
                /* 로크 출력 */
                long compressionStartedAt = System.nanoTime();
                
                /* LLM 호출부 */
                conversationSummary = compressMessages(
                        conversationSummary,
                        messagesToCompress,
                        profile);
                /* 로크 출력 */
                long compressionElapsedMs = Math.max(
                        0L,
                        (System.nanoTime() - compressionStartedAt) / 1_000_000L);

                int summaryTokenCount = aiChatMemoryTokenizer.countTokens(conversationSummary);
                Map<String, Object> lastCompressedMessage = messagesToCompress.get(messagesToCompress.size() - 1);
                long summarizedUntilMessageId = ((Number) lastCompressedMessage.get("id")).longValue();

                aiChatMessageQuery.updateConversationSummary(
                        sessionId,
                        conversationSummary,
                        summaryTokenCount,
                        summarizedUntilMessageId);

                unsummarizedMessages = new ArrayList<>(
                        unsummarizedMessages.subList(
                                messagesToCompress.size(),
                                unsummarizedMessages.size()));

                /* 로그 출력 코드 */
                int afterTokens = summaryTokenCount + sumTokens(unsummarizedMessages);
                int reducedTokens = beforeTokens - afterTokens;
                double reductionRate = beforeTokens == 0
                        ? 0.0
                        : reducedTokens * 100.0 / beforeTokens;
                int compressedMessageCount = messagesToCompress.size();
                int retainedMessageCount = unsummarizedMessages.size();

                log.info(
                        "Context compressed: sessionId={}, beforeTokens={}, afterTokens={}, "
                                + "reducedTokens={}, reductionRate={}%, beforeMessages={}, "
                                + "compressedMessages={}, retainedMessages={}, elapsedMs={}",
                        sessionId,
                        beforeTokens,
                        afterTokens,
                        reducedTokens,
                        String.format(Locale.ROOT, "%.1f", reductionRate),
                        beforeMessageCount,
                        compressedMessageCount,
                        retainedMessageCount,
                        compressionElapsedMs);
            }
        }

        /* 늘어난 사용 토큰 수 다시 산출 => redis에 저장 */
        int preparedTokens = aiChatMemoryTokenizer.countTokens(conversationSummary)
                + sumTokens(unsummarizedMessages);
        aiChatMemoryProgressStore.saveProgress(
                sessionId,
                "READY",
                preparedTokens,
                COMPRESSION_TOKEN_THRESHOLD);

        llmContext.put("conversationSummary", conversationSummary == null ? "" : conversationSummary);
        llmContext.put("unsummarizedMessages", unsummarizedMessages);
    }

    public void refreshProgress(String sessionId) {
        String conversationSummary = aiChatSessionQuery.findConversationSummary(sessionId);
        List<Map<String, Object>> unsummarizedMessages = aiChatMessageQuery.findUnsummarizedMessages(sessionId);
        int usedTokens = aiChatMemoryTokenizer.countTokens(conversationSummary)
                + sumTokens(unsummarizedMessages);

        aiChatMemoryProgressStore.saveProgress(
                sessionId,
                "READY",
                usedTokens,
                COMPRESSION_TOKEN_THRESHOLD);
    }

    /* ======= 보조 함수들 ====== */
    private int sumTokens(List<Map<String, Object>> messages) {
        return messages.stream()
                .mapToInt(message -> ((Number) message.get("token_count")).intValue())
                .sum();
    }
}
