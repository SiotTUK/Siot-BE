package com.siot.backend.checklist.service;

import com.siot.backend.checklist.domain.Guide;
import com.siot.backend.checklist.domain.ItemType;
import com.siot.backend.member.domain.AppUser;
import com.siot.backend.member.domain.Purpose;
import com.siot.backend.member.domain.Residence;
import com.siot.backend.member.domain.UserType;
import com.siot.backend.schedule.domain.CalendarSchedule;
import com.siot.backend.schedule.domain.TaxKind;
import com.siot.backend.schedule.service.TaxDeadlines;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 체크리스트 표시 조건·회차 규칙 (BE #49, #55, #57) */
class ChecklistRulesTest {

    private static Guide guide(String code) {
        Guide guide = Guide.create(code, "CHECKLIST", ItemType.REQUIRED, null, 1, null, false);
        ReflectionTestUtils.setField(guide, "id", 1L);
        return guide;
    }

    private static AppUser user(Purpose purpose, Set<Residence> residences, LocalDate stayExpiry) {
        AppUser user = AppUser.create("user@siot.kr", "hash");
        user.updateOnboarding(UserType.LIVING, LocalDate.of(2025, 1, 1), purpose, residences, stayExpiry);
        return user;
    }

    private static CalendarSchedule schedule(long id, String kind, LocalDate startsOn, LocalDate endsOn) {
        CalendarSchedule schedule = CalendarSchedule.create(null, kind, startsOn, endsOn, null, null, true, null);
        ReflectionTestUtils.setField(schedule, "id", id);
        return schedule;
    }

    private static ChecklistRules.Period period(String code, AppUser user, LocalDate today, TaxDeadlines.Table taxes) {
        return ChecklistRules.period(guide(code), user, Map.of(), today, () -> taxes);
    }

    private static final AppUser HOUSE_OWNER = user(Purpose.WORK, Set.of(Residence.HOUSE), null);
    private static final AppUser CAR_OWNER = user(Purpose.WORK, Set.of(Residence.CAR), null);

    @Test
    @DisplayName("재산세 9월 말일이 일요일(2029-09-30)이면 공통 일정 마감 10/1 까지 기한 지남이 아니다")
    void propertyTax_septemberDeadlinePostponed() {
        TaxDeadlines.Table taxes = new TaxDeadlines.Table(List.of(
                schedule(1, TaxKind.PROPERTY, LocalDate.of(2029, 7, 16), LocalDate.of(2029, 7, 31)),
                schedule(2, TaxKind.PROPERTY, LocalDate.of(2029, 9, 16), LocalDate.of(2029, 10, 1))), Map.of());

        ChecklistRules.Period onOct1 = period("CL-11", HOUSE_OWNER, LocalDate.of(2029, 10, 1), taxes);

        assertThat(onOct1.periodKey()).isEqualTo("2029-09");
        assertThat(onOct1.deadline()).isEqualTo(LocalDate.of(2029, 10, 1));
    }

    @Test
    @DisplayName("재산세 7월 말일이 토요일(2027-07-31)이면 미뤄진 마감(8/2)까지 7월 회차가 보이고, 지나면 9월 회차")
    void propertyTax_julyPeriodStaysUntilPostponedDeadline() {
        TaxDeadlines.Table taxes = new TaxDeadlines.Table(List.of(
                schedule(1, TaxKind.PROPERTY, LocalDate.of(2027, 7, 16), LocalDate.of(2027, 8, 2))), Map.of());

        ChecklistRules.Period onAug1 = period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 8, 1), taxes);
        assertThat(onAug1.periodKey()).isEqualTo("2027-07");
        assertThat(onAug1.deadline()).isEqualTo(LocalDate.of(2027, 8, 2));

        ChecklistRules.Period onAug3 = period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 8, 3), taxes);
        assertThat(onAug3.periodKey()).isEqualTo("2027-09");
        assertThat(onAug3.deadline()).isEqualTo(LocalDate.of(2027, 9, 30)); // 9월 공통 일정이 없으면 말일
    }

    @Test
    @DisplayName("공통 세금 일정이 없으면 지금처럼 말일 마감, 말일이 지나면 다음 회차")
    void taxWithoutCommonSchedules_usesMonthEnd() {
        TaxDeadlines.Table none = TaxDeadlines.Table.empty();

        assertThat(period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 7, 31), none))
                .isEqualTo(new ChecklistRules.Period("2027-07", LocalDate.of(2027, 7, 31)));
        assertThat(period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 8, 1), none))
                .isEqualTo(new ChecklistRules.Period("2027-09", LocalDate.of(2027, 9, 30)));
        assertThat(period("CL-10", CAR_OWNER, LocalDate.of(2027, 3, 1), none))
                .isEqualTo(new ChecklistRules.Period("2027-06", LocalDate.of(2027, 6, 30)));
        // 올해 회차가 모두 지나면 마지막 회차가 기한 지남으로 남는다
        assertThat(period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 11, 1), none))
                .isEqualTo(new ChecklistRules.Period("2027-09", LocalDate.of(2027, 9, 30)));
    }

    @Test
    @DisplayName("자동차세 12월 마감이 다음 해로 미뤄지면(2028-12-31 일요일, 1/1 공휴일 → 2029-01-02) 새해에도 12월 회차")
    void carTax_decemberDeadlinePostponedIntoNextYear() {
        TaxDeadlines.Table taxes = new TaxDeadlines.Table(List.of(
                schedule(1, TaxKind.CAR, LocalDate.of(2028, 12, 16), LocalDate.of(2029, 1, 2))), Map.of());

        ChecklistRules.Period onJan1 = period("CL-10", CAR_OWNER, LocalDate.of(2029, 1, 1), taxes);
        assertThat(onJan1).isEqualTo(new ChecklistRules.Period("2028-12", LocalDate.of(2029, 1, 2)));

        ChecklistRules.Period onJan3 = period("CL-10", CAR_OWNER, LocalDate.of(2029, 1, 3), taxes);
        assertThat(onJan3).isEqualTo(new ChecklistRules.Period("2029-06", LocalDate.of(2029, 6, 30)));
    }

    @Test
    @DisplayName("공통 일정은 같은 세금 종류만 본다 (주민세 8월 일정은 재산세 마감에 쓰지 않음)")
    void taxDeadline_matchesOnlySameKind() {
        TaxDeadlines.Table taxes = new TaxDeadlines.Table(List.of(
                schedule(1, TaxKind.CAR, LocalDate.of(2027, 7, 16), LocalDate.of(2027, 8, 5))), Map.of());

        assertThat(period("CL-11", HOUSE_OWNER, LocalDate.of(2027, 7, 20), taxes).deadline())
                .isEqualTo(LocalDate.of(2027, 7, 31));
    }

    @Test
    @DisplayName("CL-05 회차 키는 체류 만료일(YYYY-MM-DD, DB 제약과 같은 형식) (BE #49)")
    void stayExtension_periodKeyIsExpiry() {
        AppUser user = user(Purpose.WORK, Set.of(), LocalDate.of(2027, 3, 9));

        ChecklistRules.Period period = period("CL-05", user, LocalDate.of(2026, 11, 29), TaxDeadlines.Table.empty());

        assertThat(period).isEqualTo(new ChecklistRules.Period("2027-03-09", LocalDate.of(2027, 3, 9)));
        assertThat(period.periodKey()).matches("^[0-9]{4}-[0-9]{2}(-[0-9]{2})?$");
    }

    @Test
    @DisplayName("표시 조건: CL-06 은 공부 목적만, CL-13 은 입국일이 없어도 거주 중 F-4 에게 보인다 (BE #55)")
    void display_followsOnboardingAnswers() {
        assertThat(ChecklistRules.display(guide("CL-06"), user(Purpose.WORK, Set.of(), null), Map.of()).visible())
                .isFalse();
        assertThat(ChecklistRules.display(guide("CL-06"), user(Purpose.STUDY, Set.of(), null), Map.of()).visible())
                .isTrue();

        AppUser f4WithoutEntryDate = AppUser.create("f4@siot.kr", "hash");
        f4WithoutEntryDate.updateOnboarding(UserType.LIVING, null, Purpose.FAMILY, Set.of(Residence.F4), null);
        assertThat(ChecklistRules.display(guide("CL-13"), f4WithoutEntryDate, Map.of()).visible()).isTrue();
    }
}
