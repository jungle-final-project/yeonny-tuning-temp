package com.buildgraph.prototype.ai.chat;

import static com.buildgraph.prototype.ai.chat.AiChatUtil.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.buildgraph.prototype.common.MockData;
import com.buildgraph.prototype.ai.llm.AiProfileConfig;
import com.buildgraph.prototype.ai.llm.AiProfileDefinition;
import com.buildgraph.prototype.ai.llm.LlmResponseResult;
import com.buildgraph.prototype.ai.chat.dto.AiChatRequestDto;
import com.buildgraph.prototype.ai.chat.dto.AiChatResponseDto;
import com.buildgraph.prototype.ai.chat.memory.AiChatMemoryService;
import com.buildgraph.prototype.ai.chat.schema.AiChatOutputSchema;
import com.buildgraph.prototype.ai.chat.query.AiChatSessionQuery;
import com.buildgraph.prototype.quote.draft.QuoteDraftQueryService;
import com.buildgraph.prototype.recommendation.engine.matching.PartMatchService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AiChatEngine {
    private static final String BUILD_CHAT_SCHEMA_NAME = "buildgraph_ai_build_chat_plan";

    private final AiChatClient aiChatClient;
    private final AiProfileConfig aiProfileConfig;
    private final AiChatSessionQuery aiChatSessionStore;
    private final PartMatchService partMatchService;
    private final QuoteDraftQueryService quoteDraftQueryService;
    private final AiChatMemoryService aiChatMemoryService;

    /* 프롬프트 및 카테고리 객체 */
    private static final String BUILD_CHAT_SYSTEM_PROMPT = """
            당신은 PC 견적 상담 챗봇이다.
            기존 context와 현재 rawMessage를 함께 분석해 대화모드 또는 행동모드를 결정한다.

            context.unsummarizedMessages는 아직 요약되지 않은 이전 대화를 시간순으로 담고 있다.
            rawMessage는 가장 최근 사용자 메시지다.
            생략된 대상이나 예산의 적용 범위는 이전 대화를 참고하되, 충돌 시 가장 최근 메시지를 우선한다.

            contextPatch 규칙:
            - 현재 메시지에서 새로 확인되거나 변경된 정보만 넣는다.
            - 전체 견적 예산은 budget에 넣는다.
            - constraints는 scope, field, operator, value 형식의 배열로 넣는다.
            - scope는 BUILD 또는 품목명이다.
            - field는 price, totalPrice, manufacturer, performance 등을 사용한다.
            - operator는 EQ, LTE, GTE, AROUND, BETWEEN, GREATER_THAN_CURRENT 중 하나다.

            preferences 규칙:
            - 성능 → PERFORMANCE
            - 멀티코어·렌더링 → PARALLELISM
            - 저전력·저발열 → POWER_EFFICIENCY
            - 가성비 → VALUE
            - 대용량 → CAPACITY
            - 속도 → SPEED
            - 업그레이드 가능성 → EXPANSION
            - 그래픽 메모리 → VRAM
            - 냉각 → COOLING
            - 공간 절약 → SPACE_EFFICIENCY

            강조 정도는 importance의 HIGH, MEDIUM, LOW로 분류한다.
            직접 언급한 선호는 EXPLICIT, 용도에서 추론한 선호는 INFERRED로 설정한다.
            점수와 사용자 벡터는 계산하지 않고 조건과 선호만 구조화한다.


            행동모드 최소 전환 조건:
            - FULL_BUILD_RECOMMEND: budget이 필요하다
            - PART_RECOMMEND: selectedCategory와 같은 category의 constraints.maxPrice가 확인된 경우
            - BUILD_MODIFY: 현재 견적의 부품을 바꾸겠다는 표현이 명시되고 selectedCategory가 확인된 경우

            실행에 필요한 최소 조건이 부족하면 conversationMode=true로 부족한 정보만 질문한다.
            최소 조건은 충분하지만 실행 요청이 명확하지 않으면 conversationMode=true로 유지하되,
            현재 조건으로 바로 추천할지 또는 조건을 더 추가할지 질문한다.
            현재 견적의 부품을 바꾸겠다는 표현이 명시되지 않았다면 BUILD_MODIFY로 분류하지 않는다.

            replyMessage는 50~100자로 설명하는 방식으로 작성한다.
            """;

    /* 오케스트레이션 함수
       사용자 메시지 받음 => 응답 생성
       request: 사용자 메시지 + 화면 맥락
       selectedAi: 선택된 Ai 모델 */
    public AiChatResponseDto LLMorchestrator(AiChatRequestDto request, String selectedAi) {
        if (!aiChatClient.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "OPENAI_API_KEY가 필요합니다.");
        }

        /* 로직에 필요한 준비물(객체) 불러오기 및 생성 */
        AiProfileDefinition buildProfile = requireBuildChatProfile(aiProfileConfig, selectedAi);
        AiChatSessionState session = aiChatSessionStore.findOrCreate(request.userInternalId());
        String sessionId = session.sessionId();
        
        Map<String, Object> llmContext = new LinkedHashMap<>(session.context());
        Map<String, Object> llmResponse;


        /* 1. 오케스트레이션 함수 호출
           2. 사용자 메시지 저장 */
        aiChatMemoryService.prepareContext(sessionId, llmContext, buildProfile);
        aiChatMemoryService.saveMessage(sessionId, "USER", request.message());


        /* LLM으로 요청: 실제 모델에 접근 시행 */
        try {
            llmResponse = getLLMResponse(request, buildProfile, llmContext);
        } catch (ResponseStatusException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "LLM 런타임 에러: ", error);
        }


        /* LLM 응답 결과 파싱 */
        boolean conversationMode = Boolean.TRUE.equals(llmResponse.get("conversationMode"));
        String replyMessage = text(llmResponse.get("replyMessage"));

        /* 행동 모드 진입 여부 결정하기 => 내부는 대화 모드 진행 */
        Map<String, Object> newContextPatch = objectMap(llmResponse.get("contextPatch"));
        if (conversationMode) {
            System.out.println("대화모드: " + conversationMode);
            
            AiChatResponseDto response = 
                    conversationResponse(replyMessage, newContextPatch, sessionId, request.userInternalId());
            aiChatMemoryService.saveMessage(sessionId, "ASSISTANT", response.replyMessage());
            aiChatMemoryService.refreshProgress(sessionId);
            return response;
        }


        /* 행동 모드에서도 현재 요청에서 추출된 예산과 용도를 세션에 반영 */
        aiChatSessionStore.updateSession(request.userInternalId(), newContextPatch);
        AiChatSessionState updatedSession = aiChatSessionStore.findOrCreate(request.userInternalId());
        Map<String, Object> currentContext = new LinkedHashMap<>(updatedSession.context());


        /* 요청 분석을 통해 응답 분기를 결정 */
        Map<String, Object> actionMap = objectMap(llmResponse.get("action"));
        AiChatIntent action = AiChatIntent.valueOf(text(actionMap.get("type")));
        /* 임시 디버깅 */
        System.out.println("선택된 행동: " + action);


        AiChatResponseDto response = switch (action) {
            case FULL_BUILD_RECOMMEND -> fullBuildResponse(replyMessage, actionMap, currentContext, sessionId);
            case PART_RECOMMEND -> partRecommendResponse(replyMessage, actionMap, currentContext, sessionId);
            case BUILD_MODIFY -> buildModifyResponse(replyMessage, actionMap, currentContext,
                    sessionId,
                    request.userInternalId());
        };

        /* LLM 응답 메시지 저장 */
        aiChatMemoryService.saveMessage(sessionId, "ASSISTANT", response.replyMessage());
        aiChatMemoryService.refreshProgress(sessionId);

        return response;
    }

    /* LLM 모델과 접합부:
       Dto,
       rule 기반 서버가 파싱한 데이터,
       사용할 LLM 모델 */
    private Map<String, Object> getLLMResponse(
            AiChatRequestDto request,
            AiProfileDefinition buildProfile,
            Map<String, Object> context) {
        /* request에서 파싱 => 순수 메시지 */
        String message = requireText(request.message(), "메시지가 필요합니다.");

        /* 여기서 실제 LLM을 호출한다(실제 접합부):
           1. 시스템 지시문
           2. 입력 문자열(userPrompt)
           3. 출력 스키마 명
           4. 출력 스키마 형태
           5. 사용할 모델
           6. 이성 수준 설정
           7. 출력 토큰 제한 */
        LlmResponseResult result = aiChatClient.generateLLMresponse(
                BUILD_CHAT_SYSTEM_PROMPT,
                json(MockData.map(
                        "rawMessage", message,
                        "context", context)),
                BUILD_CHAT_SCHEMA_NAME,
                llmOutputSchema(),
                buildProfile.model(),
                buildProfile.reasoningEffort(),
                buildProfile.maxOutputTokens());

        return parseJsonObject(result.text());
    }

    /* 출력 스키마 형태 구성(강제된 형태) */
    private static Map<String, Object> llmOutputSchema() {
        return AiChatOutputSchema.schema();
    }

    /* 대화 모드에서의 객체 생성에 관여 */
    private AiChatResponseDto conversationResponse(
            String replyMessage,
            Map<String, Object> newContextPatch,
            String sessionId,
            Long userInternalId) {
        /* Spring에 context를 update */
        aiChatSessionStore.updateSession(userInternalId, newContextPatch);

        /* Dto로 감싸서 반환 */
        return new AiChatResponseDto(
                replyMessage,
                sessionId,
                "CONVERSATION",
                List.of(),
                List.of());
    }

    /* 풀 견적 생성: recommender 사용 */
    private AiChatResponseDto fullBuildResponse(
            String message,
            Map<String, Object> actionMap,
            Map<String, Object> context,
            String sessionId) {
        int budget = ((Number) context.get("budget")).intValue();
        List<Map<String, Object>> constraints = objectMaps(context.get("constraints"));
        List<Map<String, Object>> preferences = objectMaps(context.get("preferences"));

        /* recommender 호출 하여 추천 품목 리스트(견적 한 개) 가져오기 */
        List<Map<String, Object>> matchedParts = partMatchService.matchFullBuild(
                budget,
                constraints,
                preferences);

        /* 추천 불가는 500 오류가 아니라 사용자에게 조건 변경을 요청하는 메시지로 반환한다 */
        if (matchedParts.isEmpty()) {
            return new AiChatResponseDto(
                    String.format(
                            Locale.KOREA,
                            "현재 예산 %,d원으로 가능한 PC 견적을 찾지 못했습니다. 예산을 높여 다시 요청해 주세요.",
                            budget),
                    sessionId,
                    "CONVERSATION",
                    List.of(),
                    List.of());
        }

        /* Dto의 응답 객체 생성하기 */
        AiChatResponseDto.BuildRecommendation recommendation = AiChatUtil.toBuildRecommendation(
                "성능·가성비 선호 기반",
                matchedParts);

        return new AiChatResponseDto(
                message,
                sessionId,
                AiChatIntent.FULL_BUILD_RECOMMEND.name(),
                List.of(recommendation),
                List.of());
    }

    /* 특정 부품만 추천하기: recommender 사용 */
    private AiChatResponseDto partRecommendResponse(
            String message,
            Map<String, Object> actionMap,
            Map<String, Object> context,
            String sessionId) {
        /* 각종 조건들 뽑아오기 */
        String category = text(actionMap.get("selectedCategory"));
        List<Map<String, Object>> constraints = objectMaps(context.get("constraints"));
        List<Map<String, Object>> preferences = objectMaps(context.get("preferences"));

        Map<String, Object> requiredConstraint = getParticularContraint(constraints, category);
        int maxPrice = ((Number) requiredConstraint.get("maxPrice")).intValue();

        /* recommender 호출 하여 상위 부품 2개 가져오기 */
        List<Map<String, Object>> matchedParts = partMatchService.matchParts(
                category,
                requiredConstraint,
                preferences,
                2);
        /* 방어 코드 */
        if (matchedParts.isEmpty()) {
            return new AiChatResponseDto(
                    String.format(
                            Locale.KOREA,
                            "현재 예산 %,d원으로 가능한 부품을 찾지 못했습니다. 예산을 높여 다시 요청해 주세요.",
                            maxPrice),
                    sessionId,
                    "CONVERSATION",
                    List.of(),
                    List.of());
        }

        /* 하위 응답 객체 생성하기 */
        List<AiChatResponseDto.PartRecommendation> recommendations = AiChatUtil.toPartRecommendations(matchedParts);

        return new AiChatResponseDto(
                message,
                sessionId,
                AiChatIntent.PART_RECOMMEND.name(),
                List.of(),
                recommendations);
    }

    /* 현재 견적에서 특정 부품만 수정하기: recommender 사용 */
    private AiChatResponseDto buildModifyResponse(
            String message,
            Map<String, Object> actionMap,
            Map<String, Object> context,
            String sessionId,
            Long userInternalId) {

        /* 사용자의 '장바구니' 찾기 => 8개 부품 가져오기 */
        Map<String, Object> currentDraft = quoteDraftQueryService.currentByUserId(userInternalId);
        List<Map<String, Object>> currentParts = objectMaps(currentDraft.get("items"));

        /* 이하 동일 */
        String category = text(actionMap.get("selectedCategory"));
        int budget = ((Number) context.get("budget")).intValue();
        List<Map<String, Object>> constraints = objectMaps(context.get("constraints"));
        List<Map<String, Object>> preferences = objectMaps(context.get("preferences"));
        Map<String, Object> requiredConstraint = getParticularContraint(constraints, category);

        /* 유효값 검증 */
        String validationError = validationKit(
                category,
                currentParts,
                context);

        if (validationError != null) {
            return conversationResponse(
                    validationError,
                    Map.of(),
                    sessionId,
                    userInternalId);
        }

        /* Recommeder 호출: 품목명, 현재 견적, (ragQuery + 예산안) => 부품 하나 반환 */
        Map<String, Object> selectedPart = partMatchService.matchReplacement(
                category,
                currentParts,
                requiredConstraint,
                preferences,
                budget);

        /* 수정할 견적 객체: 일단 기존 것 복붙 => 이후 교체 */
        List<Map<String, Object>> modifiedParts = new ArrayList<>(currentParts);
        modifiedParts.removeIf(part -> category.equals(part.get("category")));
        modifiedParts.add(selectedPart);

        /* 하위 응답객체 생성하기 */
        AiChatResponseDto.BuildRecommendation modified = AiChatUtil.toBuildRecommendation(
                category + " 교체 견적",
                modifiedParts);

        return new AiChatResponseDto(
                message,
                sessionId,
                AiChatIntent.BUILD_MODIFY.name(),
                List.of(modified),
                List.of());
    }

    /* ==============보조 함수============== */
    /* 전체 제약조건에서 특정 부품 제약조건 뽑아오기 */
    private Map<String, Object> getParticularContraint(
            List<Map<String, Object>> constraints,
            String category) {
        return constraints.stream()
                .filter(constraint -> category.equals(
                        text(constraint.get("category"))))
                .findFirst()
                .orElse(Map.of());
    }

    /* 예외처리 오류 함수 */
    private String validationKit(
            String category,
            List<Map<String, Object>> currentParts,
            Map<String, Object> context) {
        if (category == null) {
            return "교체할 부품 종류를 구체적으로 알려주세요.";
        }

        if (currentParts == null || currentParts.isEmpty()) {
            return "현재 견적이 없습니다. 먼저 견적을 구성해 주세요.";
        }

        Object budgetValue = context.get("budget");
        if (!(budgetValue instanceof Number budget) || budget.intValue() <= 0) {
            return "부품 교체 후 견적을 수정하기 위해, 새 예산을 말씀해주세요.";
        }

        return null;
    }
}
