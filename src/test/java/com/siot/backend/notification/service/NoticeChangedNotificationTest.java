package com.siot.backend.notification.service;

import com.siot.backend.checklist.domain.ChecklistProgress;
import com.siot.backend.checklist.domain.Guide;
import com.siot.backend.checklist.domain.GuideTranslation;
import com.siot.backend.checklist.domain.ItemType;
import com.siot.backend.checklist.domain.MemberLifeChange;
import com.siot.backend.checklist.domain.ProgressStatus;
import com.siot.backend.checklist.repository.ChecklistProgressRepository;
import com.siot.backend.checklist.repository.GuideTranslationRepository;
import com.siot.backend.checklist.repository.MemberLifeChangeRepository;
import com.siot.backend.global.config.ClockConfig;
import com.siot.backend.member.domain.AppUser;
import com.siot.backend.member.repository.AppUserRepository;
import com.siot.backend.notification.domain.Notification;
import com.siot.backend.notification.repository.NotificationPreferenceRepository;
import com.siot.backend.notification.repository.NotificationRepository;
import com.siot.backend.schedule.service.TaxDeadlines;
import com.siot.backend.member.domain.Purpose;
import com.siot.backend.member.domain.Residence;
import com.siot.backend.member.domain.UserType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** NTF-07 안내 내용 변경 알림 대상: 기준 날짜를 입력했고 그 항목을 완료하지 않은 회원 */
@ExtendWith(MockitoExtension.class)
class NoticeChangedNotificationTest {

    private static final OffsetDateTime NOW =
            ZonedDateTime.of(2027, 3, 2, 10, 0, 0, 0, ClockConfig.KST).toOffsetDateTime();

    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private NotificationPreferenceRepository preferenceRepository;
    @Mock
    private AppUserRepository appUserRepository;
    @Mock
    private GuideTranslationRepository guideTranslationRepository;
    @Mock
    private ChecklistProgressRepository checklistProgressRepository;
    @Mock
    private MemberLifeChangeRepository memberLifeChangeRepository;
    @Mock
    private com.siot.backend.checklist.repository.GuideRepository guideRepository;
    @Mock
    private TaxDeadlines taxDeadlines;

    private NotificationService notificationService;

    @BeforeEach
    void setUp() {
        notificationService = new NotificationService(notificationRepository, preferenceRepository, appUserRepository,
                guideTranslationRepository, checklistProgressRepository, memberLifeChangeRepository, guideRepository,
                taxDeadlines, Clock.fixed(NOW.toInstant(), ClockConfig.KST));
        lenient().when(notificationRepository.existsByUserIdAndSourceKey(anyLong(), anyString())).thenReturn(false);
        lenient().when(preferenceRepository.findByKindAndUserId(anyString(), anyLong())).thenReturn(Optional.empty());
        lenient().when(checklistProgressRepository.findByUserIdAndGuideIdAndPeriodKey(anyLong(), anyLong(), anyString()))
                .thenReturn(Optional.empty());
        lenient().when(taxDeadlines.load(anyInt(), anyInt())).thenReturn(TaxDeadlines.Table.empty());
    }

    /** 온보딩을 마친 회원 (처음 입국, 일하러 옴) */
    private static AppUser user(long id, String language) {
        return user(id, language, UserType.NEW, Purpose.WORK, Set.of(), null);
    }

    private static AppUser user(long id, String language, UserType userType, Purpose purpose,
                                Set<Residence> residences, LocalDate stayExpiry) {
        AppUser user = AppUser.create("user" + id + "@siot.kr", "hash");
        ReflectionTestUtils.setField(user, "id", id);
        user.changeLanguage(language);
        user.updateOnboarding(userType, userType == UserType.NEW ? LocalDate.of(2027, 2, 1) : null, purpose,
                residences, stayExpiry);
        return user;
    }

    private static Guide changedGuide(String code, String kind, String lifeChangeCode) {
        Guide guide = Guide.create(code, kind, ItemType.REQUIRED, null, 1, lifeChangeCode, false);
        ReflectionTestUtils.setField(guide, "id", 10L);
        guide.recordEdit(1L, true, NOW);
        return guide;
    }

    private List<Long> notifiedUserIds() {
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, org.mockito.Mockito.atLeast(0)).save(captor.capture());
        return captor.getAllValues().stream().map(Notification::getUserId).toList();
    }

    @Test
    @DisplayName("체크리스트 항목: 그 항목이 보이고 완료하지 않은 회원에게만, 회원 언어로 보낸다")
    void checklist_targetsVisibleMembersNotDone() {
        Guide guide = changedGuide("CL-01", "CHECKLIST", null);
        AppUser open = user(1L, "en");
        AppUser done = user(2L, "ko");
        given(appUserRepository.findByUserTypeIsNotNull()).willReturn(List.of(open, done));
        given(checklistProgressRepository.findByUserIdAndGuideIdAndPeriodKey(2L, 10L, ChecklistProgress.ONCE))
                .willReturn(Optional.of(ChecklistProgress.of(2L, 10L, ChecklistProgress.ONCE, ProgressStatus.DONE)));
        given(guideTranslationRepository.findByGuideIdAndLanguage(10L, "en"))
                .willReturn(Optional.of(GuideTranslation.create(10L, "en")));

        notificationService.createNoticeChangedNotifications(guide);

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(captor.capture());
        Notification saved = captor.getValue();
        assertThat(saved.getUserId()).isEqualTo(1L);
        assertThat(saved.getKind()).isEqualTo("NOTICE_CHANGED");
        assertThat(saved.getGuideId()).isEqualTo(10L);
        assertThat(saved.getTitle()).startsWith("[Information updated]");
        verify(appUserRepository, never()).findAll();
    }

    @Test
    @DisplayName("공부 목적 항목(CL-06) 변경은 일 목적 회원에게 가지 않는다 (BE #55)")
    void checklist_skipsMembersWhoDoNotSeeTheItem() {
        Guide guide = changedGuide("CL-06", "CHECKLIST", null);
        AppUser worker = user(1L, "ko", UserType.LIVING, Purpose.WORK, Set.of(), null);
        AppUser student = user(2L, "ko", UserType.LIVING, Purpose.STUDY, Set.of(), null);
        given(appUserRepository.findByUserTypeIsNotNull()).willReturn(List.of(worker, student));

        notificationService.createNoticeChangedNotifications(guide);

        assertThat(notifiedUserIds()).containsExactly(2L);
    }

    @Test
    @DisplayName("입국일이 없어도 그 항목이 보이면 받는다: 거주 중 F-4 의 CL-13 (BE #55)")
    void checklist_includesVisibleMembersWithoutEntryDate() {
        Guide guide = changedGuide("CL-13", "CHECKLIST", null);
        AppUser f4 = user(1L, "ko", UserType.LIVING, Purpose.FAMILY, Set.of(Residence.F4), null);
        AppUser notF4 = user(2L, "ko", UserType.LIVING, Purpose.FAMILY, Set.of(), null);
        given(appUserRepository.findByUserTypeIsNotNull()).willReturn(List.of(f4, notF4));

        notificationService.createNoticeChangedNotifications(guide);

        assertThat(notifiedUserIds()).containsExactly(1L);
    }

    @Test
    @DisplayName("체류기간 연장(CL-05)은 지금 만료일 회차를 완료했으면 보내지 않는다 (BE #49)")
    void checklist_stayExtensionUsesExpiryPeriod() {
        Guide guide = changedGuide("CL-05", "CHECKLIST", null);
        LocalDate expiry = LocalDate.of(2027, 9, 1);
        AppUser done = user(1L, "ko", UserType.LIVING, Purpose.WORK, Set.of(), expiry);
        AppUser open = user(2L, "ko", UserType.LIVING, Purpose.WORK, Set.of(), expiry);
        AppUser noExpiry = user(3L, "ko", UserType.LIVING, Purpose.WORK, Set.of(), null);
        given(appUserRepository.findByUserTypeIsNotNull()).willReturn(List.of(done, open, noExpiry));
        given(checklistProgressRepository.findByUserIdAndGuideIdAndPeriodKey(1L, 10L, expiry.toString()))
                .willReturn(Optional.of(ChecklistProgress.of(1L, 10L, expiry.toString(), ProgressStatus.DONE)));

        notificationService.createNoticeChangedNotifications(guide);

        assertThat(notifiedUserIds()).containsExactly(2L);
    }

    @Test
    @DisplayName("생활 변화 할 일: 그 생활 변화를 등록한 회원에게, 그 회차를 완료하지 않았으면 보낸다")
    void lifeChangeTask_targetsMembersWithThatLifeChange() {
        Guide guide = changedGuide("LC-01-1", "LIFE_CHANGE_TASK", "LC-01");
        LocalDate moveDate = LocalDate.of(2027, 2, 20);
        MemberLifeChange move = MemberLifeChange.of(3L, "LC-01", moveDate);
        given(memberLifeChangeRepository.findByLifeChangeCode("LC-01")).willReturn(List.of(move));
        given(memberLifeChangeRepository.findByUserId(3L)).willReturn(List.of(move));
        given(appUserRepository.findAllById(List.of(3L))).willReturn(List.of(user(3L, "ko")));

        notificationService.createNoticeChangedNotifications(guide);

        verify(checklistProgressRepository).findByUserIdAndGuideIdAndPeriodKey(3L, 10L, moveDate.toString());
        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    @DisplayName("생활 변화 할 일도 표시 조건을 본다: F-4 회원에게는 체류지 변경 신고(LC-01-1) 변경을 보내지 않는다 (BE #55)")
    void lifeChangeTask_skipsMembersWhoSeeAnotherTask() {
        Guide guide = changedGuide("LC-01-1", "LIFE_CHANGE_TASK", "LC-01");
        MemberLifeChange move = MemberLifeChange.of(4L, "LC-01", LocalDate.of(2027, 2, 20));
        given(memberLifeChangeRepository.findByLifeChangeCode("LC-01")).willReturn(List.of(move));
        given(memberLifeChangeRepository.findByUserId(4L)).willReturn(List.of(move));
        given(appUserRepository.findAllById(List.of(4L))).willReturn(List.of(
                user(4L, "ko", UserType.LIVING, Purpose.FAMILY, Set.of(Residence.F4), null)));

        notificationService.createNoticeChangedNotifications(guide);

        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    @DisplayName("생활수칙은 기준 날짜가 없으므로 알림을 보내지 않는다")
    void rule_sendsNothing() {
        Guide guide = changedGuide("RUL-01", "RULE", null);

        notificationService.createNoticeChangedNotifications(guide);

        verifyNoInteractions(appUserRepository, notificationRepository);
    }

    // ---------------------------------------------------------------- NTF-04 알림 → 상세 페이지 이동

    private static Notification notification(Long eventId, Long guideId, Long scheduleId) {
        return Notification.create(1L, "TEST", eventId, guideId, scheduleId, null, "k" + eventId + guideId + scheduleId,
                1, NOW, "ko", "제목", "본문", null);
    }

    @Test
    @DisplayName("알림 목록은 이동할 화면(linkType)과 대상(linkCode)을 준다: 행사·항목 code·세금 상세·생활 달력")
    void notificationsCarryLinkTarget() {
        Guide rule = Guide.create("RUL-03", "RULE", ItemType.INFO, "교통질서", 1, null, false);
        ReflectionTestUtils.setField(rule, "id", 30L);
        var pageable = org.springframework.data.domain.PageRequest.of(0, 10);
        given(notificationRepository.findByUserIdOrderByCreatedAtDesc(1L, pageable))
                .willReturn(new org.springframework.data.domain.PageImpl<>(List.of(
                        notification(500L, null, null),
                        notification(null, 30L, null),
                        notification(null, null, 7L),
                        notification(null, null, null),
                        notification(null, 99L, null)), pageable, 5)); // 99: 지워진 항목
        given(guideRepository.findAllById(List.of(30L, 99L))).willReturn(List.of(rule));

        var content = notificationService.getNotifications(1L, pageable).content();

        assertThat(content).extracting(r -> r.linkType() + ":" + r.linkCode()).containsExactly(
                "EVENT:500", "RULE:RUL-03", "SCHEDULE:7", "CALENDAR:null", "CALENDAR:null");
    }
}
