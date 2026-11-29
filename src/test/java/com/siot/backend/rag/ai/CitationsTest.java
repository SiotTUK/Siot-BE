package com.siot.backend.rag.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** CB-17: 사용자는 "[1]" 같은 내부 조각 번호가 무엇인지 알 수 없으므로 지운다 */
class CitationsTest {

    @Test
    void stripsPassageNumbers() {
        assertThat(Citations.stripPassageNumbers("종량제 봉투에 담아 배출해야 합니다 [1]."))
                .isEqualTo("종량제 봉투에 담아 배출해야 합니다.");
        assertThat(Citations.stripPassageNumbers("Recycle cans [1, 2][3] and bottles【4】."))
                .isEqualTo("Recycle cans and bottles.");
        assertThat(Citations.stripPassageNumbers("Call 1345 [2-3]")).isEqualTo("Call 1345");
    }

    @Test
    void keepsOtherBrackets() {
        assertThat(Citations.stripPassageNumbers("[전화번호]로 연락하세요. E-9 [필수]"))
                .isEqualTo("[전화번호]로 연락하세요. E-9 [필수]");
    }

    @Test
    void stripsTrailingSourceLines() {
        assertThat(Citations.stripTrailingSourceLines(
                "주민세 납부 기간은 매년 8월 16일부터 31일까지입니다.\n\n출처: 시흥시 외국인주민 생활안내 (2025)"))
                .isEqualTo("주민세 납부 기간은 매년 8월 16일부터 31일까지입니다.");
        assertThat(Citations.stripTrailingSourceLines("Pay in August.\n**Sources:** Guide p.11\n- Source: Manual\n"))
                .isEqualTo("Pay in August.");
        assertThat(Citations.stripTrailingSourceLines("8月缴纳。\n来源：生活指南")).isEqualTo("8月缴纳。");
        assertThat(Citations.stripTrailingSourceLines("Nộp vào tháng 8.\nNguồn: Hướng dẫn")).isEqualTo("Nộp vào tháng 8.");
    }

    @Test
    void keepsSourceMentionsInsideTheAnswer() {
        // 끝이 아닌 줄, 문장 속 "출처"는 내용이므로 둔다
        assertThat(Citations.stripTrailingSourceLines("출처: 생활안내 p.11에 따르면\n8월에 냅니다."))
                .isEqualTo("출처: 생활안내 p.11에 따르면\n8월에 냅니다.");
        assertThat(Citations.stripTrailingSourceLines("이 내용의 출처는 생활안내 11쪽입니다."))
                .isEqualTo("이 내용의 출처는 생활안내 11쪽입니다.");
        // 출처 줄뿐이면 빈 답이 되지 않게 그대로
        assertThat(Citations.stripTrailingSourceLines("출처: 생활안내")).isEqualTo("출처: 생활안내");
    }

    @Test
    void labelsPassagesByDocumentAndPage() {
        assertThat(Citations.label(new RetrievedChunk(1L, "x", 9, 10, "시흥시 외국인주민 생활안내", null, 0.9)))
                .isEqualTo("--- 「시흥시 외국인주민 생활안내」 p.9-10 ---");
        assertThat(Citations.label(new RetrievedChunk(1L, "x", 9, 9, "안내", null, 0.9)))
                .isEqualTo("--- 「안내」 p.9 ---");
    }
}
