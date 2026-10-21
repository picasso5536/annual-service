-- 연차 부여·소멸 작업의 실행 시각(매일 한 번, 한국 시각). 정책 › 연차 정책 탭에서 시·분을 고른다(2026-10-21 사용자 승인).
-- 예전에는 01:00 고정이었다. 기본값이 같아 마이그레이션 직후 동작은 그대로다.
ALTER TABLE leave_policy ADD COLUMN grant_run_time TIME NOT NULL DEFAULT '01:00';
