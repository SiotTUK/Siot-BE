package com.siot.backend.notification.domain;

/**
 * 알림 이메일 발송 상태 (NTF-05).
 * 이메일 발송 대상이 아닌 알림은 상태 값이 null 이다.
 * <pre>
 * PENDING → SENDING → SENT / FAILED,  PENDING → SKIPPED / FAILED(인증 안 된 메일)
 * </pre>
 */
public enum EmailDeliveryStatus {
    PENDING,
    /**
     * 보내기 직전에 커밋한 상태 (BE #51). notification.locked_at = 집은 시각.
     * 오래 이 상태로 남으면(발송 중 서버 재시작 등) 보냈는지 알 수 없어 다시 보내지 않고 FAILED 로 바꾼다
     */
    SENDING,
    SENT,
    FAILED,
    /** 회원이 그 알림 종류의 이메일 수신을 꺼서 보내지 않음 (NTF-03 emailEnabled=false) */
    SKIPPED
}
