package com.siot.backend.schedule.service;

import com.siot.backend.checklist.domain.Guide;
import com.siot.backend.checklist.repository.GuideRepository;
import com.siot.backend.schedule.domain.CalendarSchedule;
import com.siot.backend.schedule.domain.TaxKind;
import com.siot.backend.schedule.repository.CalendarScheduleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 정기 세금 회차의 납부 마감일 (CHK-10·CAL-03·CAL-04, BE #57).
 * 체크리스트(CL-10·CL-11)와 개인 세금 일정이 공통 세금 일정(알림 기준)과 같은 마감일을 쓰도록 한곳에 둔다.
 * <p>
 * 그달에 시작하는 같은 종류의 켜진 공통 일정이 있으면 그 마감일(휴일이면 다음 영업일로 미룬 날, 관리자가 고친 날)을 쓰고,
 * 없으면 그달 말일이다 (공통 일정을 아직 만들지 않은 해, 관리자가 꺼 둔 경우).
 * 요청 중에 공휴일 API 를 부르지 않도록 {@code TaxDeadlineCalendar} 대신 저장된 공통 일정을 본다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaxDeadlines {

    /** 정기분 납부 시작일 ({@link TaxScheduleGenerator#START_DAY}) */
    private static final int START_DAY = TaxScheduleGenerator.START_DAY;

    private final CalendarScheduleRepository scheduleRepository;
    private final GuideRepository guideRepository;

    /**
     * 연도 범위의 공통 세금 일정을 한 번 읽어 둔 표. 한 요청 안에서 여러 회차를 물을 때 쓴다.
     *
     * @param fromYear 첫 해 (포함)
     * @param toYear   끝 해 (포함)
     */
    public Table load(int fromYear, int toYear) {
        List<CalendarSchedule> schedules = scheduleRepository.findByStartsOnBetweenAndActiveTrueOrderByStartsOnAsc(
                        LocalDate.of(fromYear, 1, 1), LocalDate.of(toYear, 12, 31)).stream()
                .filter(cs -> TaxKind.isTax(cs.getKind()) || cs.getGuideId() != null)
                .toList();
        Set<Long> guideIds = schedules.stream().map(CalendarSchedule::getGuideId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> guideCodes = guideIds.isEmpty() ? Map.of()
                : guideRepository.findAllById(guideIds).stream().collect(Collectors.toMap(Guide::getId, Guide::getCode));
        return new Table(schedules, guideCodes);
    }

    /** 공통 세금 일정 표 */
    public record Table(List<CalendarSchedule> schedules, Map<Long, String> guideCodes) {

        /** 일정이 하나도 없는 표 (공통 일정을 찾지 않고 말일만 쓸 때) */
        public static Table empty() {
            return new Table(List.of(), Map.of());
        }

        /**
         * @param taxKind {@link TaxKind#CAR} 등
         * @return 그달 회차의 마감일. 공통 일정이 없으면 그달 말일
         */
        public LocalDate dueDate(String taxKind, YearMonth month) {
            LocalDate payStart = month.atDay(START_DAY);
            return schedules.stream()
                    .filter(cs -> YearMonth.from(cs.getStartsOn()).equals(month))
                    .filter(cs -> TaxKind.matches(cs,
                            cs.getGuideId() == null ? null : guideCodes.get(cs.getGuideId()), taxKind))
                    // 납부 시작일이 든 일정 먼저 (false < true), 그다음 먼저 시작하는 것
                    .min(Comparator.comparing((CalendarSchedule cs) -> !covers(cs, payStart))
                            .thenComparing(CalendarSchedule::getStartsOn)
                            .thenComparing(cs -> cs.getId() == null ? Long.MAX_VALUE : cs.getId()))
                    .map(Table::due)
                    .filter(due -> !due.isBefore(month.atDay(1)))
                    .orElse(month.atEndOfMonth());
        }

        private static boolean covers(CalendarSchedule cs, LocalDate date) {
            return !cs.getStartsOn().isAfter(date) && !due(cs).isBefore(date);
        }

        private static LocalDate due(CalendarSchedule cs) {
            return cs.getEndsOn() != null ? cs.getEndsOn() : cs.getStartsOn();
        }
    }
}
