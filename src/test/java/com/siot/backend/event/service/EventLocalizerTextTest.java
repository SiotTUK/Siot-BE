package com.siot.backend.event.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** EVE-02 요금 안내: 지금 원문으로 만든 번역만 보여 주고, 아니면 한국어 원문 */
class EventLocalizerTextTest {

    private static EventLocalizer.Text translated(String priceInfo, Integer sourceRevision) {
        return new EventLocalizer.Text("Event", null, null, "en", true, priceInfo, sourceRevision);
    }

    @Test
    void usesTheTranslatedPriceMadeFromTheCurrentRevision() {
        assertThat(translated("KRW 100,000", 3).priceInfoOr("10만 원", 3)).isEqualTo("KRW 100,000");
    }

    @Test
    void fallsBackToTheKoreanPriceWhenTheTranslationIsStaleOrMissing() {
        // 관리자가 금액을 바꿔 다시 번역하기 전이면 옛 금액 대신 원문
        assertThat(translated("KRW 100,000", 2).priceInfoOr("12만 원", 3)).isEqualTo("12만 원");
        assertThat(translated(null, 3).priceInfoOr("10만 원", 3)).isEqualTo("10만 원");
        assertThat(new EventLocalizer.Text("행사", null, null, "ko", false).priceInfoOr("10만 원", 3))
                .isEqualTo("10만 원");
    }
}
