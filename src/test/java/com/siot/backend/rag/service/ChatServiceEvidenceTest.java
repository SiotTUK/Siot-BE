package com.siot.backend.rag.service;

import com.siot.backend.rag.ai.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** CB-12·CB-17: 근거·출처로 쓸 조각 고르기 */
class ChatServiceEvidenceTest {

    private static RetrievedChunk chunk(long id, double relevance) {
        return new RetrievedChunk(id, "x", 1, 1, "문서" + id, null, relevance);
    }

    @Test
    void dropsChunksFarBelowTheBestOne() {
        // 주민세 질문: 생활안내 0.749·0.709, 다른 주제의 체류 매뉴얼 0.627
        List<RetrievedChunk> chunks = List.of(chunk(1, 0.749), chunk(2, 0.709), chunk(3, 0.627));
        assertThat(ChatService.evidence(chunks, 0.6, 0.1)).extracting(RetrievedChunk::chunkId).containsExactly(1L, 2L);
    }

    @Test
    void keepsTheMinimumRelevance() {
        List<RetrievedChunk> chunks = List.of(chunk(1, 0.65), chunk(2, 0.59));
        assertThat(ChatService.evidence(chunks, 0.6, 0.1)).extracting(RetrievedChunk::chunkId).containsExactly(1L);
        assertThat(ChatService.evidence(List.of(chunk(1, 0.55)), 0.6, 0.1)).isEmpty();
        assertThat(ChatService.evidence(List.of(), 0.6, 0.1)).isEmpty();
    }

    @Test
    void marginOfOneKeepsEveryChunkAboveTheMinimum() {
        List<RetrievedChunk> chunks = List.of(chunk(1, 0.95), chunk(2, 0.61));
        assertThat(ChatService.evidence(chunks, 0.6, 1.0)).hasSize(2);
    }
}
