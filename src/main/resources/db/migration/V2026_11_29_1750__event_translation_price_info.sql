-- EVE-02·COM-02 행사 요금 안내도 회원 언어로 보여 준다.
--   원문은 event.price_info 에 두고, en/zh/vi 번역만 event_translation.price_info 에 저장한다 (ko 행은 NULL).
ALTER TABLE event_translation ADD COLUMN price_info TEXT NULL;

COMMENT ON COLUMN event_translation.price_info IS '번역한 요금 안내 (en/zh/vi 행만, 원문은 event.price_info)';

-- 요금 안내가 있는 보이는 행사는 다음 번역 주기에 다시 번역한다 (source_revision 이 다르면 다시 번역).
--   잠긴 번역 칸(*_locked)은 다시 번역해도 덮어쓰지 않는다.
UPDATE event_translation t
SET source_revision = NULL
FROM event e
WHERE t.event_id = e.event_id
  AND t.language IN ('en', 'zh', 'vi')
  AND e.status = 'ACTIVE'
  AND btrim(coalesce(e.price_info, '')) <> '';
