package com.siot.backend.event.collect;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** BE #48: VARCHAR(255) 칸(행사명·장소·external_id)을 넘는 수집 원문 */
class EventTextsLengthTest {

    @Test
    void limitKeepsShortTextAndCutsLongText() {
        assertThat(EventTexts.limit(null)).isNull();
        assertThat(EventTexts.limit("시흥 갯골축제")).isEqualTo("시흥 갯골축제");
        assertThat(EventTexts.limit("가".repeat(255))).hasSize(255).doesNotContain("…");
        assertThat(EventTexts.limit("가".repeat(300))).hasSize(255).endsWith("…");
    }

    @Test
    void longExternalIdBecomesStableDistinctHash() {
        String shortId = "축제|2026-05-01";
        assertThat(EventTexts.externalId(shortId)).isEqualTo(shortId);

        String longA = "가".repeat(255) + "|2026-05-01";
        String longB = "가".repeat(255) + "|2026-05-02";
        assertThat(EventTexts.externalId(longA)).hasSize(64).isEqualTo(EventTexts.externalId(longA));
        assertThat(EventTexts.externalId(longA)).isNotEqualTo(EventTexts.externalId(longB));
    }

    @Test
    void collectedEventFitsColumns() {
        String longName = "가".repeat(255);
        CollectedEvent event = new CollectedEvent(longName + "|2026-05-01", longName, LocalDate.of(2026, 5, 1),
                LocalDate.of(2026, 5, 1), null, null, null, null, "장소, ".repeat(100), null, EventRegion.SIHEUNG);

        assertThat(event.externalId()).hasSize(64);
        assertThat(event.title()).isEqualTo(longName);
        assertThat(event.venue()).hasSize(255);
    }
}
