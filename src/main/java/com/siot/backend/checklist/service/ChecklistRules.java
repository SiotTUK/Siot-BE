package com.siot.backend.checklist.service;

import com.siot.backend.checklist.domain.ChecklistDisplayReason;
import com.siot.backend.checklist.domain.ChecklistProgress;
import com.siot.backend.checklist.domain.Guide;
import com.siot.backend.checklist.domain.ResidenceChangeReport;
import com.siot.backend.member.domain.AppUser;
import com.siot.backend.member.domain.Purpose;
import com.siot.backend.member.domain.Residence;
import com.siot.backend.member.domain.UserType;
import com.siot.backend.schedule.domain.TaxKind;
import com.siot.backend.schedule.service.TaxDeadlines;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 체크리스트 규칙표(docs/erd.md)의 표시 조건과 회차 키·마감일.
 * 체크리스트 화면({@link ChecklistService})과 안내 변경 알림(NTF-07, BE #55)이 같은 규칙을 쓰도록 한곳에 둔다.
 */
public final class ChecklistRules {

    public static final String STAY_EXTENSION_CODE = "CL-05";

    private ChecklistRules() {
    }

    /**
     * 표시 여부와 보이는 이유 (BE #42). 이유는 표시 조건이 본 온보딩 답이고, null 이면 공통
     * (누구에게나, 또는 처음 입국·거주 중 구분만으로 보임). 조건과 이유를 한 줄에 같이 적어 어긋나지 않게 한다.
     */
    public record Display(boolean visible, ChecklistDisplayReason reason) {
        static final Display HIDDEN = new Display(false, null);
        static final Display COMMON = new Display(true, null);

        static Display when(boolean condition, ChecklistDisplayReason reason) {
            return condition ? new Display(true, reason) : HIDDEN;
        }
    }

    /**
     * @param periodKey 완료 기록의 회차 키 (checklist_progress.period_key)
     * @param deadline  마감일, 없으면 null
     */
    public record Period(String periodKey, LocalDate deadline) {
    }

    /**
     * 그 회원의 체크리스트에 이 항목이 보이는지.
     *
     * @param lifeChanges 회원이 등록한 생활 변화 코드 → 기준일
     */
    public static Display display(Guide guide, AppUser user, Map<String, LocalDate> lifeChanges) {
        String code = guide.getCode();
        UserType userType = user.getUserType();
        Set<Residence> res = user.getResidences();
        Purpose purpose = user.effectivePurpose();
        boolean f4 = res.contains(Residence.F4);

        // 1. 체크리스트 (CL-xx)
        if ("CL-01".equals(code)) return Display.when(userType == UserType.NEW && !f4, null);
        if ("CL-02".equals(code)) return Display.when(userType == UserType.NEW && f4, ChecklistDisplayReason.F4);
        if ("CL-04".equals(code)) return Display.COMMON; // 항상
        if (STAY_EXTENSION_CODE.equals(code)) return Display.when(user.getStayExpiry() != null, ChecklistDisplayReason.STAY_EXPIRY);
        if ("CL-06".equals(code)) return Display.when(purpose == Purpose.STUDY, ChecklistDisplayReason.PURPOSE_STUDY);
        if ("CL-07".equals(code)) return Display.when(purpose == Purpose.WORK, ChecklistDisplayReason.PURPOSE_WORK);
        if ("CL-08".equals(code)) return Display.when(purpose == Purpose.FAMILY, ChecklistDisplayReason.PURPOSE_FAMILY);
        if ("CL-09".equals(code)) return Display.when(purpose == Purpose.OTHER, ChecklistDisplayReason.PURPOSE_OTHER);
        if ("CL-10".equals(code)) return Display.when(res.contains(Residence.CAR), ChecklistDisplayReason.CAR);
        if ("CL-11".equals(code)) return Display.when(res.contains(Residence.HOUSE), ChecklistDisplayReason.HOUSE);
        if ("CL-12".equals(code)) return Display.when(res.contains(Residence.KIDS), ChecklistDisplayReason.KIDS);
        if ("CL-13".equals(code)) return Display.when(userType == UserType.LIVING && f4, ChecklistDisplayReason.F4);
        if ("CL-20".equals(code) || "CL-21".equals(code) || "CL-22".equals(code)) {
            return Display.when(userType == UserType.NEW, null);
        }

        // 2. 생활 변화 할 일 (LC-xx-n)
        String lcCode = guide.getLifeChangeCode();
        if (lcCode == null || !lifeChanges.containsKey(lcCode)) {
            return Display.HIDDEN; // 등록되지 않은 생활 변화는 표시 안 함
        }

        if (ResidenceChangeReport.isReportCode(code)) {
            // F-4 거소신고자는 거소 이전 신고(이유 F4), 그 외는 체류지 변경 신고(공통)
            return Display.when(code.equals(ResidenceChangeReport.reportCodeFor(f4)), f4 ? ChecklistDisplayReason.F4 : null);
        }
        if ("LC-01-3".equals(code)) return Display.when(res.contains(Residence.CAR), ChecklistDisplayReason.CAR);
        if ("LC-01-4".equals(code)) return Display.when(res.contains(Residence.KIDS), ChecklistDisplayReason.KIDS);
        if ("LC-01-5".equals(code)) return Display.COMMON;

        if ("LC-02-1".equals(code)) return Display.when(purpose == Purpose.WORK, ChecklistDisplayReason.PURPOSE_WORK);
        if ("LC-02-2".equals(code)) return Display.when(purpose == Purpose.WORK, ChecklistDisplayReason.PURPOSE_WORK);
        if ("LC-02-3".equals(code)) return Display.when(purpose == Purpose.STUDY, ChecklistDisplayReason.PURPOSE_STUDY);
        if ("LC-02-4".equals(code)) return Display.COMMON;

        return Display.COMMON; // 그 외 LC 할 일은 해당 변화 등록 시 기본 표시
    }

    /** 정기 세금 항목: 세금 종류와 회차 달 (시흥시 지방세 정기분, {@code TaxScheduleGenerator.PERIODS} 와 같음) */
    private record TaxItem(String taxKind, List<Integer> months) {
    }

    private static final Map<String, TaxItem> TAX_ITEMS = Map.of(
            "CL-10", new TaxItem(TaxKind.CAR, List.of(6, 12)),      // 자동차세 6월·12월
            "CL-11", new TaxItem(TaxKind.PROPERTY, List.of(7, 9))); // 재산세 7월·9월

    /** 회차 마감일을 공통 세금 일정에서 가져오는 항목인지 (CL-10·CL-11) */
    public static boolean isTaxItem(String code) {
        return TAX_ITEMS.containsKey(code);
    }

    /**
     * 회차 키와 마감일.
     *
     * @param taxes 공통 세금 일정 표. 세금 항목(CL-10·CL-11)일 때만 꺼낸다
     */
    public static Period period(Guide guide, AppUser user, Map<String, LocalDate> lifeChanges, LocalDate today,
                                Supplier<TaxDeadlines.Table> taxes) {
        String code = guide.getCode();

        // 1. 단발성 체크리스트
        if ("CL-01".equals(code) || "CL-02".equals(code)) {
            LocalDate deadline = user.getEntryDate() != null ? user.getEntryDate().plusDays(90) : null;
            return new Period(ChecklistProgress.ONCE, deadline);
        }

        // 체류기간 연장: 만료일마다 새 회차 (BE #49). 연장해 만료일을 바꾸면 다시 할 일이 된다
        if (STAY_EXTENSION_CODE.equals(code)) {
            LocalDate expiry = user.getStayExpiry();
            return new Period(expiry != null ? expiry.toString() : ChecklistProgress.ONCE, expiry);
        }

        // 2. 세금 정기 회차 (CL-10 자동차세, CL-11 재산세). 마감일은 공통 세금 일정과 같다 (BE #57)
        TaxItem tax = TAX_ITEMS.get(code);
        if (tax != null) {
            return taxPeriod(tax, today, taxes.get());
        }

        // 3. 생활 변화 할 일 (period_key = base_date)
        String lcCode = guide.getLifeChangeCode();
        if (lcCode != null && lifeChanges.containsKey(lcCode)) {
            LocalDate baseDate = lifeChanges.get(lcCode);
            String periodKey = baseDate.toString();

            LocalDate deadline = null;
            if (ResidenceChangeReport.isReportCode(code)) deadline = ResidenceChangeReport.deadline(code, baseDate);
            else if ("LC-01-3".equals(code)) deadline = baseDate.plusDays(30);
            else if ("LC-02-2".equals(code)) deadline = baseDate.plusDays(15);
            else if ("LC-04-1".equals(code)) deadline = baseDate.plusDays(15);
            else if ("LC-05-1".equals(code) || "LC-06-1".equals(code)) deadline = baseDate.plusDays(90);
            else if ("LC-08-1".equals(code)) deadline = baseDate.plusDays(15);

            return new Period(periodKey, deadline);
        }

        return new Period(ChecklistProgress.ONCE, null);
    }

    /**
     * 마감이 지나지 않은 가장 이른 회차. 지난해 마지막 회차(12월 자동차세 마감이 다음 해 1월로 미뤄진 경우)부터 본다.
     * 올해 회차가 모두 지났으면 올해 마지막 회차 (해가 바뀔 때까지 기한 지남으로 보인다).
     */
    private static Period taxPeriod(TaxItem tax, LocalDate today, TaxDeadlines.Table taxes) {
        int year = today.getYear();
        YearMonth lastOfPreviousYear = YearMonth.of(year - 1, tax.months().getLast());
        LocalDate previousDue = taxes.dueDate(tax.taxKind(), lastOfPreviousYear);
        if (!previousDue.isBefore(today)) {
            return new Period(lastOfPreviousYear.toString(), previousDue);
        }
        Period period = null;
        for (int month : tax.months()) {
            YearMonth ym = YearMonth.of(year, month);
            period = new Period(ym.toString(), taxes.dueDate(tax.taxKind(), ym));
            if (!period.deadline().isBefore(today)) {
                return period;
            }
        }
        return period;
    }
}
