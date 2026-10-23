-- 묶음 신청(떨어진 날짜를 한 번에 신청)의 메일 대화(2026-10-23 사용자 답변).
--   신청 메일은 묶음 하나에 한 통이고, 건마다 나중에 오는 승인·반려·취소 메일은 그 묶음 메일의 답장으로 단다.
--   그래서 신청 건이 어느 묶음인지 남긴다: 같은 묶음의 첫 신청(시작일이 가장 이른 건) ID. 첫 신청은 자기 ID 다.
--   단건 신청·직접 등록·예전 신청은 NULL(지금처럼 건마다 대화).
ALTER TABLE leave_requests ADD COLUMN batch_root_id BIGINT
    REFERENCES leave_requests (id) ON DELETE SET NULL;

CREATE INDEX idx_leave_requests_batch_root ON leave_requests (batch_root_id) WHERE batch_root_id IS NOT NULL;
