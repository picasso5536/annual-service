-- 개인정보 칸 암호화 1/2: 칸 모양만 바꾼다(2026-10-29 결정, docs/decisions/2026-10-29-personal-data-encryption.md).
-- 기존 값을 암호문으로 바꾸고 email_hash 를 채우는 일은 다음 자바 마이그레이션 V34(키가 필요해 SQL 로는 못 한다)가 한다.

-- 암호문은 원문보다 길다("v1:" + Base64(nonce 12 + 원문 + 태그 16), 한글 500자 사유 → 약 2,000자).
-- 길이 제한은 화면·DTO 검사가 원문 기준으로 계속 한다
ALTER TABLE employees
    ALTER COLUMN email TYPE TEXT,
    ALTER COLUMN name  TYPE TEXT,
    ALTER COLUMN phone TYPE TEXT;

ALTER TABLE leave_requests
    ALTER COLUMN reason        TYPE TEXT,
    ALTER COLUMN reject_reason TYPE TEXT,
    ALTER COLUMN cancel_reason TYPE TEXT;

ALTER TABLE leave_awards
    ALTER COLUMN reason        TYPE TEXT,
    ALTER COLUMN reject_reason TYPE TEXT,
    ALTER COLUMN revoke_reason TYPE TEXT;

ALTER TABLE calendar_events
    ALTER COLUMN title   TYPE TEXT,
    ALTER COLUMN content TYPE TEXT;

ALTER TABLE notifications
    ALTER COLUMN title   TYPE TEXT,
    ALTER COLUMN message TYPE TEXT;

ALTER TABLE audit_logs
    ALTER COLUMN actor_name TYPE TEXT,
    ALTER COLUMN detail     TYPE TEXT;

ALTER TABLE promotion_notices
    ALTER COLUMN email TYPE TEXT;

-- 이메일(로그인 아이디) 찾기용 지문: HMAC-SHA256(소문자 이메일) 16진수 64자리.
-- 암호문은 매번 달라 중복 금지를 걸 수 없으므로 중복 금지를 지문 칸으로 옮긴다. NOT NULL·UNIQUE 는 V34 가 값을 채운 뒤 건다
ALTER TABLE employees ADD COLUMN email_hash VARCHAR(64);
ALTER TABLE employees DROP CONSTRAINT uq_employees_email;

-- 예전 2단계 결재의 인사 직접 등록 사유. 쓰는 곳이 없고(모두 NULL) 개인정보 칸처럼 보여 헷갈리므로 지운다(추가 결정 7)
ALTER TABLE leave_requests DROP COLUMN hr_direct_reason;
