package com.siot.backend.checklist.repository;

import com.siot.backend.checklist.domain.ChecklistProgress;
import com.siot.backend.checklist.domain.ChecklistProgressId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChecklistProgressRepository extends JpaRepository<ChecklistProgress, ChecklistProgressId> {

    List<ChecklistProgress> findByUserId(Long userId);

    Optional<ChecklistProgress> findByUserIdAndGuideIdAndPeriodKey(Long userId, Long guideId, String periodKey);

    void deleteByUserId(Long userId);

    /**
     * 회차 기록이 없을 때만 넣는다. 같은 요청이 동시에 와도 키 충돌(500)이 나지 않게 (BE #54).
     * 넣은 뒤 상태는 조회한 엔티티로 바꾼다
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO checklist_progress (user_id, guide_id, period_key, status, updated_at)
            VALUES (:userId, :guideId, :periodKey, :status, CURRENT_TIMESTAMP)
            ON CONFLICT (user_id, guide_id, period_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("userId") Long userId, @Param("guideId") Long guideId,
                       @Param("periodKey") String periodKey, @Param("status") String status);
}
