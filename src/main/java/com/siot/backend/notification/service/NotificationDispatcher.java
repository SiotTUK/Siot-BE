package com.siot.backend.notification.service;

import com.siot.backend.global.mail.EmailMessage;
import com.siot.backend.global.mail.EmailSender;
import com.siot.backend.member.domain.AppUser;
import com.siot.backend.member.repository.AppUserRepository;
import com.siot.backend.notification.domain.EmailDeliveryStatus;
import com.siot.backend.notification.domain.Notification;
import com.siot.backend.notification.repository.NotificationPreferenceRepository;
import com.siot.backend.notification.repository.NotificationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * NTF-05 알림 발송: 인앱 알림 전달 처리와 알림 메일 발송.
 * <p>
 * 메일은 한 건씩 짧은 트랜잭션으로 상태를 커밋한다 (BE #51). SMTP 를 부르는 동안 트랜잭션·DB 연결을 잡지 않고,
 * 보낸 뒤 커밋이 실패하거나 서버가 죽어도 같은 메일을 다시 보내지 않는다.
 * <pre>
 * PENDING ─(보내기 전 커밋, locked_at = 지금)→ SENDING ─(발송)→ SENT / FAILED
 * </pre>
 * {@link #SENDING_TIMEOUT} 이 지나도록 SENDING 인 메일(발송 중 서버 재시작, 결과 커밋 실패)은 보냈는지 알 수 없으므로
 * 다시 보내지 않고 FAILED 로 둔다 (중복 발송보다 한 번 빠지는 쪽을 택한다. 인앱 알림은 그대로 남는다).
 */
@Slf4j
@Component
public class NotificationDispatcher {

    static final int IN_APP_BATCH_SIZE = 100;
    static final int EMAIL_BATCH_SIZE = 50;
    /**
     * 이보다 오래 SENDING 이면 멈춘 것으로 본다. SMTP 제한 시간(연결 5초 + 읽기·쓰기 각 10초)보다 넉넉히 길게 잡아
     * 아직 보내는 중인 메일을 건드리지 않는다.
     */
    static final Duration SENDING_TIMEOUT = Duration.ofMinutes(10);
    static final String STUCK_SENDING_ERROR = "Sending was interrupted (server restart or commit failure); not resent to avoid duplicates";

    private final NotificationRepository notificationRepository;
    private final AppUserRepository appUserRepository;
    private final EmailSender emailSender;
    private final NotificationPreferenceRepository preferenceRepository;
    /** 한국 시간 (ClockConfig) */
    private final Clock clock;
    /** 단계마다 여는 짧은 트랜잭션 */
    private final TransactionOperations transactions;

    @Autowired
    public NotificationDispatcher(NotificationRepository notificationRepository, AppUserRepository appUserRepository,
                                  EmailSender emailSender, NotificationPreferenceRepository preferenceRepository,
                                  Clock clock, PlatformTransactionManager transactionManager) {
        this(notificationRepository, appUserRepository, emailSender, preferenceRepository, clock,
                new TransactionTemplate(transactionManager));
    }

    NotificationDispatcher(NotificationRepository notificationRepository, AppUserRepository appUserRepository,
                           EmailSender emailSender, NotificationPreferenceRepository preferenceRepository,
                           Clock clock, TransactionOperations transactions) {
        this.notificationRepository = notificationRepository;
        this.appUserRepository = appUserRepository;
        this.emailSender = emailSender;
        this.preferenceRepository = preferenceRepository;
        this.clock = clock;
        this.transactions = transactions;
    }

    /**
     * 알림 종류(notification.kind) → 수신 설정 종류(notification_preference.kind).
     * 외국인등록·체류지 변경 신고는 CHECKLIST_DEADLINE, 고지서 납부 마감(RUL-07)은 TAX 설정을 따른다.
     */
    static String preferenceKind(String notificationKind) {
        if (notificationKind == null) {
            return null;
        }
        return switch (notificationKind) {
            case "REGISTRATION", "RESIDENCE_REPORT" -> "CHECKLIST_DEADLINE";
            case "BILL_DUE" -> "TAX";
            default -> notificationKind;
        };
    }

    /** 발송 시점의 설정을 본다: 알림을 만든 뒤 이메일 수신을 꺼도 아직 안 보낸 메일은 보내지 않는다 */
    private boolean isEmailDisabled(Notification notification) {
        String kind = preferenceKind(notification.getKind());
        return kind != null && preferenceRepository.findByKindAndUserId(kind, notification.getUserId())
                .map(pref -> !pref.isEmailEnabled())
                .orElse(false);
    }

    /**
     * 예약 시각이 지난 인앱 알림과 메일을 처리한다. 트랜잭션 밖에서 부른다 (단계마다 자기 트랜잭션을 연다).
     */
    public void dispatchPendingNotifications() {
        OffsetDateTime now = OffsetDateTime.now(clock);

        // 1. 인앱 알림 전달 처리 (외부 호출이 없어 한 트랜잭션)
        transactions.executeWithoutResult(status -> deliverInApp(now));

        // 2. 발송 중 멈춘 메일 정리
        transactions.executeWithoutResult(status -> giveUpStuckEmails(now));

        // 3. 메일 발송 (NTF-05): 한 건씩
        List<Long> pendingEmailIds = transactions.execute(status -> notificationRepository
                .findPendingEmailNotifications(EmailDeliveryStatus.PENDING, now, PageRequest.of(0, EMAIL_BATCH_SIZE))
                .stream().map(Notification::getId).toList());
        if (pendingEmailIds == null) {
            return;
        }
        for (Long id : pendingEmailIds) {
            try {
                sendEmail(id);
            } catch (RuntimeException e) {
                // 한 건의 DB 오류로 나머지 메일을 멈추지 않는다
                log.error("Failed to process notification email {}", id, e);
            }
        }
    }

    private void deliverInApp(OffsetDateTime now) {
        List<Notification> pendingInApp = notificationRepository.findPendingNotifications(
                "PENDING", now, PageRequest.of(0, IN_APP_BATCH_SIZE));
        for (Notification notification : pendingInApp) {
            try {
                notification.markDelivered(now);
            } catch (Exception e) {
                log.error("Failed to mark notification {} as delivered", notification.getId(), e);
                notification.recordDeliveryFailure(e.getMessage());
            }
        }
    }

    private void giveUpStuckEmails(OffsetDateTime now) {
        int stuck = notificationRepository.failStuckEmails(now.minus(SENDING_TIMEOUT), STUCK_SENDING_ERROR);
        if (stuck > 0) {
            log.warn("{} notification emails were stuck in SENDING for over {}; marked FAILED without resending",
                    stuck, SENDING_TIMEOUT);
        }
    }

    /** 보내기 전 SENDING 커밋 → 발송(트랜잭션 밖) → 결과 커밋 */
    private void sendEmail(Long id) {
        EmailMessage message = transactions.execute(status -> claim(id));
        if (message == null) {
            return;
        }
        try {
            // 동기 발송: 실패하면 예외 → FAILED 로 기록 (비동기 send 는 실패를 삼켜 늘 SENT 로 기록됐다)
            emailSender.sendNow(message);
        } catch (Exception e) {
            log.error("Failed to send notification email for notification {}", id, e);
            transactions.executeWithoutResult(status -> notificationRepository.findById(id)
                    .ifPresent(n -> n.recordEmailFailure(e.getMessage())));
            return;
        }
        // 여기서 커밋이 실패하면 SENDING 으로 남고, SENDING_TIMEOUT 뒤 다시 보내지 않고 FAILED 가 된다
        transactions.executeWithoutResult(status -> notificationRepository.findById(id)
                .ifPresent(n -> n.recordEmailSuccess(OffsetDateTime.now(clock))));
    }

    /**
     * 보낼 메일이면 SENDING 으로 바꾸고 메시지를 준다.
     *
     * @return 보내지 않을 메일(수신 끔, 인증 안 됨, 이미 다른 곳에서 처리)이면 null
     */
    private EmailMessage claim(Long id) {
        Notification notification = notificationRepository.findById(id).orElse(null);
        if (notification == null || notification.getEmailStatus() != EmailDeliveryStatus.PENDING) {
            return null;
        }
        if (isEmailDisabled(notification)) {
            notification.recordEmailSkipped();
            return null;
        }
        AppUser user = appUserRepository.findById(notification.getUserId()).orElse(null);
        if (user == null || !user.hasVerifiedEmail()) {
            notification.recordEmailFailure("Email unverified or user not found");
            return null;
        }
        // 조건부 UPDATE: PENDING 일 때만 SENDING 으로 (같은 메일을 두 곳에서 동시에 집지 않게)
        if (notificationRepository.claimEmail(id, OffsetDateTime.now(clock)) == 0) {
            return null;
        }
        return new EmailMessage(user.getEmail(), notification.getTitle(), notification.getBody());
    }
}
