package com.buildgraph.prototype.recommendation.engine.matching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.buildgraph.prototype.recommendation.engine.matching.dto.PartMatchConstraint;

import lombok.RequiredArgsConstructor;


@Service
@RequiredArgsConstructor
public class PartMatchService {

    private final PartMatchQuery query;
    private final PartMatchGreedyBuilder greedyBuilder;
    private final PartMatchUserVector userPrefVector;
    private final PartMatchConstraintResolver constraintResolver;

    /* Ai Agent로부터 호출되는 "풀 견적" 함수 */
    public List<Map<String, Object>> matchFullBuild(
            int budget,
            List<Map<String, Object>> constraints,
            List<Map<String, Object>> preferences
    ) {
        /* 1. 품목별 사용자 벡터 생성
           2. 제약조건 필터링 하기 - 1: json을 객체화
                                - 2: 객체 기준 DB에서 실제 정보 가져오기(필터링 1차)
                                - 3:
           3. 부품 벡터와 내적 계산 */
        Map<String, Map<String, Double>> userVectors = userPrefVector.buildUserVectors(preferences);
        List<PartMatchConstraint> normalizedConstraints = constraintResolver.normalize(constraints);
        List<Map<String, Object>> partVectors = constraintResolver.primaryFilter(normalizedConstraints);
        List<Map<String, Object>> scoredParts = scoreAllParts(partVectors, userVectors);

        /* 임시 출력 코드 */
        userVectors.forEach((category, vector) ->
            System.out.println(category + " 사용자 벡터: " + vector)
        );

        /* 조합 생성 및 검증 */
        return greedyBuilder.greedyBuildOrchestrator(
                scoredParts,
                budget
        );
    }

    /* 단일 카테고리 부품 추천 */
    public List<Map<String, Object>> matchParts(
            String category,
            Map<String, Object> requiredConstraint,
            List<Map<String, Object>> preferences,
            int limit
    ) {
        /* 순서는 풀 견적 생성과 유사하다:
           사용자 백터 생성 => 제약조건 기준 부품(백터) 조회 => 내적 연산 */
        Map<String, Double> userVector = userPrefVector.buildUserVector(
                category,
                preferences
        );
        List<Map<String, Object>> partVectors = query.findPartVectorsByCategory(
                category,
                requiredConstraint
        );

        /* 임시 출력 코드 */
        System.out.println(category + "용 사용자 벡터: " + userVector);

        /* 내적 점수가 높은 부품 반환 */
        List<Map<String, Object>> scoredParts = scoreParts(
                partVectors,
                userVector
        );

        return scoredParts.stream()
                .sorted(
                        Comparator.comparingDouble(
                                (Map<String, Object> part) ->
                                        ((Number) part.get("match_score")).doubleValue()
                        ).reversed()
                )
                .limit(limit)
                .toList();
    }

    /* 기존 견적에서 특정 부품 교체 => 검증하기 수행 */
    public Map<String, Object> matchReplacement(
            String category,
            List<Map<String, Object>> currentItems,
            Map<String, Object> requiredConstraint,
            List<Map<String, Object>> preferences,
            int budget
    ) {
        /* 사용자 백터와 부품(제약조건을 통과한) 백터를 구한다 */
        Map<String, Double> userVector = userPrefVector.buildUserVector(
                                                    category,
                                                    preferences
                                            );
        List<Map<String, Object>> partVectors = query.findPartVectorsByCategory(
                                                            category,
                                                            requiredConstraint
                                                    );

        /* 임시 출력 코드 */
        System.out.println(category + "용 사용자 벡터: " + userVector);
                  
        /* 내적 계산 구하기: 동시에 산출 점수 기준 내림차순 수행 */
        List<Map<String, Object>> scoredParts = scoreParts(
                partVectors,
                userVector
        ).stream()
            .sorted(Comparator.comparingDouble(
                    (Map<String, Object> part) ->
                            ((Number) part.get("match_score")).doubleValue()
            ).reversed())
            .limit(20)
            .toList();

        /* 이를 순차적으로 검증 수행 => 통과 발생 시: 즉시 반환 */
        return greedyBuilder.selectReplacement(
                category,
                currentItems,
                scoredParts,
                budget
        );
    }


    /* ==== 여기서 부터 보조 함수 ==== */
    /* 모든 부품의 내적 점수 계산 */
    private List<Map<String, Object>> scoreAllParts(
            List<Map<String, Object>> partVectors,
            Map<String, Map<String, Double>> userVectors
    ) {
        /* 내적 계산 완료시 넣을 빈 객체
           품목별로 분류를 진행한 부품들 */
        List<Map<String, Object>> scoredParts = new ArrayList<>();
        Map<String, List<Map<String, Object>>> partsByCategory =
                partVectors.stream()
                        .collect(Collectors.groupingBy(
                                part -> String.valueOf(part.get("category"))
                        ));


        /* 최대 8개 품목의 사용자 백터,
           부품 백터(list)을 내적하여 순서대로 정렬하여 제공한다 */
        for (Map.Entry<String, List<Map<String, Object>>> entry : partsByCategory.entrySet()) {
            String category = entry.getKey();
            Map<String, Double> userVector =
                    userVectors.get(category);

            scoredParts.addAll(
                    scoreParts(entry.getValue(), userVector)
            );
        }

        return scoredParts;
    }

    /* 실제 내적 계산을 수행하는 함수 */
    private List<Map<String, Object>> scoreParts(
            List<Map<String, Object>> partVectors,
            Map<String, Double> userVector
    ) {
        List<Map<String, Object>> scoredParts = new ArrayList<>();

        for (Map<String, Object> part : partVectors) {
            Map<?, ?> partVector = (Map<?, ?>) part.get("vector_values");
            double matchScore = 0.0;

            /* 부품별 내적 계산을 수행한다 */
            for (Map.Entry<String, Double> entry : userVector.entrySet()) {
                Object partScoreValue = partVector.get(entry.getKey());

                if (!(partScoreValue instanceof Number partScore)) {
                    throw new IllegalStateException(
                            "부품 벡터 차원이 없습니다: category="
                                    + part.get("category")
                                    + ", partId="
                                    + part.get("part_id")
                                    + ", dimension="
                                    + entry.getKey()
                    );
                }

                matchScore += entry.getValue() * partScore.doubleValue();
            }

            Map<String, Object> scoredPart = new LinkedHashMap<>(part);

            scoredPart.put("match_score", matchScore);
            scoredParts.add(scoredPart);
        }

        return scoredParts;
    }
}
