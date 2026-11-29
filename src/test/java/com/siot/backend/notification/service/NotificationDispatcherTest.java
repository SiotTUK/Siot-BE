package com.siot.backend.notification.service;

import com.siot.backend.global.config.ClockConfig;
import com.siot.backend.global.mail.EmailMessage;
import com.siot.backend.global.mail.EmailSender;
import com.siot.backend.member.domain.AppUser;
import com.siot.backend.member.repository.AppUserRepository;
import com.siot.backend.notification.domain.EmailDeliveryStatus;
import com.siot.backend.notification.domain.Notification;
import com.siot.backend.notification.domain.NotificationPreference;
import com.siot.backend.notification.repository.NotificationPreferenceRepository;
import com.siot.backend.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** NTF-05 알림 메일 발송: 한 건씩 짧은 트랜잭션으로 상태를 커밋하고, 실제 발송 결과를 기록한다 (BE #51) */
@ExtendWith(MockitoExtension.class)
class NotificationDispatcherTest {

    private static final OffsetDateTime NOW =
            ZonedDateTime.of(2027, 3, 2, 10, 0, 0, 0, ClockConfig.KST).toOffsetDateTime();

    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private AppUserRepository appUserRepository;
    @Mock
    private EmailSender emailSender;
    @Mock
    private NotificationPreferenceRepository preferenceRepository;

    /** 트랜잭션 경계를 기록한다: "begin", "commit" */
    private final List<String> events = new ArrayList<>();
    private boolean inTransaction;

    private NotificationDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        TransactionOperations recording = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                events.add("begin");
                inTransaction = true;
                try {
                    return action.doInTransaction(org.mockito.Mockito.mock(TransactionStatus.class));
                } finally {
                    inTransaction = false;
                    events.add("commit");
                }
            }
        };
        dispatcher = new NotificationDispatcher(notificationRepository, appUserRepository, emailSender,
                preferenceRepository, Clock.fixed(NOW.toInstant(), ClockConfig.KST), recording);
        lenient().when(notificationRepository.findPendingNotifications(anyString(), any(), any())).thenReturn(List.of());
        lenient().when(notificationRepository.claimEmail(anyLong(), any())).thenReturn(1);
    }

    private Notification pendingEmail(long id, String kind) {
        Notification notification = Notification.create(1L, kind, null, null, null, null, "k" + id, 1,
                NOW.minusMinutes(1), "ko", "제목", "본문", EmailDeliveryStatus.PENDING);
        ReflectionTestUtils.setField(notification, "id", id);
        given(notificationRepository.findPendingEmailNotifications(eq(EmailDeliveryStatus.PENDING), any(), any()))
                .willReturn(List.of(notification));
        lenient().when(notificationRepository.findById(id)).thenReturn(Optional.of(notification));
        return notification;
    }

    private void verifiedUser() {
        AppUser user = AppUser.create("user@siot.kr", "hash");
        ReflectionTestUtils.setField(user, "id", 1L);
        user.markEmailVerified(NOW);
        given(appUserRepository.findById(1L)).willReturn(Optional.of(user));
    }

    @Test
    @DisplayName("보내기 전 SENDING 을 커밋하고, SMTP 는 트랜잭션 밖에서 부르고, 결과를 따로 커밋한다")
    void sendsOutsideTransactionBetweenClaimAndResultCommits() {
        Notification notification = pendingEmail(5L, "TAX");
        verifiedUser();
        willAnswer(inv -> {
            assertThat(inTransaction).as("SMTP is called outside a transaction").isFalse();
            events.add("send");
            return null;
        }).given(emailSender).sendNow(any(EmailMessage.class));

        dispatcher.dispatchPendingNotifications();

        InOrder order = inOrder(notificationRepository, emailSender);
        order.verify(notificationRepository).claimEmail(5L, NOW);
        order.verify(emailSender).sendNow(any(EmailMessage.class));
        assertThat(notification.getEmailStatus()).isEqualTo(EmailDeliveryStatus.SENT);
        assertThat(notification.getEmailSentAt()).isEqualTo(NOW); // 주입한 Clock
        // 인앱 · 멈춘 메일 정리 · 목록 · 집기 · (발송) · 결과
        assertThat(events).containsExactly("begin", "commit", "begin", "commit", "begin", "commit",
                "begin", "commit", "send", "begin", "commit");
    }

    @Test
    @DisplayName("발송에 실패하면 FAILED 로 기록한다")
    void recordsFailureWhenSendingFails() {
        Notification notification = pendingEmail(5L, "TAX");
        verifiedUser();
        willThrow(new MailSendException("SMTP down")).given(emailSender).sendNow(any(EmailMessage.class));

        dispatcher.dispatchPendingNotifications();

        // 이전에는 비동기 send 가 실패를 삼켜 늘 SENT 로 기록했다
        assertThat(notification.getEmailStatus()).isEqualTo(EmailDeliveryStatus.FAILED);
        verify(emailSender, never()).send(any());
    }

    @Test
    @DisplayName("다른 곳에서 먼저 집은 메일(조건부 UPDATE 0건)은 보내지 않는다")
    void doesNotSendWhenClaimFails() {
        pendingEmail(5L, "TAX");
        verifiedUser();
        given(notificationRepository.claimEmail(5L, NOW)).willReturn(0);

        dispatcher.dispatchPendingNotifications();

        verify(emailSender, never()).sendNow(any());
    }

    @Test
    @DisplayName("결과 커밋이 실패해도 예외가 작업 밖으로 나가지 않고, 다시 보내지 않는다 (SENDING 으로 남아 10분 뒤 FAILED)")
    void resultCommitFailureDoesNotResend() {
        Notification notification = pendingEmail(5L, "TAX");
        verifiedUser();
        // 결과를 쓰려고 다시 읽을 때 DB 오류
        given(notificationRepository.findById(5L)).willReturn(Optional.of(notification))
                .willThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        dispatcher.dispatchPendingNotifications();

        verify(emailSender).sendNow(any(EmailMessage.class));
        verify(notificationRepository).claimEmail(5L, NOW);
    }

    @Test
    @DisplayName("10분 넘게 SENDING 인 메일은 다시 보내지 않고 FAILED 로 바꾼다")
    void givesUpStuckSendingEmails() {
        given(notificationRepository.findPendingEmailNotifications(eq(EmailDeliveryStatus.PENDING), any(), any()))
                .willReturn(List.of());

        dispatcher.dispatchPendingNotifications();

        verify(notificationRepository).failStuckEmails(NOW.minus(NotificationDispatcher.SENDING_TIMEOUT),
                NotificationDispatcher.STUCK_SENDING_ERROR);
        verify(emailSender, never()).sendNow(any());
    }

    @Test
    @DisplayName("그 종류의 이메일 수신을 끈 회원에게는 보내지 않고 SKIPPED")
    void skipsEmailWhenMemberTurnedEmailOffForThatKind() {
        Notification notification = pendingEmail(5L, "BILL_DUE");
        NotificationPreference tax = NotificationPreference.of("TAX", 1L, true, 7);
        tax.updateEmailEnabled(false);
        given(preferenceRepository.findByKindAndUserId("TAX", 1L)).willReturn(Optional.of(tax));

        dispatcher.dispatchPendingNotifications();

        verify(emailSender, never()).sendNow(any());
        verify(notificationRepository, never()).claimEmail(anyLong(), any());
        assertThat(notification.getEmailStatus()).isEqualTo(EmailDeliveryStatus.SKIPPED);
    }

    @Test
    void mapsNotificationKindsToPreferenceKinds() {
        assertThat(NotificationDispatcher.preferenceKind("REGISTRATION")).isEqualTo("CHECKLIST_DEADLINE");
        assertThat(NotificationDispatcher.preferenceKind("RESIDENCE_REPORT")).isEqualTo("CHECKLIST_DEADLINE");
        assertThat(NotificationDispatcher.preferenceKind("BILL_DUE")).isEqualTo("TAX");
        assertThat(NotificationDispatcher.preferenceKind("EVENT")).isEqualTo("EVENT");
    }
}
