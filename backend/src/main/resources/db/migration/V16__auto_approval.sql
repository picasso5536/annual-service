-- 자동 승인(팀 설정, 2026-10-20 사용자 승인, docs/decisions/2026-10-20-auto-approval-and-mail-cc.md).
-- 신청 하나에 적용하는 설정 = 그 신청을 결재할 팀장이 있는 부서의 설정. 결재 팀장이 없으면 자가 승인할 수 있는 사람은
-- 본인 설정, 그 밖(팀장이 위로 끝까지 없는 부서)은 연차 정책의 "팀장 없는 부서" 설정. 모두 기본 꺼짐.

-- 부서: 그 부서 팀장이 "팀 › 설정"에서 켠다
ALTER TABLE departments ADD COLUMN auto_approve_requests BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE departments ADD COLUMN auto_approve_cancellations BOOLEAN NOT NULL DEFAULT FALSE;

-- 본인: 자가 승인할 수 있는 사람(최상위 부서 팀장·인사관리자·시스템 관리자)의 내 연차 자동 승인
ALTER TABLE employees ADD COLUMN self_auto_approve_requests BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE employees ADD COLUMN self_auto_approve_cancellations BOOLEAN NOT NULL DEFAULT FALSE;

-- 팀장 없는 부서: 인사관리자가 정한다
ALTER TABLE leave_policy ADD COLUMN leadless_auto_approve_requests BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE leave_policy ADD COLUMN leadless_auto_approve_cancellations BOOLEAN NOT NULL DEFAULT FALSE;

-- 신청 건: 결재자의 마지막 처리가 설정에 따라 자동이었는지. 승인·취소 요청 중이면 승인이, 취소면 취소가 자동이었다는 뜻
ALTER TABLE leave_requests ADD COLUMN auto_approved BOOLEAN NOT NULL DEFAULT FALSE;
