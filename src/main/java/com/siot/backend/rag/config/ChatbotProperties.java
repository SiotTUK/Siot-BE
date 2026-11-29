package com.siot.backend.rag.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 챗봇 검색·답변 설정.
 *
 * @param minRelevance 근거로 인정하는 최소 관련도 (1 - 코사인 거리). 가장 관련 높은 조각이 이보다 낮으면
 *                     답변을 만들지 않고 "자료에서 찾지 못했어요" 로 안내한다 (CB-12).
 *                     실제 문서가 적재되면 평가 세트(CB-01)로 다시 맞춘다.
 * @param relevanceMargin 같은 검색 결과의 가장 관련 높은 조각보다 이만큼 넘게 낮은 조각은 근거·출처에서 뺀다.
 *                     기준값만 겨우 넘은 다른 주제의 문서가 출처로 붙지 않게 한다. 1.0 이면 쓰지 않는다
 * @param topK         검색해서 관련도를 확인하는 조각 수
 * @param maxSources   답변 근거로 넘기고 화면에 출처로 표시하는 조각 수 (CB-17, 둘은 항상 같다)
 * @param maxQuestionLength 질문 최대 길이
 * @param historyTurns 이어지는 질문(CB-07)에 쓰는 최근 대화 턴 수 (질문+답변 = 1턴)
 */
@Validated
@ConfigurationProperties(prefix = "siot.chatbot")
public record ChatbotProperties(
        @DecimalMin("0.0") @DecimalMax("1.0") double minRelevance,
        @DecimalMin("0.0") @DecimalMax("1.0") double relevanceMargin,
        @Min(1) int topK,
        @Min(1) int maxSources,
        @Min(1) int maxQuestionLength,
        @Min(0) int historyTurns
) {
}
