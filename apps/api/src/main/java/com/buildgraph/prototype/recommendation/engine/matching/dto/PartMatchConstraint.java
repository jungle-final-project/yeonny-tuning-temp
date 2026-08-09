package com.buildgraph.prototype.recommendation.engine.matching.dto;

public record PartMatchConstraint(
        String scope,
        String field,
        String operator,
        Object value
) {
}
