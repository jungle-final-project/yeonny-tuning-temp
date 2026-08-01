package com.buildgraph.prototype.quote.build.chat.intent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
/* 서버에서만 확정할 수 있는 UI 명령을 분류한다. 자연어 의도는 QuoteAgent의 LLM 계층에 맡긴다. */
public class BuildChatIntentRouter {
    private static final List<LocationCategoryKeywords> LOCATION_CATEGORIES = List.of(
            new LocationCategoryKeywords("MOTHERBOARD", List.of("메인보드", "마더보드", "motherboard")),
            new LocationCategoryKeywords("COOLER", List.of("쿨러", "cooler", "수랭", "공랭")),
            new LocationCategoryKeywords("STORAGE", List.of("m.2", "m2슬롯", "ssd", "스토리지", "저장장치", "nvme")),
            new LocationCategoryKeywords("PSU", List.of("파워", "psu", "전원공급장치", "전원공급")),
            new LocationCategoryKeywords("CASE", List.of("케이스", "case")),
            new LocationCategoryKeywords("GPU", List.of("그래픽카드", "그래픽 카드", "글카", "지피유", "gpu", "vga")),
            new LocationCategoryKeywords("CPU", List.of("씨피유", "씨퓨", "cpu", "프로세서")),
            new LocationCategoryKeywords("RAM", List.of("dimm", "메모리", "memory", "ram", "램"))
    );

    public BuildChatIntentDecision decide(Map<String, Object> request, String message) {
        Map<String, Object> body = request == null ? Map.of() : request;
        String normalized = normalize(message);

        String historyMode = draftHistoryMode(body, normalized);
        if (historyMode != null) {
            return decision(BuildChatIntent.OPEN_DRAFT_HISTORY, "FAST_DRAFT_HISTORY", List.of(historyMode), List.of());
        }

        List<String> targetCategories = boardLocationCategories(body, normalized);
        if (!targetCategories.isEmpty()) {
            return decision(BuildChatIntent.LOCATE_BOARD_PART, "FAST_BOARD_FOCUS", List.of(), targetCategories);
        }

        return decision(BuildChatIntent.UNSUPPORTED, "LLM", List.of(), List.of());
    }

    private static String draftHistoryMode(Map<String, Object> body, String normalized) {
        Map<String, Object> uiContext = objectMap(body.get("uiContext"));
        if (!"SELF_QUOTE".equalsIgnoreCase(text(uiContext.get("surface")))
                || !hasCapability(uiContext, "QUOTE_DRAFT_HISTORY")) {
            return null;
        }
        if (containsAny(normalized, "방금전으로돌", "직전으로돌", "이전견적으로돌", "과거견적으로돌", "견적복원", "되돌려")) {
            return "RESTORE_CONFIRM";
        }
        if (containsAny(normalized, "이전견적과비교", "과거견적과비교", "방금전과비교", "변경전과비교", "견적변경비교")) {
            return "COMPARE";
        }
        if (containsAny(normalized, "변경기록", "견적기록", "과거견적", "이전견적", "견적히스토리", "변경내역")) {
            return "LIST";
        }
        return null;
    }

    private static List<String> boardLocationCategories(Map<String, Object> body, String normalized) {
        Map<String, Object> uiContext = objectMap(body.get("uiContext"));
        if (!"SELF_QUOTE".equalsIgnoreCase(text(uiContext.get("surface")))
                || !hasCapability(uiContext, "BOARD_PART_FOCUS")
                || !containsAny(normalized, "어디", "위치", "꽂", "장착", "표시", "보여")) {
            return List.of();
        }

        List<String> categories = new ArrayList<>();
        for (LocationCategoryKeywords entry : LOCATION_CATEGORIES) {
            if (entry.keywords().stream().map(BuildChatIntentRouter::normalize).anyMatch(normalized::contains)) {
                categories.add(entry.category());
            }
        }
        return List.copyOf(categories);
    }

    private static boolean hasCapability(Map<String, Object> uiContext, String expected) {
        return stringList(uiContext.get("capabilities")).stream()
                .anyMatch(capability -> expected.equalsIgnoreCase(capability));
    }

    private static BuildChatIntentDecision decision(
            BuildChatIntent intent,
            String preferredPath,
            List<String> reasons,
            List<String> targetCategories
    ) {
        String targetCategory = targetCategories.isEmpty() ? null : targetCategories.get(0);
        return new BuildChatIntentDecision(
                intent, "HIGH", "NONE", targetCategory, null, preferredPath,
                "NONE", null, reasons, targetCategories
        );
    }

    private static String normalize(Object value) {
        return value == null ? "" : value.toString().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static boolean containsAny(String normalized, String... needles) {
        for (String needle : needles) {
            if (normalized.contains(normalize(needle))) {
                return true;
            }
        }
        return false;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = value.toString().trim();
        return result.isEmpty() ? null : result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(BuildChatIntentRouter::text).filter(java.util.Objects::nonNull).toList();
    }

    private record LocationCategoryKeywords(String category, List<String> keywords) {
    }
}
