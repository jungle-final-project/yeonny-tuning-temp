package com.buildgraph.prototype.recommendation.engine.partvector;

import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Service
public class PartVectorCalculator {

    private final PartVectorQuery partVectorQuery;

    public PartVectorCalculator(
            PartVectorQuery partVectorQuery
    ) {
        this.partVectorQuery = partVectorQuery;
    }

    @Transactional
    public Integer recalculateAll() {
        /* 1. DB에서 쿼리로 모든 부품 가져오기
           2. 가져온 부품을 품목별로 분류하기
           3. 정규화 계산이 될 백터를 저장할 객체 생성 */
        List<Map<String, Object>> parts = partVectorQuery.findAllVectorSources();
        Map<String, List<Map<String, Object>>> partsByCategory = groupByCategory(parts);
        List<Map<String, Object>> normalizedVectors = new ArrayList<>();

        /* 품목별 원시 벡터를 계산 => 차원별 정규화 하기 */
        for (Map.Entry<String, List<Map<String, Object>>> entry : partsByCategory.entrySet()) {
            String category = entry.getKey();
            List<Map<String, Object>> categoryParts = entry.getValue();

            /* raw 백터값을 구한 후 => 정규화를 수행 */
            List<Map<String, Object>> rawVectors = calculateRawVectors(category, categoryParts);
            List<Map<String, Object>> refinedVectors = normalizeRawVectors(rawVectors);
            normalizedVectors.addAll(refinedVectors);
        }

        /* 제외된 상품의 과거 벡터가 남지 않도록 전체 교체한다 */
        partVectorQuery.deleteAll();
        return partVectorQuery.saveAll(normalizedVectors);
    }

    /* ==== 보조 함수들 ==== */
    /* 품목별로 부품의 백터 데이터를 묶어서 객체를 반환한다 */
    private Map<String, List<Map<String, Object>>> groupByCategory(
            List<Map<String, Object>> parts
    ) {
        return parts.stream()
                .collect(Collectors.groupingBy(
                        part -> String.valueOf(part.get("category")),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));
    }

    /* 사실상 caculateRawVectors가 수행한 것을 list 형태로 묶어서 반환 */
    private List<Map<String, Object>> calculateRawVectors(
            String category,
            List<Map<String, Object>> parts
    ) {
        return parts.stream()
                .map(part -> calculateRawVector(category, part))
                .toList();
    }

    /* 품목별 "단일 부품"의 백터 연산을 수행한다
       해당 백터는 DB에서 가져온 후 개별 요소로 계산을 수행한 것이다.
       ... 따라서 추후 정규화가 필요

       반환 형태는 다음과 같다.. 예시:
       {
           "part_id": 15자리 문자열,
           "category": "CPU",
           "performance": 58200.0,
           "parallelism": 24.0,
           "powerEfficiency": 431.1,
           "value": 0.129
       } */
    private Map<String, Object> calculateRawVector(
            String category,
            Map<String, Object> part
    ) {
        /* 진입부: util로 들어가 품목별로 raw 백터를 산출한다 */
        Map<String, Object> dimensions =
                PartVectorCalculatorUtil.calculateRawVector(category, part);

        Map<String, Object> rawVector = new LinkedHashMap<>();
        rawVector.put("part_id", part.get("part_id"));
        rawVector.put("category", category);
        rawVector.putAll(dimensions);

        return rawVector;
    }

    /* 정규화 수행 함수 */
    private List<Map<String, Object>> normalizeRawVectors(
            List<Map<String, Object>> rawVectors
    ) {
        /* 해당 품목의 각 차원명을 뽑아낸다 */
        List<String> dimensions = rawVectors.get(0)
                .entrySet()
                .stream()
                .filter(entry -> !"part_id".equals(entry.getKey()))
                .filter(entry -> !"category".equals(entry.getKey()))
                .filter(entry -> entry.getValue() instanceof Number)
                .map(Map.Entry::getKey)
                .toList();

        /* 각 차원 별 최대 - 최소 뽑은 후 정규화 기준을 삼는다 */
        Map<String, double[]> ranges = new LinkedHashMap<>();

        for (String dimension : dimensions) {
            DoubleSummaryStatistics statistics = rawVectors.stream()
                    .mapToDouble(vector ->
                            ((Number) vector.get(dimension)).doubleValue()
                    )
                    .summaryStatistics();

            ranges.put(
                    dimension,
                    new double[]{
                            statistics.getMin(),
                            statistics.getMax()
                    }
            );
        }

        /* 정규화할 객체를 넣는 빈 백터 객체 만들기 */
        List<Map<String, Object>> normalizedVectors = new ArrayList<>();

        for (Map<String, Object> rawVector : rawVectors) {
            Map<String, Object> normalizedVector = new LinkedHashMap<>();

            /* 정규화 백터 담을 빈 객체 만들기 */
            normalizedVector.put("part_id", rawVector.get("part_id"));
            normalizedVector.put("category", rawVector.get("category"));

            for (String dimension : dimensions) {
                double rawValue = ((Number) rawVector.get(dimension)).doubleValue();
                double[] range = ranges.get(dimension);

                /* 해당 차원을 기준으로 최대-최소 => 정규화 값을 넣는다 */
                normalizedVector.put(
                        dimension,
                        normalize(rawValue, range[0], range[1])
                );
            }

            normalizedVectors.add(normalizedVector);
        }

        return normalizedVectors;
    }

    /* 최대 - 최소값 대비로 현재 값을 산출 */
    private double normalize(
            double value,
            double min,
            double max
    ) {
        if (Double.compare(min, max) == 0) {
            return 0.5;
        }

        return (value - min) / (max - min);
    }
}
