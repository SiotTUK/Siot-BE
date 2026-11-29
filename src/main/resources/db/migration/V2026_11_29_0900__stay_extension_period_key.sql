-- CL-05 체류기간 연장의 완료 기록을 체류 만료일 회차로 옮긴다 (BE #49).
--   이제 CL-05 의 period_key 는 체류 만료일(YYYY-MM-DD)이다. 연장 후 새 만료일을 저장하면 새 회차라 다시 TODO 가 된다.
--   예전 기록('')은 어느 만료일의 것인지 남아 있지 않으므로, 지금 만료일의 기록으로 본다 (배포 전후로 화면이 바뀌지 않게).
--   그 회차에 이미 기록이 있거나 만료일이 없는 회원의 '' 기록은 화면에 쓰이지 않으므로 지운다.
UPDATE checklist_progress cp
SET period_key = to_char(u.stay_expiry, 'YYYY-MM-DD')
FROM app_user u, guide g
WHERE cp.user_id = u.user_id
  AND cp.guide_id = g.guide_id
  AND g.code = 'CL-05'
  AND cp.period_key = ''
  AND u.stay_expiry IS NOT NULL
  AND NOT EXISTS (SELECT 1
                  FROM checklist_progress other
                  WHERE other.user_id = cp.user_id
                    AND other.guide_id = cp.guide_id
                    AND other.period_key = to_char(u.stay_expiry, 'YYYY-MM-DD'));

DELETE FROM checklist_progress cp
USING guide g
WHERE cp.guide_id = g.guide_id
  AND g.code = 'CL-05'
  AND cp.period_key = '';

COMMENT ON COLUMN checklist_progress.period_key IS
    '회차: '''' = 한 번만 하는 항목, YYYY-MM = 세금 납부 회차, YYYY-MM-DD = 생활 변화 기준일·체류 만료일(CL-05)';
