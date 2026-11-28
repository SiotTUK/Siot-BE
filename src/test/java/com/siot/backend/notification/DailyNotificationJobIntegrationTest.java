package com.siot.backend.notification;

import com.siot.backend.TestcontainersConfiguration;
import com.siot.backend.global.config.ClockConfig;
import com.siot.backend.notification.scheduler.NotificationScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #46: cron 이 부르는 매일 9시 알림 작업 경로 ({@link NotificationScheduler#runDailyNotificationJob()}).
 * 생성 메서드를 빈으로 직접 부르면 메서드의 @Transactional 이 적용되지만, cron 경로는 같은 클래스 안의 호출이라
 * 적용되지 않았다. 회원 거주 정보(지연 로딩)를 읽는 체류지 변경 신고·자동차세 알림이 이 경로에서도 만들어져야 한다.
 * <p>
 * 작업은 DB 의 모든 회원을 보므로, 이 테스트가 만든 알림·일정·회원은 끝나면 지운다 (다른 테스트의 알림 수에 섞이지 않게).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DailyNotificationJobIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    NotificationScheduler notificationScheduler;

    private long notificationIdBefore;
    private Long userId;
    private Long scheduleId;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM notification WHERE notification_id > ?", notificationIdBefore);
        if (scheduleId != null) {
            jdbc.update("DELETE FROM calendar_schedule WHERE schedule_id = ?", scheduleId);
        }
        if (userId != null) {
            jdbc.update("DELETE FROM app_user WHERE user_id = ?", userId);
        }
    }

    @Test
    void dailyJobCreatesResidenceReportAndCarTaxNotifications() {
        notificationIdBefore = jdbc.queryForObject("SELECT COALESCE(MAX(notification_id), 0) FROM notification", Long.class);
        LocalDate today = LocalDate.now(ClockConfig.KST);
        LocalDate moveDate = today.minusDays(8); // 체류지 변경 신고 마감(이사일 + 15일)이 D-7
        userId = jdbc.queryForObject("""
                INSERT INTO app_user (email, password_hash, user_type) VALUES (?, 'x', 'LIVING') RETURNING user_id""",
                Long.class, "daily-job-" + UUID.randomUUID() + "@example.com");
        jdbc.update("INSERT INTO member_residence (user_id, residence) VALUES (?, 'CAR')", userId);
        jdbc.update("INSERT INTO member_life_change (user_id, life_change_code, base_date) VALUES (?, 'LC-01', ?)",
                userId, moveDate);
        // 오늘 납부를 시작하는 자동차세 일정 (자차가 있는 회원만 대상)
        scheduleId = jdbc.queryForObject("""
                INSERT INTO calendar_schedule (kind, starts_on, ends_on) VALUES ('TAX_CAR', ?, ?) RETURNING schedule_id""",
                Long.class, today, today.plusDays(14));

        notificationScheduler.runDailyNotificationJob();

        assertThat(jdbc.queryForList("SELECT source_key FROM notification WHERE user_id = ?", String.class, userId))
                .contains("residence_report:%d:%s:7".formatted(userId, moveDate),
                        "tax:start:%d:%d".formatted(scheduleId, userId));
    }
}
