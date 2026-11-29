-- NTF-05 알림 메일을 한 건씩 짧은 트랜잭션으로 보낸다 (BE #51).
--   보내기 직전에 email_status = 'SENDING', locked_at = 집은 시각으로 커밋하고, 보낸 뒤 SENT / FAILED 를 커밋한다.
--   locked_at 이 오래된 SENDING(발송 중 서버 재시작, 결과 커밋 실패)은 보냈는지 알 수 없으므로 다시 보내지 않고 FAILED 로 바꾼다.
ALTER TABLE notification
    DROP CONSTRAINT ck_notification_email_status,
    ADD CONSTRAINT ck_notification_email_status
        CHECK (email_status IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'SKIPPED'));

COMMENT ON COLUMN notification.locked_at IS 'NTF-05 메일 발송을 시작한 시각 (email_status = SENDING 일 때)';

-- 멈춘 SENDING 찾기 (보통 0~1건)
CREATE INDEX idx_notification_email_sending ON notification (locked_at) WHERE email_status = 'SENDING';
