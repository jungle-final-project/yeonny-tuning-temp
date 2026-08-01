package com.buildgraph.prototype.quote.build.chat;

import com.buildgraph.prototype.quote.build.chat.execution.BuildChatTestMode;
import com.buildgraph.prototype.quote.build.chat.snapshot.BuildChatTierSnapshotStore;

import com.buildgraph.prototype.quote.build.evaluation.BuildEvaluationService;

import com.buildgraph.prototype.ai.engine_legacy.AiChatEngineRequest;
import com.buildgraph.prototype.ai.chat.adapter.QuoteAgentAiChatEngineAdapter;
import com.buildgraph.prototype.ai.engine_legacy.AiChatEngineResponse;
import com.buildgraph.prototype.ai.engine_legacy.AiChatIntent;
import com.buildgraph.prototype.common.DbValueMapper;
import com.buildgraph.prototype.common.MockData;
import com.buildgraph.prototype.part.tool.ToolBuildPart;
import com.buildgraph.prototype.part.tool.ToolCheckService;
import com.buildgraph.prototype.part.tool.ToolApplicabilityPolicy;
import com.buildgraph.prototype.user.CurrentUserService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class BuildChatService {
    private static final Logger log = LoggerFactory.getLogger(BuildChatService.class);
    private static final Pattern BUDGET_MANWON = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:만원|만)");
    private static final Pattern BUDGET_BAEKMANWON = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*백\\s*만\\s*원?");
    private static final Pattern BUDGET_CHEONMANWON = Pattern.compile("(\\d+(?:\\.\\d+)?)?\\s*천\\s*(?:(\\d+(?:\\.\\d+)?)\\s*백)?\\s*만\\s*(원)?");
    // 선행 숫자 필수 — "억 소리 나네" 같은 관용구의 숫자 없는 "억"은 예산으로 보지 않는다
    private static final Pattern BUDGET_EOK = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*억\\s*(?:(\\d+(?:\\.\\d+)?)\\s*천)?\\s*만?\\s*원?");
    private static final Pattern BUDGET_WON = Pattern.compile("(\\d{6,})\\s*원?");
    // 숫자 없는 "만원" 단독(=1만원). 앞에 숫자가 붙은 "300만원"류는 위 패턴들이 선점한다.
    private static final Pattern BUDGET_MANWON_BARE = Pattern.compile("(?<![\\d.])만\\s*원");
    private static final Pattern EXPLICIT_GPU_MODEL = Pattern.compile("(?i)(?:rtx|geforce|지포스)?\\s*(40[6-9]0|50[6-9]0)(?:\\s*(ti|super))?");
    private static final Pattern EXPLICIT_CPU_MODEL = Pattern.compile("(?i)\\b\\d{4,5}x3d\\b|\\b\\d{4,5}x\\b|\\bi[3579]-?\\d{4,5}\\b");
    private static final Pattern CAPACITY_GB_PATTERN = Pattern.compile("(\\d+)\\s*(?:gb|기가|기가바이트)", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATT_PATTERN = Pattern.compile("(\\d{3,4})\\s*w", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECOMMENDATION_COUNT_AFTER_LABEL = Pattern.compile(
            "(추천\\s*(?:조합|PC)(?:을|를)?\\s*)\\d+개"
    );
    private static final Pattern RECOMMENDATION_COUNT_BEFORE_LABEL = Pattern.compile(
            "\\d+개의\\s*(추천\\s*(?:조합|PC))"
    );
    // 팀 정책: 벤치마크 수치는 보장이 아니라 참고용이며, 제공 범위(내부 DB 등록 조합)를 함께 고지한다
    static final String SIMULATION_DISCLAIMER =
            "본 수치는 내부 벤치마크 DB 기준 참고용 추정치이며, 내부 DB에 등록된 부품·게임·해상도 조합에 한해 제공됩니다. "
                    + "실제 성능은 게임 버전, 그래픽 옵션, 드라이버, 해상도, 냉각·전원 환경에 따라 달라질 수 있습니다.";

    private static final List<Tier> TIERS = List.of(
            new Tier("budget", "가성비", "가성비형"),
            new Tier("balanced", "균형", "균형형"),
            new Tier("performance", "성능", "고성능형")
    );
    // RAM/SSD는 견적에 여러 상품을 함께 담을 수 있다. 구체 상품 추천 칩을 누른 경우에는
    // 다시 자연어 변경 요청으로 해석하지 않고, 사용자가 고른 상품을 1개 직접 추가한다.
    private static final int HOME_RECOMMENDED_BUILD_BUDGET_WON = 2_000_000;
    private static final Set<String> COMPLETE_BUILD_CATEGORIES = Set.of(
            "CPU", "MOTHERBOARD", "RAM", "GPU", "STORAGE", "PSU", "CASE", "COOLER"
    );
    private static final Set<String> HOME_REQUIRED_TOOLS = Set.of(
            "compatibility", "power", "size", "performance", "price"
    );

    private final JdbcTemplate jdbcTemplate;
    private final ToolCheckService toolCheckService;
    private final BuildEvaluationService buildEvaluationService;
    private final QuoteAgentAiChatEngineAdapter quoteAgentAdapter;
    private final BuildChatTestMode buildChatTestMode;
    private final BuildChatTierSnapshotStore tierSnapshotStore;

    @Value("${ai.build-chat.tier-snapshot.tolerance-pct:15}")
    private double tierSnapshotTolerancePct = 15;
    public Map<String, Object> chat(Map<String, Object> request) {
        return chat(request, (String) null);
    }

    public Map<String, Object> chat(Map<String, Object> request, String requestedAiProfile) {
        return chat(request, requestedAiProfile, null);
    }

    public Map<String, Object> chat(Map<String, Object> request, CurrentUserService.CurrentUser user) {
        return chat(request, null, user);
    }

    public Map<String, Object> chat(Map<String, Object> request, String requestedAiProfile, CurrentUserService.CurrentUser user) {
        return chat(request, requestedAiProfile, user, null, null);
    }


    /* 채팅 문자를 해석하여 분기를 결정하는 1차 관문 */
    public Map<String, Object> chat(
            Map<String, Object> request,
            String requestedAiProfile,
            CurrentUserService.CurrentUser user,
            String requestedAiMode,
            String suppliedTestKey
    ) {
        boolean mockRequest = buildChatTestMode.requireMockRequest(requestedAiMode, suppliedTestKey);
        Map<String, Object> rawBody = BuildChatTestMode.sanitizedRequest(request, mockRequest);
        String rawMessage = requireText(rawBody.get("message"), "message는 필수입니다.");
        Map<String, Object> body = rawBody;
        String message = rawMessage;
        Long userId = user == null ? null : user.internalId();
        BudgetIntent rawBudgetIntent = budgetIntent(message);

        AiChatEngineRequest engineRequest = new AiChatEngineRequest(
                message,
                chatSurface(body),
                text(body.get("selectedCategory")),
                text(body.get("buildId")),
                text(body.get("draftId")),
                body,
                userId
        );

        /* 대화형 agent를 호출 => 응답객체 생성 */
        AiChatEngineResponse agentResponse =
                quoteAgentAdapter.respondLlmRequired(
                        engineRequest,
                        requestedAiProfile
                );

        /* 해당 객체를 반환 */
        return quoteAgentResponseMap(
            agentResponse,
            rawBudgetIntent
        );
    }


    private static String chatSurface(Map<String, Object> body) {
        String surface = text(objectMap(body.get("uiContext")).get("surface"));
        return "SELF_QUOTE".equalsIgnoreCase(surface) ? "SELF_QUOTE" : "HOME";
    }

    public record TierBuilds(List<Map<String, Object>> builds, List<String> warnings) {
    }

    private static boolean satisfiesBudgetMode(Map<String, Object> build, int budgetWon, String mode) {
        Integer totalPrice = numberValue(build.get("totalPrice"));
        if (totalPrice == null) {
            return false;
        }
        if ("MAX".equals(mode)) {
            return totalPrice <= budgetWon;
        }
        if ("MIN".equals(mode)) {
            return totalPrice >= budgetWon;
        }
        return !"TARGET".equals(mode) || withinTargetBudgetBand(totalPrice, budgetWon);
    }

    // 예산 티어 스냅샷용 계산: "N만원 PC"는 계약상 target 예산이므로 스냅샷도 TARGET 규칙
    // (티어 예산 ±12.5% 밴드)으로 미리 계산한다. 실제 요청 예산과의 밴드 재검증은 서빙 시점에 한다.
    public TierBuilds computeBudgetTierBuilds(int budgetWon) {
        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> builds = nearBudgetLadderBuilds(budgetWon, "TARGET", List.of(), warnings, new BuildChatGuardStats());
        if (!builds.isEmpty()) {
            warnings.add("명시 예산 범위에 맞춰 내부 자산 기준 보조 견적을 재구성했습니다.");
        }
        return new TierBuilds(builds, warnings);
    }

    /**
     * 홈의 기본 추천 조합도 Build Chat과 같은 deterministic 생성·Tool 검증 결과를 사용한다.
     * 카테고리별 가격 정렬 결과를 인덱스로 조합하면 호환 불가 카드가 만들어질 수 있으므로,
     * 완전한 8개 카테고리 구성·예산 밴드·Tool FAIL 부재를 응답 직전에 다시 확인한다.
     */
    public synchronized Map<String, Object> homeRecommendedBuilds() {
        Optional<BuildChatTierSnapshotStore.TierSnapshot> stored = tierSnapshotStore == null
                ? Optional.empty()
                : tierSnapshotStore.bestFor(HOME_RECOMMENDED_BUILD_BUDGET_WON, "TARGET", 0);
        if (stored.isPresent()) {
            List<Map<String, Object>> storedSafeBuilds = safeHomeBuilds(stored.get().builds());
            if (!storedSafeBuilds.isEmpty()) {
                return MockData.map(
                        "items", storedSafeBuilds,
                        "generatedAt", stored.get().computedAt().toString(),
                        "fallbackUsed", false
                );
            }
        }

        TierBuilds generated = computeBudgetTierBuilds(HOME_RECOMMENDED_BUILD_BUDGET_WON);
        Instant generatedAt = Instant.now();
        List<Map<String, Object>> safeBuilds = safeHomeBuilds(generated.builds());
        if (tierSnapshotStore != null && !safeBuilds.isEmpty()) {
            tierSnapshotStore.put(new BuildChatTierSnapshotStore.TierSnapshot(
                    HOME_RECOMMENDED_BUILD_BUDGET_WON,
                    List.copyOf(safeBuilds),
                    List.copyOf(generated.warnings()),
                    generatedAt
            ));
        }
        return MockData.map(
                "items", safeBuilds,
                "generatedAt", generatedAt.toString(),
                "fallbackUsed", true
        );
    }

    private static List<Map<String, Object>> safeHomeBuilds(List<Map<String, Object>> candidates) {
        return candidates.stream()
                .filter(BuildChatService::isSafeCompleteHomeBuild)
                .limit(3)
                .toList();
    }

    static boolean isSafeCompleteHomeBuild(Map<String, Object> build) {
        List<Map<String, Object>> toolResults = objectMaps(build.get("toolResults"));
        Set<String> checkedTools = toolResults.stream()
                .map(result -> text(result.get("tool")).toLowerCase(Locale.ROOT))
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        if (!satisfiesBudgetMode(build, HOME_RECOMMENDED_BUILD_BUDGET_WON, "TARGET")
                || hasBlockingToolFailure(toolResults)
                || !checkedTools.containsAll(HOME_REQUIRED_TOOLS)) {
            return false;
        }
        Set<String> categories = objectMaps(build.get("items")).stream()
                .map(item -> text(item.get("category")).toUpperCase(Locale.ROOT))
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        return categories.containsAll(COMPLETE_BUILD_CATEGORIES);
    }

    public static Integer parseBudgetWon(String message) {
        if (message == null) {
            return null;
        }
        String normalized = normalizeKoreanNumerals(message.replace(",", "").toLowerCase(Locale.ROOT));
        // 천만원 패턴보다 먼저 검사해야 "1억2천만원"이 2천만원으로 오독되지 않는다
        Matcher eokMatcher = BUDGET_EOK.matcher(normalized);
        if (eokMatcher.find()) {
            double eok = Double.parseDouble(eokMatcher.group(1));
            double cheonman = eokMatcher.group(2) == null ? 0 : Double.parseDouble(eokMatcher.group(2));
            return clampWon(eok * 100_000_000 + cheonman * 10_000_000);
        }
        Matcher cheonManWonMatcher = BUDGET_CHEONMANWON.matcher(normalized);
        // "천만에요" 같은 관용구 오탐을 막기 위해 선행 숫자, 백 단위, "원" 중 하나는 있어야 예산으로 본다
        if (cheonManWonMatcher.find()
                && (cheonManWonMatcher.group(1) != null || cheonManWonMatcher.group(2) != null || cheonManWonMatcher.group(3) != null)) {
            double thousands = cheonManWonMatcher.group(1) == null ? 1 : Double.parseDouble(cheonManWonMatcher.group(1));
            double hundreds = cheonManWonMatcher.group(2) == null ? 0 : Double.parseDouble(cheonManWonMatcher.group(2));
            return clampWon(thousands * 10_000_000 + hundreds * 1_000_000);
        }
        Matcher baekManWonMatcher = BUDGET_BAEKMANWON.matcher(normalized);
        if (baekManWonMatcher.find()) {
            return clampWon(Double.parseDouble(baekManWonMatcher.group(1)) * 1_000_000);
        }
        Matcher manWonMatcher = BUDGET_MANWON.matcher(normalized);
        if (manWonMatcher.find()) {
            return clampWon(Double.parseDouble(manWonMatcher.group(1)) * 10_000);
        }
        Matcher wonMatcher = BUDGET_WON.matcher(normalized);
        if (wonMatcher.find()) {
            // 원 단위 숫자는 상한이 없으므로 Integer 범위를 넘으면 NumberFormatException으로 500이 났다.
            // 다른 예산 파서(만원/백만원/천만원)와 동일하게 포화 캐스팅한다.
            try {
                long won = Long.parseLong(wonMatcher.group(1));
                return (int) Math.min(won, Integer.MAX_VALUE);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        // 숫자 없는 "만원" 단독은 구어에서 1만원이다("만원으로 맞춰줘"). 숫자가 붙은 표기는
        // 위 패턴들이 이미 소진했으므로 여기 도달한 "만원"은 bare 케이스뿐이다.
        Matcher bareManWonMatcher = BUDGET_MANWON_BARE.matcher(normalized);
        if (bareManWonMatcher.find()) {
            return 10_000;
        }
        return null;
    }

    // 만/억/원 앞에 붙는 "N백M십" 합성 수사만 하나의 숫자로 합친다("2백5십"→"250", "십"→"10").
    // 천은 기존 천만/억 패턴이 이미 읽고(선행 숫자·백·원 유무로 "천만에요" 관용구까지 구분), 천 뒤에 붙은
    // 백·십 런은 그 패턴을 깨지 않도록 건드리지 않는다.
    private static final Pattern KOREAN_HUNDRED_TEN_RUN =
            Pattern.compile("((?:[0-9]*[백십])+[0-9]*)(?=[만억원])");

    // "삼백만원", "일천삼백만원", "2천만원" 같은 한글/혼합 숫자 표기를 아라비아 숫자로 정규화한다
    private static String normalizeKoreanNumerals(String value) {
        String result = value;
        String digits = "일이삼사오육칠팔구";
        for (int index = 0; index < digits.length(); index += 1) {
            result = result.replace(String.valueOf(digits.charAt(index)), String.valueOf(index + 1));
        }
        Matcher matcher = KOREAN_HUNDRED_TEN_RUN.matcher(result);
        StringBuilder collapsed = new StringBuilder();
        while (matcher.find()) {
            boolean afterCheon = matcher.start() > 0 && result.charAt(matcher.start() - 1) == '천';
            String run = matcher.group(1);
            matcher.appendReplacement(collapsed,
                    Matcher.quoteReplacement(afterCheon ? run : String.valueOf(collapseHundredTenRun(run))));
        }
        matcher.appendTail(collapsed);
        return collapsed.toString();
    }

    private static long collapseHundredTenRun(String run) {
        long total = 0;
        long pending = 0;
        for (int index = 0; index < run.length(); index += 1) {
            char ch = run.charAt(index);
            if (ch >= '0' && ch <= '9') {
                pending = pending * 10 + (ch - '0');
            } else {
                total += (pending == 0 ? 1 : pending) * (ch == '백' ? 100 : 10);
                pending = 0;
            }
        }
        return total + pending;
    }

    // 곱셈 결과가 Integer 범위를 넘으면 (int) 캐스팅이 조용히 랩어라운드해 음수/잘못된 예산이
    // 그리디 엔진에 유입됐다. Integer.MAX_VALUE로 포화시켜 방지한다.
    private static int clampWon(double won) {
        return (int) Math.min(Math.round(won), (long) Integer.MAX_VALUE);
    }

    public static BudgetIntent budgetIntent(String message) {
        Integer budget = parseBudgetWon(message);
        if (budget == null || budget <= 0) {
            return BudgetIntent.empty();
        }
        String normalized = normalizeCommand(message);
        String mode;
        if (containsAnyNormalized(normalized, "이하", "안으로", "안에서", "안에", "안쪽", "넘지않", "넘지말", "내로", "예산내", "범위내", "아래", "까지")) {
            mode = "MAX";
        } else if (containsAnyNormalized(normalized, "이상", "최소", "부터", "넘게")) {
            mode = "MIN";
        } else {
            mode = "TARGET";
        }
        return new BudgetIntent(budget, mode, hasRawHardPartConstraint(message), hasRawNegatedPartConstraint(message));
    }

    public static boolean isMinimumFeasibleBuildRequest(String message) {
        if (message == null || parseBudgetWon(message) != null) {
            return false;
        }
        String normalized = normalizeCommand(message);
        return containsAnyNormalized(normalized,
                "최소견적", "최저견적", "최소비용", "최저비용",
                "가장저렴한견적", "제일저렴한견적", "가장싼견적", "제일싼견적",
                "가장싼구성", "제일싼구성", "가능한최저예산", "최소예산으로", "최저예산으로");
    }

    // 담긴 부품을 유지·완성하려는 의도 마커 — draftCompletionFastResponse 트리거(채워/완성/나머지/마저)와
    // 유지 의도 표현(이 견적/지금 견적/담긴/그대로/유지)을 함께 본다. normalizeCommand가 공백을 제거하므로
    // "이 견적"도 "이견적"으로 비교된다.
    static boolean hasDraftCompletionIntentMarker(String message) {
        String normalized = normalizeCommand(message);
        return containsAnyNormalized(normalized,
                "나머지", "마저", "채워", "채우", "완성",
                "이견적", "지금견적", "담긴", "그대로", "유지");
    }

    static boolean isExplicitHardFullBuildRecommendation(
            String message,
            Map<String, Object> request,
            BudgetIntent rawBudgetIntent
    ) {
        if (rawBudgetIntent == null
                || !rawBudgetIntent.hasBudget()
                || !rawBudgetIntent.explicitHardConstraint()
                || !objectMaps(objectMap(request.get("currentQuoteDraft")).get("items")).isEmpty()) {
            return false;
        }
        String normalized = normalizeCommand(message);
        boolean buildContext = containsAnyNormalized(normalized,
                "pc", "피시", "컴퓨터", "견적", "본체", "조합", "게임", "게이밍", "개발", "작업용", "qhd", "fhd", "4k");
        boolean recommendationCommand = containsAnyNormalized(normalized,
                "추천", "맞춰", "맞추", "구성", "짜줘", "짜주", "만들어", "세팅", "조립");
        return buildContext && recommendationCommand;
    }

    public static String detectPartCategory(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        // 수랭/공랭은 쿨러 자체를 뜻하기도 하고 케이스의 장착 지원 조건을 수식하기도 한다.
        // 명시적 핵심 명사(쿨러/케이스)가 함께 나오면 한국어 수식 구조상 뒤쪽 대상을 우선한다.
        int caseIndex = Math.max(normalized.lastIndexOf("케이스"), lastKeywordIndex(normalized, "case"));
        int coolerIndex = Math.max(normalized.lastIndexOf("쿨러"), lastKeywordIndex(normalized, "cooler"));
        if (caseIndex >= 0 && caseIndex > coolerIndex) {
            return "CASE";
        }
        if (coolerIndex >= 0) {
            return "COOLER";
        }
        List<CategoryKeywords> checks = List.of(
                new CategoryKeywords("MOTHERBOARD", List.of("메인보드", "마더보드", "보드", "motherboard")),
                new CategoryKeywords("COOLER", List.of("쿨러", "cooler", "수랭", "공랭")),
                new CategoryKeywords("STORAGE", List.of("m.2", "m2", "ssd", "스토리지", "저장장치", "저장 공간", "nvme")),
                new CategoryKeywords("PSU", List.of("파워", "psu", "전원공급", "전원 공급")),
                new CategoryKeywords("CASE", List.of("케이스", "case")),
                new CategoryKeywords("GPU", List.of("gpu", "지피유", "그래픽카드", "그래픽 카드", "그래픽", "글카", "vga", "rtx", "cuda", "nvidia", "엔비디아", "geforce", "지포스")),
                new CategoryKeywords("CPU", List.of("cpu", "씨퓨", "씨피유", "프로세서", "라이젠", "ryzen", "intel", "인텔")),
                new CategoryKeywords("RAM", List.of("ram", "램", "메모리", "memory"))
        );
        return checks.stream()
                .filter(check -> check.keywords().stream().anyMatch(keyword -> containsCategoryKeyword(normalized, keyword)))
                .map(CategoryKeywords::category)
                .findFirst()
                .orElse(null);
    }

    private static final List<CategoryKeywords> RECOMMENDATION_TARGET_CATEGORIES = List.of(
            new CategoryKeywords("MOTHERBOARD", List.of("메인보드", "마더보드", "motherboard", "보드")),
            new CategoryKeywords("COOLER", List.of("쿨러", "cooler", "수랭", "공랭")),
            new CategoryKeywords("STORAGE", List.of("m.2", "m2", "ssd", "스토리지", "저장장치", "nvme")),
            new CategoryKeywords("PSU", List.of("파워", "psu", "전원공급", "전원 공급")),
            new CategoryKeywords("CASE", List.of("케이스", "case")),
            new CategoryKeywords("GPU", List.of("그래픽카드", "그래픽 카드", "글카", "gpu", "지피유", "vga", "rtx")),
            new CategoryKeywords("CPU", List.of("cpu", "씨퓨", "씨피유", "프로세서", "라이젠", "ryzen", "인텔", "intel")),
            new CategoryKeywords("RAM", List.of("ram", "램", "메모리", "memory"))
    );

    /** "CPU와 GPU", "램이랑 SSD"처럼 두 부품을 나란히 묶는 접속. */
    private static final Pattern PART_CONJUNCTION = Pattern.compile("\\s*(와|과|랑|이랑|및|그리고|,|\\+|&)\\s*");

    /**
     * 관계형 추천 문장에서는 앞의 기준 부품이 아니라 추천 동사에 가장 가까운 카테고리가 대상이다.
     * 예: "현재 메인보드에 맞는 CPU 추천"은 CPU, "CPU에 맞는 메인보드 후보"는 메인보드.
     */
    public static String detectRecommendationTargetCategory(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        int recommendationBoundary = firstKeywordIndex(
                normalized,
                List.of("추천", "후보", "골라", "어떤 게 좋", "어떤게 좋", "뭐가 좋", "뭐가좋")
        );
        if (recommendationBoundary < 0) {
            return null;
        }
        List<CategoryKeywords> categories = RECOMMENDATION_TARGET_CATEGORIES;
        String selected = null;
        int selectedIndex = -1;
        String prefix = normalized.substring(0, recommendationBoundary);
        for (CategoryKeywords category : categories) {
            for (String keyword : category.keywords()) {
                int index = prefix.lastIndexOf(keyword);
                if (index > selectedIndex) {
                    selected = category.category();
                    selectedIndex = index;
                }
            }
        }
        return selected;
    }

    /**
     * "최상급 CPU와 GPU로 추천"처럼 한 문장이 부품 두 개를 나란히 요구하는가.
     *
     * 단일 부품 추천 경로는 추천 동사에 가장 가까운 카테고리 하나만 고른다. 그 규칙은 관계형 문장
     * ("메인보드에 맞는 CPU 추천")에서는 맞지만, 접속으로 묶인 문장에서는 앞 부품이 조용히 사라진다 —
     * CPU와 GPU를 함께 달라고 했는데 GPU 후보 3개만 돌려주는 턴이 그렇게 만들어졌다.
     * 그런 턴은 단일 부품으로 답할 수 없으므로 견적 경로에 넘긴다.
     *
     * 접속(와/과/랑/및/,)으로 실제로 이어져 있을 때만 참이다. 관계형 문장은 접속이 없어 걸리지 않는다.
     */
    static boolean requestsMultiplePartCategories(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        int recommendationBoundary = firstKeywordIndex(
                normalized,
                List.of("추천", "후보", "골라", "어떤 게 좋", "어떤게 좋", "뭐가 좋", "뭐가좋")
        );
        String scope = recommendationBoundary < 0 ? normalized : normalized.substring(0, recommendationBoundary);
        // 카테고리 이름이 등장한 위치를 모아 둔다 — 같은 카테고리의 여러 별칭은 한 번만 센다.
        Map<Integer, String> hitsByIndex = new java.util.TreeMap<>();
        for (CategoryKeywords category : RECOMMENDATION_TARGET_CATEGORIES) {
            for (String keyword : category.keywords()) {
                int index = scope.indexOf(keyword);
                while (index >= 0) {
                    hitsByIndex.putIfAbsent(index, category.category());
                    index = scope.indexOf(keyword, index + 1);
                }
            }
        }
        if (hitsByIndex.size() < 2) {
            return false;
        }
        List<Map.Entry<Integer, String>> hits = new ArrayList<>(hitsByIndex.entrySet());
        for (int i = 0; i < hits.size() - 1; i += 1) {
            Map.Entry<Integer, String> left = hits.get(i);
            Map.Entry<Integer, String> right = hits.get(i + 1);
            if (left.getValue().equals(right.getValue())) {
                continue;
            }
            // 앞 카테고리 이름이 끝난 지점부터 뒤 카테고리 이름이 시작하는 지점 사이가 접속뿐인가.
            int gapStart = left.getKey() + longestKeywordAt(scope, left.getKey(), left.getValue());
            if (gapStart > right.getKey()) {
                continue;
            }
            if (PART_CONJUNCTION.matcher(scope.substring(gapStart, right.getKey())).matches()) {
                return true;
            }
        }
        return false;
    }

    private static int longestKeywordAt(String scope, int index, String category) {
        int longest = 0;
        for (CategoryKeywords candidate : RECOMMENDATION_TARGET_CATEGORIES) {
            if (!candidate.category().equals(category)) {
                continue;
            }
            for (String keyword : candidate.keywords()) {
                if (scope.startsWith(keyword, index)) {
                    longest = Math.max(longest, keyword.length());
                }
            }
        }
        return longest;
    }

    private static int firstKeywordIndex(String text, List<String> keywords) {
        int selected = -1;
        for (String keyword : keywords) {
            int index = text.indexOf(keyword);
            if (index >= 0 && (selected < 0 || index < selected)) {
                selected = index;
            }
        }
        return selected;
    }

    private static boolean containsCategoryKeyword(String normalized, String keyword) {
        if (keyword.chars().allMatch(character -> character < 128)) {
            return Pattern.compile("(?<![a-z])" + Pattern.quote(keyword) + "(?![a-z])")
                    .matcher(normalized)
                    .find();
        }
        return normalized.contains(keyword);
    }

    private static int lastKeywordIndex(String normalized, String keyword) {
        Matcher matcher = Pattern.compile("(?<![a-z])" + Pattern.quote(keyword) + "(?![a-z])")
                .matcher(normalized);
        int lastIndex = -1;
        while (matcher.find()) {
            lastIndex = matcher.start();
        }
        return lastIndex;
    }

    static Map<String, Object> quoteAgentResponseMap(
            AiChatEngineResponse response, BudgetIntent budgetIntent
    ) {
        List<Map<String, Object>> builds = response.recommendations() == null ? List.of()
                : response.recommendations().stream().limit(1)
                        .map(item -> quoteAgentBuildMap(item, budgetIntent)).toList();
        Map<String, Object> result = MockData.map(
                "answerType", answerType(response.intent()), "message", response.assistantMessage(),
                "builds", builds, "warnings", List.of(),
                "evidenceIds", response.evidenceIds() == null ? List.of() : response.evidenceIds(),
                "agentSessionId", response.agentSessionId()
        );
        List<AiChatEngineResponse.PartRecommendation> parts =
                response.partRecommendations() == null ? List.of() : response.partRecommendations();
        if (response.intent() == AiChatIntent.PART_RECOMMEND && !parts.isEmpty()) {
            String category = parts.get(0).category();
            result.put("partRecommendation", MockData.map(
                    "category", category,
                    "options", parts.stream().filter(part -> category.equals(part.category()))
                            .map(part -> MockData.map(
                                    "partId", part.partId(), "name", part.name(), "price", part.price()
                            )).toList()
            ));
        }
        return result;
    }

    private static Map<String, Object> quoteAgentBuildMap(
            AiChatEngineResponse.BuildRecommendation recommendation, BudgetIntent budgetIntent
    ) {
        List<Map<String, Object>> items = recommendation.items().stream()
                .map(part -> MockData.map(
                        "partId", part.partId(), "category", part.category(),
                        "name", part.name(), "manufacturer", part.manufacturer(),
                        "quantity", 1, "price", part.price(),
                        "note", "QuoteAgent 검증 추천"
                )).toList();
        int budget = budgetIntent != null && budgetIntent.hasBudget()
                ? budgetIntent.budget() : recommendation.estimatedTotalPrice();
        return MockData.map(
                "id", "quote-agent-" + Math.abs(items.hashCode()),
                "tier", "balanced", "label", "맞춤 추천",
                "title", recommendation.name(), "summary", recommendation.summary(),
                "totalPrice", recommendation.estimatedTotalPrice(),
                "badges", List.of("QUOTE_AGENT"),
                "budgetWon", budget, "budgetLabel", formatBudgetLabel(budget),
                "tierLabel", "맞춤 추천", "appliedPartCategories", List.of(),
                "items", items, "toolResults", List.of(), "warnings", List.of(),
                "confidence", recommendation.confidence(), "evidenceIds", List.of()
        );
    }

    private static String targetGpuClass(String message) {
        Matcher matcher = EXPLICIT_GPU_MODEL.matcher(message == null ? "" : message);
        if (!matcher.find()) {
            return null;
        }
        String model = matcher.group(1);
        String suffix = matcher.group(2);
        String result = "RTX_" + model;
        if (suffix != null && !suffix.isBlank()) {
            result += "_" + suffix.toUpperCase(Locale.ROOT);
        }
        return result;
    }

    private static final Pattern MODEL_TOKEN_PATTERN = Pattern.compile("(?i)([a-z가-힣]*\\s*\\d{2,5}[a-z0-9가-힣-]*)");
    // "A에서 B로 바꾸면"처럼 출발지·도착지가 함께 오면 도착지(B) 구간만 대상으로 삼는다.
    private static final Pattern REPLACEMENT_DESTINATION = Pattern.compile("에서\\s*(.+?)\\s*(?:으로|로)(?![0-9a-z가-힣])", Pattern.CASE_INSENSITIVE);
    // 모델 토큰 끝에 달라붙는 한국어 조사 — 카탈로그 매칭을 방해하므로 떼어낸다.
    private static final Pattern TRAILING_PARTICLE = Pattern.compile("(?:에서|으로|로|를|은|는|이|가)$");

    static String simulationModelToken(String category, String message) {
        String text = message == null ? "" : message;
        if ("GPU".equals(category)) {
            String gpuClass = targetGpuClass(message);
            return gpuClass == null ? null : gpuClass.replace("RTX_", "RTX ").replace("_", " ");
        }
        if ("CPU".equals(category)) {
            Matcher matcher = EXPLICIT_CPU_MODEL.matcher(text);
            return matcher.find() ? matcher.group() : null;
        }
        Matcher destination = REPLACEMENT_DESTINATION.matcher(text);
        String scanText = destination.find() ? destination.group(1) : text;
        Matcher model = MODEL_TOKEN_PATTERN.matcher(scanText);
        if (model.find()) {
            return stripTrailingParticle(model.group(1).trim());
        }
        String brand = brandToken(scanText);
        return brand == null ? null : brand;
    }

    private static String stripTrailingParticle(String token) {
        if (token == null) {
            return null;
        }
        String stripped = TRAILING_PARTICLE.matcher(token).replaceFirst("").trim();
        return stripped.isEmpty() ? token : stripped;
    }

    private static Integer firstAttributeNumber(PartCandidate part, String... keys) {
        if (part == null || part.attributes() == null) {
            return null;
        }
        for (String key : keys) {
            Integer value = numberValue(part.attributes().get(key));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String firstAttributeText(PartCandidate part, String... keys) {
        if (part == null || part.attributes() == null) {
            return null;
        }
        for (String key : keys) {
            String value = text(part.attributes().get(key));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String brandToken(String message) {
        String normalized = normalizeCommand(message);
        for (String token : List.of(
                "msi", "asus", "gigabyte", "기가바이트", "리안리", "lianli", "corsair", "커세어",
                "samsung", "삼성", "superflower", "슈퍼플라워", "fsp", "arctic", "녹투아", "noctua"
        )) {
            if (normalized.contains(normalizeCommand(token))) {
                return token;
            }
        }
        return null;
    }

    static void alignBuildCountMessage(Map<String, Object> response) {
        if (response == null) {
            return;
        }
        int buildCount = objectMaps(response.get("builds")).size();
        String message = text(response.get("message"));
        if (buildCount == 0 || message == null || message.isBlank()) {
            return;
        }
        String aligned = RECOMMENDATION_COUNT_AFTER_LABEL.matcher(message)
                .replaceAll(match -> match.group(1) + buildCount + "개");
        aligned = RECOMMENDATION_COUNT_BEFORE_LABEL.matcher(aligned)
                .replaceAll(match -> buildCount + "개의 " + match.group(1));
        response.put("message", aligned);
    }

    /**
     * 아직 추천 기준으로 반영하지 못하는 조건들. 파싱에 실패하면 조용히 기본 정렬(호환·가격)로
     * 떨어지는데 문구는 "골랐다"고 말해, 사용자는 조건이 반영된 줄 안다 —
     * "발열 적은 GPU"에 발열 1등 카드가, "롤 잘 돌아가는 GPU"에 700만원 카드가 나온다.
     * 넓은 휴리스틱 대신 못 다루는 것만 이름으로 적어 오탐(잘 되는 문장까지 되묻기)을 막는다.
     */
    private static final List<CategoryKeywords> UNSUPPORTED_RECOMMENDATION_QUALIFIERS = List.of(
            new CategoryKeywords("소음", List.of("조용", "정숙", "무소음", "소음")),
            new CategoryKeywords("발열", List.of("발열", "저발열", "온도", "시원", "쿨링좋")),
            new CategoryKeywords("크기", List.of("작은", "슬림", "미니", "컴팩트")),
            new CategoryKeywords("디자인", List.of("이쁜", "예쁜", "예쁘", "이쁘", "led", "rgb", "화이트감성")),
            new CategoryKeywords("게임 성능", List.of(
                    "롤", "리그오브레전드", "배그", "배틀그라운드", "발로란트", "오버워치",
                    "로스트아크", "사이버펑크", "게임용", "게이밍용", "4k", "qhd", "fhd", "프레임", "fps"))
    );

    /** 문장에 들어 있는, 아직 반영하지 못하는 조건 이름. 없으면 null. */
    static String unsupportedRecommendationQualifier(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        for (CategoryKeywords qualifier : UNSUPPORTED_RECOMMENDATION_QUALIFIERS) {
            for (String keyword : qualifier.keywords()) {
                if (normalized.contains(keyword)) {
                    return qualifier.category();
                }
            }
        }
        return null;
    }

    /**
     * "gpu 추천해줘"처럼 카테고리와 추천 동사 말고는 아무 기준도 없는 요청인가.
     * 되묻기는 이 좁은 경우에만 한다 — "통풍 좋은 케이스 추천해줘"는 방향이 있고,
     * "램 수량 두 개로 바꿔줘"는 애초에 추천 요청이 아니다. 남는 말이 있으면 종전대로 나열한다.
     */
    static boolean isBarePartRecommendationRequest(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (firstKeywordIndex(normalized, List.of("추천", "후보", "골라")) < 0) {
            return false;
        }
        String remainder = normalized;
        for (CategoryKeywords category : RECOMMENDATION_TARGET_CATEGORIES) {
            for (String keyword : category.keywords()) {
                remainder = remainder.replace(keyword, " ");
            }
        }
        // 추천 동사와 붙는 조사·어미만 걷어낸다. 그러고도 남는 말이 있으면 사용자가 준 기준이다.
        remainder = remainder
                .replaceAll("추천|후보|골라|해\\s*줘|해\\s*주세요|해줄래|알려\\s*줘|보여\\s*줘|주세요|좀|줘", " ")
                .replaceAll("[의를을이가는은도만에서에]", " ")
                .replaceAll("[\\s\\p{Punct}]+", "");
        return remainder.isEmpty();
    }

    /**
     * "5080보다 좋은", "5080 이상"처럼 모델명이 고를 상품이 아니라 넘어야 할 기준선인 표현.
     * '이상'은 예산 하한 표현이기도 하므로(150만원 이상) 숫자 바로 뒤에 붙은 경우만 본다 —
     * "150만원이상"은 사이에 '만원'이 끼어 이 패턴에 걸리지 않는다.
     */
    private static final Pattern MODEL_UPGRADE_REFERENCE =
            Pattern.compile("(?i)(보다(좋|나은|나아|높|센|빠|위|상위|성능|더))|(\\d{3,5}[a-z0-9]*이상)");

    static boolean comparativeUpgradeReference(String message) {
        return MODEL_UPGRADE_REFERENCE.matcher(normalizeCommand(message)).find();
    }

    static boolean isGenericPartSpecToken(String category, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String compact = normalizeCommand(token)
                // MODEL_TOKEN_PATTERN은 "추천해줘 32GB"처럼 숫자 앞의 한국어까지 함께 잡을 수 있다.
                // 선택 동사와 정렬 수식어를 제거해 순수 스펙을 상품명으로 오인하지 않게 한다.
                .replace("추천해줘", "")
                .replace("추천", "")
                .replace("찾아줘", "")
                .replace("찾아", "")
                .replace("보여줘", "")
                .replace("보여", "")
                .replace("최저가", "")
                .replace("가성비", "")
                .replace("고성능", "")
                .replace("최고급", "")
                .replace("최상급", "")
                .replace("하이엔드", "")
                .replace("최소", "")
                .replace("이상", "")
                .replace("이하", "")
                .replace("이내", "")
                .replace("ram", "")
                .replace("램", "")
                .replace("메모리", "")
                .replace("storage", "")
                .replace("ssd", "")
                .replace("저장장치", "")
                .replace("psu", "")
                .replace("파워", "")
                .replace("전원", "")
                .toUpperCase(Locale.ROOT);
        if (compact.matches("\\d+(?:\\.\\d+)?(?:만|백만|천만|억)?원?")) {
            return true;
        }
        if (compact.matches("\\d+(?:GB|TB|기가(?:바이트)?|테라(?:바이트)?|W|와트|MM|MHZ)")) {
            return true;
        }
        return "RAM".equals(category) && compact.matches("DDR[345]");
    }

    // LLM 제약 + 정규식 폴백 병합: LLM 값이 우선하고, 빈 곳만 메시지 정규식으로 채운다.
    // (라우팅이 아니라 이미 PART_RECOMMEND로 판정된 요청의 데이터 보강 — LLM 비결정성 방어)
    private static final Pattern CAPACITY_TB_PATTERN = Pattern.compile("(\\d+)\\s*(?:tb|테라)", Pattern.CASE_INSENSITIVE);

    /** 체감이 달라지는 프레임 구간. "더 부드럽게"는 현재보다 위의 첫 구간을 목표로 삼는다. */
    private static final int[] SMOOTHNESS_TIERS = { 60, 120, 165, 240 };

    /**
     * "더 부드럽게"처럼 목표 수치 없이 향상만 요구하는 표현. 화면에 이미 게임·해상도·현재 FPS가
     * 떠 있으므로 그 문맥으로 목표를 계산한다.
     */
    private static final List<String> SMOOTHNESS_INTENT_TERMS = List.of(
            "부드럽게", "부드러운", "쾌적하게", "프레임올려", "프레임을올려", "프레임높", "fps올려", "fps높", "끊김없");

    /**
     * 상대 향상으로 읽으면 안 되는 문장. 증상 신고는 AS로 가야 하고, 모니터·주사율 이야기는
     * GPU 교체가 답이 아니며, 가정형 질문("바꾸면 얼마나 올라?")은 읽기 전용 시뮬레이션이다.
     */
    private static final List<String> SMOOTHNESS_INTENT_EXCLUSIONS = List.of(
            "멈춰", "멈춤", "검은화면", "튕김", "튕겨", "먹통", "블루스크린", "고장",
            "모니터", "주사율", "화면교체", "디스플레이",
            "바꾸면", "교체하면", "올리면", "얼마나올라");

    /** 상대 향상 요청인가 — 화면 문맥으로 목표를 계산해 기존 목표 FPS 엔진에 넘길 수 있는 문장. */
    static boolean requestsSmootherPerformance(String message) {
        String normalized = normalizeCommand(message);
        if (containsAnyNormalized(normalized, SMOOTHNESS_INTENT_EXCLUSIONS.toArray(String[]::new))) {
            return false;
        }
        if (!containsAnyNormalized(normalized, SMOOTHNESS_INTENT_TERMS.toArray(String[]::new))) {
            return false;
        }
        // 견적을 바꿔 달라는 요청일 때만 미리보기를 만든다 — 설명·추천 요청은 기존 경로가 답한다.
        return containsAnyNormalized(normalized,
                "바꿔", "변경", "교체", "업그레이드", "올려", "높여", "해줘", "보이도록", "되도록");
    }

    /** 현재 FPS 위의 첫 체감 구간. 이미 최상 구간이면 null. */
    static Integer nextSmoothnessTier(double currentFps) {
        for (int tier : SMOOTHNESS_TIERS) {
            if (currentFps < tier) {
                return tier;
            }
        }
        return null;
    }

    private static int completionCandidatePrice(PartCandidate candidate) {
        return Math.max(0, candidate.price() == null ? 0 : candidate.price()) * defaultQuantity(candidate);
    }

    // 3개 추천의 다양성을 위한 타깃 예산 비율(MAX/완화 모드): 가성비 / 균형 / 예산 근접.
    // 계약상 MAX(이하) 모드는 "예산 이하 우선"만 요구하므로 가격대를 넓게 편다.
    // 느슨한 가격 밴드 탐색은 가지치기가 무력해져 수십 초가 걸리므로,
    // 타깃 예산을 낮춰 "타깃의 87.5%~100%" 타이트한 탐색을 3번 수행한다.
    private static final double[] NEAR_BUDGET_TIER_TARGETS = {0.55, 0.75, 1.0};
    // TARGET(명시 예산) 모드 타깃 비율: 계약(docs/API_CONTRACT.md)이 총액을 예산의 87.5%~112.5%로
    // 규정하므로, 다양성은 가격 분산이 아니라 밴드 안 구성 차이로 만든다.
    private static final double[] TARGET_BAND_TIER_TARGETS = {0.90, 0.96, 1.0};
    // MIN(이상/최소/부터)은 하한만 강제한다. 고가 부품 간 가격 간격이 큰 경우에도 하한을
    // 넘는 조합을 찾을 수 있도록 상향 탐색하되, 하한 미달 조합은 절대 반환하지 않는다.
    private static final double[] MIN_BUDGET_TIER_TARGETS = {1.0, 1.25, 1.5, 2.0};
    // 명시 예산 target 모드 계약 밴드(±12.5%) — LLM 경로 최종 필터(withinBudgetGuard),
    // 결정적 사다리, 티어 스냅샷 서빙 게이트가 같은 값을 공유한다.
    static final double TARGET_BUDGET_BAND_LOWER = 0.875;
    static final double TARGET_BUDGET_BAND_UPPER = 1.125;

    private static boolean withinTargetBudgetBand(Integer totalPrice, int budgetWon) {
        return totalPrice != null
                && totalPrice >= Math.floor(budgetWon * TARGET_BUDGET_BAND_LOWER)
                && totalPrice <= Math.ceil(budgetWon * TARGET_BUDGET_BAND_UPPER);
    }

    private List<Map<String, Object>> nearBudgetLadderBuilds(
            int budgetWon,
            String budgetMode,
            List<String> evidenceIds,
            List<String> warnings,
            BuildChatGuardStats guardStats
    ) {
        // TARGET 모드는 계약 밴드(±12.5%) 밖 카드를 반환하지 않는다 — 밴드 밖 3장보다 밴드 안 2장이 낫다.
        boolean targetBand = "TARGET".equals(budgetMode);
        boolean minimumFloor = "MIN".equals(budgetMode);
        double[] tierTargets = targetBand
                ? TARGET_BAND_TIER_TARGETS
                : minimumFloor ? MIN_BUDGET_TIER_TARGETS : NEAR_BUDGET_TIER_TARGETS;
        // 타깃 예산별로 1개씩 뽑아 구성 다양성을 확보한다
        LinkedHashMap<String, Map<String, Object>> byComposition = new LinkedHashMap<>();
        for (double targetRatio : tierTargets) {
            int targetBudget = (int) Math.floor(budgetWon * targetRatio);
            List<Map<String, Object>> targetResult = singleTargetLadderBuilds(targetBudget, budgetMode, budgetWon, evidenceIds);
            if (!targetResult.isEmpty()) {
                Map<String, Object> build = targetResult.get(0);
                if (!satisfiesBudgetMode(build, budgetWon, budgetMode)
                        || hasBlockingToolFailure(objectMaps(build.get("toolResults")))) {
                    continue;
                }
                byComposition.putIfAbsent(buildItemsKey(build), build);
            }
        }

        // 부족분 보충: TARGET도 사용자 예산 안에서만 찾는다. 계약상 +12.5%까지 허용되더라도
        // BuildGraph price Tool은 명시 예산 초과를 FAIL로 판정하므로, 응답/재검증 불일치를 만들지 않는다.
        if (byComposition.size() < 3) {
            int supplementTarget = targetBand
                    ? budgetWon
                    : minimumFloor
                            ? (int) Math.min(Integer.MAX_VALUE, Math.floor(budgetWon * 2.5))
                            : budgetWon;
            for (Map<String, Object> build : singleTargetLadderBuilds(supplementTarget, budgetMode, budgetWon, evidenceIds)) {
                if (byComposition.size() >= 3) {
                    break;
                }
                if (!satisfiesBudgetMode(build, budgetWon, budgetMode)
                        || hasBlockingToolFailure(objectMaps(build.get("toolResults")))) {
                    continue;
                }
                byComposition.putIfAbsent(buildItemsKey(build), build);
            }
        }

        if (byComposition.isEmpty()) {
            if (minimumFloor) {
                return List.of();
            }
            // 사다리가 전부 빈손이어도 예산이 최소 구성가 이상이면, 이미 검증된 최소 구성 경로로
            // '가능한 최소 구성' 카드 1개는 제공해 빈 화면을 막는다.
            int minimumTotal = minimumBuildTotal();
            if (minimumTotal > 0 && budgetWon >= minimumTotal) {
                Optional<GreedyBuild> minimumBuild = greedyTargetBuild(
                        (int) Math.round(minimumTotal * 1.25), (int) Math.round(minimumTotal * 1.25), false);
                if (minimumBuild.isPresent()) {
                    GreedyBuild greedy = minimumBuild.get();
                    Map<String, Object> build = budgetFallbackBuildMap(
                            TIERS.get(0), greedy.parts(), new BudgetIntent(minimumTotal, "MIN", false, false), 1,
                            greedy.toolResults(), greedy.warnings(), evidenceIds);
                    build.put("title", "가능한 최소 구성");
                    build.put("summary", "현재 판매 중인 내부 자산으로 구성 가능한 가장 저렴한 조합입니다. 그래픽카드는 제외되어 있습니다.");
                    if (!satisfiesBudgetMode(build, budgetWon, budgetMode)
                            || hasBlockingToolFailure(objectMaps(build.get("toolResults")))) {
                        return List.of();
                    }
                    warnings.add("예산에 근접한 조합을 내부 자산으로 구성하지 못해, 구성 가능한 범위에서 예산 이하 최대 조합을 추천합니다.");
                    if (guardStats != null) {
                        guardStats.routeFallbackUsed = true;
                    }
                    return List.of(build);
                }
            }
            return List.of();
        }
        List<Map<String, Object>> builds = new ArrayList<>(byComposition.values());
        // 카드 순서는 가격 비교가 쉽도록 유지하되 티어/라벨은 각 조합의 1000점 평가로 이미 결정됐다.
        builds.sort(java.util.Comparator.comparingInt(build -> {
            Integer total = numberValue(build.get("totalPrice"));
            return total == null ? 0 : total;
        }));
        int bestTotal = builds.stream()
                .map(build -> numberValue(build.get("totalPrice")))
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .max()
                .orElse(0);
        if (!minimumFloor && bestTotal < Math.floor(budgetWon * TARGET_BUDGET_BAND_LOWER)) {
            warnings.add("예산에 근접한 조합을 내부 자산으로 구성하지 못해, 구성 가능한 범위에서 예산 이하 최대 조합을 추천합니다.");
        }
        if (guardStats != null) {
            guardStats.routeFallbackUsed = true;
        }
        return builds.stream().limit(3).toList();
    }

    // 카테고리별 예산 비중 — 그리디 초기 배분 기준
    private static final Map<String, Double> BUDGET_SHARE_WITH_GPU = Map.of(
            "CPU", 0.20, "MOTHERBOARD", 0.11, "RAM", 0.08, "GPU", 0.33,
            "STORAGE", 0.08, "PSU", 0.07, "CASE", 0.06, "COOLER", 0.07);
    private static final Map<String, Double> BUDGET_SHARE_NO_GPU = Map.of(
            "CPU", 0.32, "MOTHERBOARD", 0.18, "RAM", 0.14, "STORAGE", 0.14, "PSU", 0.11, "CASE", 0.11);
    private static final List<String> GREEDY_PICK_ORDER =
            List.of("CPU", "MOTHERBOARD", "RAM", "COOLER", "GPU", "PSU", "CASE", "STORAGE");
    private static final List<String> GREEDY_UPGRADE_ORDER = List.of("GPU", "CPU", "STORAGE", "RAM");

    /**
     * 타깃 예산에 근접한 조합 1개를 그리디로 구성한다.
     * 조합 DFS는 소켓 비호환 조합마다 Tool 검증(SQL)을 반복해 수십 초가 걸렸다 —
     * 여기서는 비중 배분 + 호환 프리필터로 후보를 만들고 Tool 검증은 1~4회만 수행한다.
     */
    private List<Map<String, Object>> singleTargetLadderBuilds(
            int targetBudget,
            String budgetMode,
            int displayBudgetWon,
            List<String> evidenceIds
    ) {
        if (targetBudget <= 0) {
            return List.of();
        }
        boolean includeGpu = targetBudget >= 1_000_000;
        Optional<GreedyBuild> build = greedyTargetBuild(targetBudget, targetBudget, includeGpu);
        if (build.isEmpty()) {
            return List.of();
        }
        GreedyBuild greedy = build.get();
        // 카드에 노출하는 예산/모드: TARGET은 사용자 명시 예산 그대로, 그 외(MAX/완화)는 기존처럼
        // 사다리 타깃 예산을 MAX로 표기한다.
        boolean targetBand = "TARGET".equals(budgetMode);
        List<String> displayWarnings = new ArrayList<>(greedy.warnings());
        List<Map<String, Object>> displayToolResults = targetBand
                ? toolResults(greedy.parts(), displayBudgetWon, displayWarnings)
                : greedy.toolResults();
        Map<String, Object> map = budgetFallbackBuildMap(
                TIERS.get(1),
                greedy.parts(),
                targetBand
                        ? new BudgetIntent(displayBudgetWon, "TARGET", false, false)
                        : new BudgetIntent(targetBudget, "MAX", false, false),
                2,
                displayToolResults,
                displayWarnings,
                evidenceIds
        );
        if (!satisfiesBudgetMode(map, displayBudgetWon, budgetMode)
                || hasBlockingToolFailure(objectMaps(map.get("toolResults")))) {
            return List.of();
        }
        return List.of(map);
    }

    private record GreedyBuild(List<PartCandidate> parts, List<Map<String, Object>> toolResults, List<String> warnings) {
    }

    private Optional<GreedyBuild> greedyTargetBuild(int targetBudget, int poolUpperBound, boolean includeGpu) {
        Map<String, Double> shares = includeGpu ? BUDGET_SHARE_WITH_GPU : BUDGET_SHARE_NO_GPU;
        LinkedHashMap<String, List<PartCandidate>> pools = new LinkedHashMap<>();
        for (String category : fallbackCategories(includeGpu, includeGpu)) {
            List<PartCandidate> pool = nearBudgetPartCandidates(category, 8, poolUpperBound);
            if (pool.isEmpty()) {
                return Optional.empty();
            }
            pools.put(category, pool);
        }

        LinkedHashMap<String, PartCandidate> chosen = new LinkedHashMap<>();
        for (String category : GREEDY_PICK_ORDER) {
            List<PartCandidate> pool = pools.get(category);
            if (pool == null) {
                continue;
            }
            List<PartCandidate> filtered = compatibleCandidates(pool, category, chosen);
            if (filtered.isEmpty()) {
                filtered = pool;
            }
            int shareBudget = (int) Math.floor(targetBudget * shares.getOrDefault(category, 0.05));
            chosen.put(category, pickNearestPrice(filtered, shareBudget));
        }

        // 예산 초과 시 가장 큰 절감이 가능한 카테고리부터 한 단계씩 하향
        for (int guard = 0; guard < 32 && greedyTotal(chosen) > targetBudget; guard += 1) {
            if (!shiftOneStep(pools, chosen, targetBudget, false)) {
                return Optional.empty();
            }
        }
        if (greedyTotal(chosen) > targetBudget) {
            return Optional.empty();
        }
        // 남은 예산은 GPU→CPU→저장장치→램 순으로 상향해 타깃에 근접시킨다
        for (int guard = 0; guard < 32; guard += 1) {
            if (!shiftOneStep(pools, chosen, targetBudget, true)) {
                break;
            }
        }

        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> toolResults = toolResults(new ArrayList<>(chosen.values()), targetBudget, warnings);
        for (int attempt = 0; attempt < 3 && hasBlockingToolFailure(toolResults); attempt += 1) {
            if (!repairBlockingFailure(pools, chosen, toolResults, targetBudget)) {
                return Optional.empty();
            }
            warnings = new ArrayList<>();
            toolResults = toolResults(new ArrayList<>(chosen.values()), targetBudget, warnings);
        }
        if (hasBlockingToolFailure(toolResults)) {
            return Optional.empty();
        }
        warnings.addAll(toolWarnings(toolResults));
        return Optional.of(new GreedyBuild(new ArrayList<>(chosen.values()), toolResults, warnings));
    }

    // upgrade=false: 예산 초과 해소(최대 절감 스왑), upgrade=true: 예산 내 최대 상향(우선순위 카테고리)
    private boolean shiftOneStep(
            Map<String, List<PartCandidate>> pools,
            LinkedHashMap<String, PartCandidate> chosen,
            int targetBudget,
            boolean upgrade
    ) {
        List<String> categories = upgrade ? GREEDY_UPGRADE_ORDER : new ArrayList<>(chosen.keySet());
        String bestCategory = null;
        PartCandidate bestCandidate = null;
        long bestDelta = 0;
        for (String category : categories) {
            PartCandidate current = chosen.get(category);
            List<PartCandidate> pool = pools.get(category);
            if (current == null || pool == null) {
                continue;
            }
            int currentIndex = pool.indexOf(current);
            int nextIndex = upgrade ? currentIndex + 1 : currentIndex - 1;
            while (nextIndex >= 0 && nextIndex < pool.size()) {
                PartCandidate candidate = pool.get(nextIndex);
                long delta = completionCandidatePrice(candidate) - completionCandidatePrice(current);
                LinkedHashMap<String, PartCandidate> trial = new LinkedHashMap<>(chosen);
                trial.put(category, candidate);
                boolean fitsBudget = !upgrade || greedyTotal(trial) <= targetBudget;
                if (fitsBudget && pairwiseCompatible(trial)) {
                    if (upgrade) {
                        // 상향은 우선순위 첫 후보를 즉시 적용
                        chosen.put(category, candidate);
                        return true;
                    }
                    if (delta < bestDelta) {
                        bestDelta = delta;
                        bestCategory = category;
                        bestCandidate = candidate;
                    }
                    break;
                }
                nextIndex = upgrade ? nextIndex + 1 : nextIndex - 1;
            }
        }
        if (!upgrade && bestCategory != null) {
            chosen.put(bestCategory, bestCandidate);
            return true;
        }
        return false;
    }

    // Tool FAIL 종류별 표적 교체: 전력→PSU 상향, 규격→케이스 상향, 호환→보드/쿨러/램 재선택
    private boolean repairBlockingFailure(
            Map<String, List<PartCandidate>> pools,
            LinkedHashMap<String, PartCandidate> chosen,
            List<Map<String, Object>> toolResults,
            int targetBudget
    ) {
        for (Map<String, Object> result : toolResults) {
            if (!"FAIL".equals(text(result.get("status")))) {
                continue;
            }
            String tool = text(result.get("tool"));
            List<String> targets = switch (firstText(tool, "")) {
                case "power" -> List.of("PSU", "GPU");
                case "size" -> List.of("CASE", "GPU", "COOLER");
                default -> List.of("MOTHERBOARD", "COOLER", "RAM");
            };
            for (String category : targets) {
                PartCandidate current = chosen.get(category);
                List<PartCandidate> pool = pools.get(category);
                if (current == null || pool == null) {
                    continue;
                }
                LinkedHashMap<String, PartCandidate> without = new LinkedHashMap<>(chosen);
                without.remove(category);
                for (PartCandidate candidate : compatibleCandidates(pool, category, without)) {
                    if (candidate == current) {
                        continue;
                    }
                    LinkedHashMap<String, PartCandidate> trial = new LinkedHashMap<>(chosen);
                    trial.put(category, candidate);
                    if (greedyTotal(trial) <= targetBudget && pairwiseCompatible(trial)) {
                        chosen.put(category, candidate);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static long greedyTotal(Map<String, PartCandidate> chosen) {
        return chosen.values().stream().mapToLong(BuildChatService::completionCandidatePrice).sum();
    }

    private static PartCandidate pickNearestPrice(List<PartCandidate> pool, int shareBudget) {
        PartCandidate best = pool.get(0);
        long bestDistance = Long.MAX_VALUE;
        for (PartCandidate candidate : pool) {
            long distance = Math.abs(completionCandidatePrice(candidate) - (long) shareBudget);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    // ToolCheckService의 blocking 규칙(소켓/메모리/쿨러/전력/규격)을 값싼 속성 비교로 선반영한다
    private static List<PartCandidate> compatibleCandidates(
            List<PartCandidate> pool,
            String category,
            Map<String, PartCandidate> chosen
    ) {
        return pool.stream().filter(candidate -> {
            LinkedHashMap<String, PartCandidate> trial = new LinkedHashMap<>(chosen);
            trial.put(category, candidate);
            return pairwiseCompatible(trial);
        }).toList();
    }

    private static boolean pairwiseCompatible(Map<String, PartCandidate> chosen) {
        PartCandidate cpu = chosen.get("CPU");
        PartCandidate motherboard = chosen.get("MOTHERBOARD");
        PartCandidate ram = chosen.get("RAM");
        PartCandidate cooler = chosen.get("COOLER");
        PartCandidate gpu = chosen.get("GPU");
        PartCandidate psu = chosen.get("PSU");
        PartCandidate pcCase = chosen.get("CASE");

        String cpuSocket = cpu == null ? null : firstAttributeText(cpu, "socket");
        String boardSocket = motherboard == null ? null : firstAttributeText(motherboard, "socket");
        if (cpuSocket != null && boardSocket != null && !cpuSocket.equalsIgnoreCase(boardSocket)) {
            return false;
        }
        String ramType = ram == null ? null : firstAttributeText(ram, "memoryType");
        String boardMemory = motherboard == null ? null : firstAttributeText(motherboard, "memoryType");
        if (ramType != null && boardMemory != null && !ramType.equalsIgnoreCase(boardMemory)) {
            return false;
        }
        if (cooler != null && cpuSocket != null && cooler.attributes().get("socketSupport") instanceof List<?> supports
                && !supports.isEmpty()
                && supports.stream().noneMatch(item -> cpuSocket.equalsIgnoreCase(String.valueOf(item)))) {
            return false;
        }
        Integer psuCapacity = psu == null ? null : firstAttributeNumber(psu, "capacityW");
        Integer gpuRequired = gpu == null ? null : firstAttributeNumber(gpu, "requiredSystemPowerW");
        if (psuCapacity != null && gpuRequired != null && psuCapacity < gpuRequired) {
            return false;
        }
        Integer gpuLength = gpu == null ? null : firstAttributeNumber(gpu, "lengthMm");
        Integer maxGpuLength = pcCase == null ? null : firstAttributeNumber(pcCase, "maxGpuLengthMm");
        if (gpuLength != null && maxGpuLength != null && maxGpuLength > 0 && gpuLength > maxGpuLength) {
            return false;
        }
        Integer coolerHeight = cooler == null ? null : firstAttributeNumber(cooler, "heightMm", "coolerHeightMm");
        Integer maxCoolerHeight = pcCase == null ? null : firstAttributeNumber(pcCase, "maxCpuCoolerHeightMm");
        if (coolerHeight != null && maxCoolerHeight != null && maxCoolerHeight > 0 && coolerHeight > maxCoolerHeight) {
            return false;
        }
        return true;
    }

    private static String buildItemsKey(Map<String, Object> build) {
        return objectMaps(build.get("items")).stream()
                .map(item -> item.get("partId") + ":" + item.get("quantity"))
                .sorted()
                .toList()
                .toString();
    }

    private void applyCompositeTier(
            Map<String, Object> build,
            List<ToolBuildPart> parts,
            List<Map<String, Object>> toolResults,
            int requestedBudget,
            boolean rewriteTitle
    ) {
        BuildEvaluationService.BuildEvaluation evaluation = buildEvaluationService.evaluateSnapshot(
                parts,
                toolResults,
                requestedBudget,
                null,
                null
        );
        Map<String, Object> compositeScore = evaluation.compositeScore();
        int score = numberValue(compositeScore.get("score"));
        String scoreLabel = firstText(text(compositeScore.get("label")), "검토 필요");
        Tier tier = score >= 850 ? TIERS.get(2) : score >= 750 ? TIERS.get(1) : TIERS.get(0);
        String cardLabel = score >= 850 ? "고성능" : score >= 750 ? "균형" : scoreLabel;

        build.put("tier", tier.id());
        build.put("label", cardLabel);
        build.put("tierLabel", scoreLabel);
        if (rewriteTitle) {
            build.put("title", scoreLabel + " 예산 맞춤 조합");
        }
        List<String> badges = new ArrayList<>(stringList(build.get("badges")));
        badges.removeIf(value -> "가성비형".equals(value) || "균형형".equals(value) || "고성능형".equals(value));
        badges.add(0, scoreLabel);
        build.put("badges", distinct(badges));
    }

    private Map<String, Object> budgetFallbackBuildMap(
            Tier tier,
            List<PartCandidate> parts,
            BudgetIntent rawBudgetIntent,
            int ramQuantity,
            List<Map<String, Object>> toolResults,
            List<String> warnings,
            List<String> evidenceIds
    ) {
        int totalPrice = totalPrice(parts, ramQuantity);
        List<Map<String, Object>> items = parts.stream()
                .map(part -> partItem(part, "명시 예산 기준 내부 자산 보조 추천", quantityForBudgetFallback(part, ramQuantity)))
                .toList();
        Map<String, Object> build = MockData.map(
                "id", "ai-engine-budget-fallback-" + tier.id() + "-" + Math.abs(items.hashCode()),
                "tier", tier.id(),
                "label", tier.label(),
                "title", tier.title() + " 예산 맞춤 조합",
                "summary", "명시 예산 범위를 우선해 현재 판매 중인 내부 자산과 자동 검증 기준으로 재구성했습니다.",
                "recommendedFor", List.of("명시 예산", "내부 자산", "자동 검증"),
                "totalPrice", totalPrice,
                "badges", List.of(tier.title(), rawBudgetIntent.mode(), "BUDGET_GUARD"),
                "budgetWon", rawBudgetIntent.budget(),
                "budgetLabel", formatBudgetLabel(rawBudgetIntent.budget()),
                "tierLabel", tier.title(),
                "appliedPartCategories", List.of(),
                "items", items,
                "toolResults", toolResults,
                "warnings", distinct(warnings),
                "confidence", confidence(toolResults, warnings),
                "evidenceIds", evidenceIds == null ? List.of() : evidenceIds
        );
        applyCompositeTier(
                build,
                parts.stream()
                        .map(part -> toolPart(part, quantityForBudgetFallback(part, ramQuantity)))
                        .toList(),
                toolResults,
                rawBudgetIntent.budget(),
                true
        );
        return build;
    }

    private static boolean hasBlockingToolFailure(List<Map<String, Object>> toolResults) {
        return toolResults.stream()
                .anyMatch(result -> "FAIL".equals(text(result.get("status"))));
    }

    private static boolean containsAnyNormalized(String normalized, String... keywords) {
        for (String keyword : keywords) {
            if (normalized.contains(normalizeCommand(keyword))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeCommand(String message) {
        return message == null ? "" : message.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    static Integer parseCapacityGb(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        // TB 표기는 1TB=1000GB로 환산해 용량 해상에 태운다("4TB"→4000GB).
        Matcher tb = CAPACITY_TB_PATTERN.matcher(normalized);
        if (tb.find()) {
            return Integer.parseInt(tb.group(1)) * 1000;
        }
        Matcher matcher = CAPACITY_GB_PATTERN.matcher(normalized);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
    }

    private List<Map<String, Object>> toolResults(List<PartCandidate> parts, int budgetWon, List<String> warnings) {
        return toolResults(parts, Map.of(), budgetWon, warnings);
    }

    // 드래프트 기반 경로는 수량이 실재하므로 검증에도 반영한다(예: RAM 스틱 수·전력 합산).
    // quantities는 publicId(없으면 name) → 수량 맵이다. 추천 부품에 명시 수량이 없으면 응답 카드와
    // 동일한 기본 수량을 사용해 Tool 통과 카드가 적용 후 FAIL로 뒤집히지 않게 한다.
    private List<Map<String, Object>> toolResults(List<PartCandidate> parts, Map<String, Integer> quantities, int budgetWon, List<String> warnings) {
        try {
            List<ToolBuildPart> toolParts = parts.stream()
                    .map(part -> toolPart(part, quantities.getOrDefault(
                            part.publicId() == null ? part.name() : part.publicId(),
                            defaultQuantity(part))))
                    .toList();
            return ToolApplicabilityPolicy.applicableToolResults(
                    toolCheckService.checkBuild(toolParts, budgetWon),
                    toolParts
            );
        } catch (RuntimeException error) {
            log.warn("Tool check failed while preparing build chat recommendation", error);
            warnings.add("자동 검증을 완료하지 못해 검증 결과 없이 추천을 표시합니다.");
            return List.of();
        }
    }

    private List<String> toolWarnings(List<Map<String, Object>> toolResults) {
        return toolResults.stream()
                .filter(result -> !"PASS".equals(text(result.get("status"))))
                .map(result -> text(result.get("summary")))
                .filter(Objects::nonNull)
                .toList();
    }

    private String confidence(List<Map<String, Object>> toolResults, List<String> warnings) {
        if (!warnings.isEmpty() && toolResults.isEmpty()) {
            return "LOW";
        }
        boolean hasFail = toolResults.stream().anyMatch(result -> "FAIL".equals(text(result.get("status"))));
        if (hasFail) {
            return "LOW";
        }
        boolean hasWarn = toolResults.stream().anyMatch(result -> "WARN".equals(text(result.get("status"))));
        return hasWarn ? "MEDIUM" : "HIGH";
    }

    // 예산 근접 탐색용 후보 풀: 저가 N개 + (상한 이하) 고가 N개 유니언을 가격 오름차순으로.
    // 조합 탐색기의 가지치기가 오름차순 정렬을 가정하므로 정렬을 유지해야 한다.
    private List<PartCandidate> nearBudgetPartCandidates(String category, int limit, int upperBound) {
        List<PartCandidate> cheap = pricePartCandidates(category, limit);
        List<PartCandidate> expensive = topPricePartCandidates(category, limit, upperBound);
        LinkedHashMap<String, PartCandidate> merged = new LinkedHashMap<>();
        for (PartCandidate candidate : cheap) {
            merged.put(candidate.publicId(), candidate);
        }
        for (PartCandidate candidate : expensive) {
            merged.putIfAbsent(candidate.publicId(), candidate);
        }
        return merged.values().stream()
                .sorted(java.util.Comparator.comparingInt(PartCandidate::price))
                .toList();
    }

    // GPU/쿨러 제외 기본 구성의 최저 조합 가격 — 예산 미달 고지용
    private int minimumBuildTotal() {
        int total = 0;
        for (String category : fallbackCategories(false, false)) {
            List<PartCandidate> cheapest = pricePartCandidates(category, 1);
            if (cheapest.isEmpty()) {
                return 0;
            }
            total += Math.max(0, cheapest.get(0).price() == null ? 0 : cheapest.get(0).price());
        }
        return total;
    }

    private List<PartCandidate> topPricePartCandidates(String category, int limit, int upperBound) {
        if (category == null) {
            return List.of();
        }
        return jdbcTemplate.queryForList("""
                        SELECT id AS internal_id,
                               public_id::text AS id,
                               category,
                               name,
                               manufacturer,
                               price,
                               attributes
                        FROM parts
                        WHERE category = ?
                          AND status = 'ACTIVE'
                          AND deleted_at IS NULL
                          AND price IS NOT NULL
                          AND price <= ?
                        ORDER BY price DESC, name ASC
                        LIMIT ?
                        """, category, upperBound, Math.max(1, limit))
                .stream()
                .map(this::partCandidate)
                .toList();
    }

    private List<PartCandidate> pricePartCandidates(String category, int limit) {
        if (category == null) {
            return List.of();
        }
        return jdbcTemplate.queryForList("""
                        SELECT id AS internal_id,
                               public_id::text AS id,
                               category,
                               name,
                               manufacturer,
                               price,
                               attributes
                        FROM parts
                        WHERE category = ?
                          AND status = 'ACTIVE'
                          AND deleted_at IS NULL
                          AND price IS NOT NULL
                        ORDER BY price ASC, name ASC
                        LIMIT ?
                        """, category, Math.max(1, limit))
                .stream()
                .map(this::partCandidate)
                .toList();
    }

    private static List<String> fallbackCategories(boolean includeGpu, boolean includeCooler) {
        List<String> categories = new ArrayList<>(List.of("CPU", "MOTHERBOARD", "RAM", "STORAGE", "PSU", "CASE"));
        if (includeGpu) {
            categories.add(3, "GPU");
        }
        if (includeCooler) {
            categories.add("COOLER");
        }
        return categories;
    }

    private PartCandidate partCandidate(Map<String, Object> row) {
        return new PartCandidate(
                longValue(row.get("internal_id")),
                DbValueMapper.string(row, "id"),
                DbValueMapper.string(row, "category"),
                DbValueMapper.string(row, "name"),
                DbValueMapper.string(row, "manufacturer"),
                DbValueMapper.integer(row, "price"),
                objectMap(DbValueMapper.json(row, "attributes", Map.of()))
        );
    }

    private Map<String, Object> partItem(PartCandidate part, String fallbackNote, int quantity) {
        return MockData.map(
                "partId", part.publicId(),
                "category", part.category(),
                "name", part.name(),
                "manufacturer", part.manufacturer(),
                "quantity", quantity,
                "price", part.price(),
                "note", firstText(text(part.attributes().get("shortSpec")), fallbackNote)
        );
    }

    private static ToolBuildPart toolPart(PartCandidate part, Integer quantity) {
        return new ToolBuildPart(
                part.internalId(),
                part.publicId(),
                part.category(),
                part.name(),
                part.manufacturer(),
                part.price(),
                part.attributes(),
                quantity == null || quantity < 1 ? 1 : quantity
        );
    }

    private static String answerType(AiChatIntent intent) {
        return switch (intent) {
            case FULL_BUILD_RECOMMEND -> "BUDGET";
            case PART_RECOMMEND, BUILD_MODIFY -> "PART";
            case PRICE_ALERT_HELP, SUPPORT_GUIDANCE, EXPLAIN, ASK_FOLLOW_UP -> "GENERAL";
        };
    }

    /**
     * Full-build recommendations target two installed memory modules, not two retail packages.
     * A 2-DIMM kit therefore has quantity 1 while a single-DIMM product has quantity 2.
     */
    private static int defaultQuantity(PartCandidate part) {
        if (part == null || !"RAM".equals(part.category())) {
            return 1;
        }
        return ramPackageQuantity(part, 2);
    }

    private static int ramPackageQuantity(PartCandidate part, int desiredModules) {
        Integer configuredModuleCount = part == null ? null : numberValue(part.attributes().get("moduleCount"));
        int modulesPerPackage = configuredModuleCount == null || configuredModuleCount < 1 ? 1 : configuredModuleCount;
        int normalizedDesiredModules = Math.max(1, Math.min(8, desiredModules));
        return Math.max(1, Math.min(4, (normalizedDesiredModules + modulesPerPackage - 1) / modulesPerPackage));
    }

    private static int quantityForBudgetFallback(PartCandidate part, int ramQuantity) {
        return "RAM".equals(part.category()) ? ramPackageQuantity(part, ramQuantity) : defaultQuantity(part);
    }

    private static boolean hasRawHardPartConstraint(String message) {
        String normalized = message == null ? "" : message.toLowerCase(Locale.ROOT);
        String compact = normalizeCommand(message);
        // 부정 문맥("RTX 5090 말고 가성비로")에서는 모델 키워드가 잡혀도 하드제약으로 승격하지 않는다 —
        // 예산 완화 폴백을 막지 않아 대체 조합을 만들 수 있어야 한다. 예산 금액 파싱(serverFact)은
        // budgetIntent에서 그대로 유지되고, 여기서는 '하드제약 여부' 판정만 부정 문맥에서 내린다.
        if (hasRawNegatedPartConstraint(message)) {
            return false;
        }
        String category = detectPartCategory(message);
        boolean explicitInclusion = category != null
                && containsAnyNormalized(compact, "포함", "들어간", "들어가는", "장착", "로구성", "로맞춰");
        boolean manufacturerBoundPart = category != null
                && containsAnyNormalized(compact,
                        "asus", "msi", "gigabyte", "기가바이트", "asrock", "애즈락",
                        "amd", "라이젠", "intel", "인텔", "lianli", "리안리", "corsair", "커세어",
                        "samsung", "삼성", "wd", "western digital", "시게이트", "seagate");
        boolean quantitativePartConstraint = category != null
                && (CAPACITY_GB_PATTERN.matcher(normalized).find()
                        || WATT_PATTERN.matcher(normalized).find()
                        || normalized.matches(".*\\d+\\s*(?:tb|테라(?:바이트)?).*"));
        boolean explicitMemoryConstraint = containsAnyNormalized(compact, "ddr5", "ddr4")
                && CAPACITY_GB_PATTERN.matcher(normalized).find();
        return EXPLICIT_GPU_MODEL.matcher(normalized).find()
                || EXPLICIT_CPU_MODEL.matcher(normalized).find()
                || explicitInclusion
                || manufacturerBoundPart
                || quantitativePartConstraint
                || explicitMemoryConstraint
                || containsAnyNormalized(compact, "정품멀티팩", "리안리216", "lianli216");
    }

    private static boolean hasRawNegatedPartConstraint(String message) {
        String compact = normalizeCommand(message);
        return containsAnyNormalized(compact, "말고", "빼고", "빼", "대신", "제외", "아닌", "말구", "없는", "없이");
    }

    private static String formatBudgetLabel(int budgetWon) {
        return budgetWon % 10_000 == 0 ? (budgetWon / 10_000) + "만원" : String.format("%,d원", budgetWon);
    }

    private static int totalPrice(List<PartCandidate> parts, int ramQuantity) {
        return parts.stream()
                .mapToInt(part -> (part.price() == null ? 0 : part.price()) * quantityForBudgetFallback(part, ramQuantity))
                .sum();
    }

    private static List<String> distinct(List<String> values) {
        return values.stream()
                .filter(Objects::nonNull)
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))
                .stream()
                .toList();
    }

    private static String requireText(Object value, String message) {
        String text = text(value);
        if (text == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
        return text;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isBlank() || "null".equalsIgnoreCase(text) ? null : text;
    }

    private static String firstText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static Integer numberValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = text(value);
        if (text == null) {
            return null;
        }
        return Integer.parseInt(text.replace(",", ""));
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return value == null ? null : Long.valueOf(value.toString());
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(BuildChatService::text)
                    .filter(Objects::nonNull)
                    .toList();
        }
        return List.of();
    }

    private static List<Map<String, Object>> objectMaps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            result.add(objectMap(item));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, mapValue) -> result.put(String.valueOf(key), mapValue));
            return result;
        }
        return Map.of();
    }

    private record Tier(String id, String label, String title) {
    }

    private record CategoryKeywords(String category, List<String> keywords) {
    }

    public record BudgetIntent(Integer budget, String mode, boolean explicitHardConstraint, boolean negatedPartConstraint) {
        static BudgetIntent empty() {
            return new BudgetIntent(null, "UNSPECIFIED", false, false);
        }

        boolean hasBudget() {
            return budget != null && budget > 0;
        }
    }

    private static final class BuildChatGuardStats {
        int budgetGuardDropped;
        int blockingFailDropped;
        boolean routeFallbackUsed;

        static BuildChatGuardStats empty() {
            return new BuildChatGuardStats();
        }
    }

    private record PartCandidate(
            Long internalId,
            String publicId,
            String category,
            String name,
            String manufacturer,
            Integer price,
            Map<String, Object> attributes
    ) {
    }
}
