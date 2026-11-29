package com.siot.backend.checklist.repository;

import com.siot.backend.checklist.domain.MemberLifeChange;
import com.siot.backend.checklist.domain.MemberLifeChangeId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface MemberLifeChangeRepository extends JpaRepository<MemberLifeChange, MemberLifeChangeId> {

    List<MemberLifeChange> findByUserId(Long userId);

    Optional<MemberLifeChange> findByUserIdAndLifeChangeCode(Long userId, String lifeChangeCode);

    /** 기준일이 기간 안에 있는 생활 변화 (NTF-08 체류지 변경 신고 마감 알림) */
    List<MemberLifeChange> findByLifeChangeCodeAndBaseDateBetween(String lifeChangeCode, LocalDate from, LocalDate to);

    /** NTF-07 생활 변화 할 일 안내 변경 알림 대상 */
    List<MemberLifeChange> findByLifeChangeCode(String lifeChangeCode);

    void deleteByUserIdAndLifeChangeCode(Long userId, String lifeChangeCode);

    void deleteByUserId(Long userId);

    /**
     * 등록한 생활 변화가 없을 때만 넣는다. 같은 요청이 동시에 와도 키 충돌(500)이 나지 않게 (BE #54).
     * 기준일은 조회한 엔티티로 바꾼다
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO member_life_change (user_id, life_change_code, base_date, created_at, updated_at)
            VALUES (:userId, :code, :baseDate, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (user_id, life_change_code) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("userId") Long userId, @Param("code") String code,
                       @Param("baseDate") LocalDate baseDate);
}
