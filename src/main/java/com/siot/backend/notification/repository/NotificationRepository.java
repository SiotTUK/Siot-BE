package com.siot.backend.notification.repository;

import com.siot.backend.notification.domain.EmailDeliveryStatus;
import com.siot.backend.notification.domain.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Page<Notification> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    long countByUserIdAndReadAtIsNull(Long userId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
    @Query("UPDATE Notification n SET n.readAt = :readAt WHERE n.userId = :userId AND n.readAt IS NULL")
    int markAllAsReadByUserId(@Param("userId") Long userId, @Param("readAt") OffsetDateTime readAt);

    boolean existsByUserIdAndSourceKey(Long userId, String sourceKey);

    @Query("SELECT n FROM Notification n WHERE n.status = :status AND n.scheduledAt <= :currentTime ORDER BY n.scheduledAt ASC")
    List<Notification> findPendingNotifications(
            @Param("status") String status,
            @Param("currentTime") OffsetDateTime currentTime,
            Pageable pageable
    );

    @Query("SELECT n FROM Notification n WHERE n.emailStatus = :emailStatus AND n.scheduledAt <= :currentTime ORDER BY n.scheduledAt ASC")
    List<Notification> findPendingEmailNotifications(
            @Param("emailStatus") EmailDeliveryStatus emailStatus,
            @Param("currentTime") OffsetDateTime currentTime,
            Pageable pageable
    );

    /**
     * NTF-05 (BE #51): 보내기 전에 PENDING → SENDING 으로 바꾼다. 다른 곳에서 먼저 바꿨으면 0
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Notification n
            SET n.emailStatus = com.siot.backend.notification.domain.EmailDeliveryStatus.SENDING, n.lockedAt = :now
            WHERE n.id = :id AND n.emailStatus = com.siot.backend.notification.domain.EmailDeliveryStatus.PENDING""")
    int claimEmail(@Param("id") Long id, @Param("now") OffsetDateTime now);

    /**
     * NTF-05 (BE #51): lockedBefore 전부터 SENDING 인 메일을 FAILED 로. 보냈는지 알 수 없으므로 다시 보내지 않는다
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Notification n
            SET n.emailStatus = com.siot.backend.notification.domain.EmailDeliveryStatus.FAILED,
                n.emailAttempts = n.emailAttempts + 1, n.emailLastError = :error
            WHERE n.emailStatus = com.siot.backend.notification.domain.EmailDeliveryStatus.SENDING
              AND n.lockedAt < :lockedBefore""")
    int failStuckEmails(@Param("lockedBefore") OffsetDateTime lockedBefore, @Param("error") String error);

    void deleteByUserId(Long userId);
}
