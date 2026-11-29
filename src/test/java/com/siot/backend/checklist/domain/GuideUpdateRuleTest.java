package com.siot.backend.checklist.domain;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** BE #52: 생활수칙 수정의 문의처·출처 링크는 등록과 같게 다듬는다 */
class GuideUpdateRuleTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-11-29T10:00:00+09:00");

    private static Guide rule() {
        Guide guide = Guide.create("RUL-01", "RULE", ItemType.INFO, "쓰레기 배출", 1, null, false);
        guide.updateRule(null, 1, false, "031-000-0000", "https://example.go.kr", 1L, NOW);
        return guide;
    }

    @Test
    void nullKeepsBlankClearsAndSpacesAreStripped() {
        Guide kept = rule();
        kept.updateRule(null, 1, false, null, null, 1L, NOW);
        assertThat(kept.getContact()).isEqualTo("031-000-0000");
        assertThat(kept.getSourceUrl()).isEqualTo("https://example.go.kr");

        Guide cleared = rule();
        cleared.updateRule(null, 1, false, "", "  ", 1L, NOW);
        assertThat(cleared.getContact()).isNull();
        assertThat(cleared.getSourceUrl()).isNull();

        Guide stripped = rule();
        stripped.updateRule(null, 1, false, " 1345 ", " https://www.hikorea.go.kr ", 1L, NOW);
        assertThat(stripped.getContact()).isEqualTo("1345");
        assertThat(stripped.getSourceUrl()).isEqualTo("https://www.hikorea.go.kr");
    }
}
