-- 일반 포상휴가(2026-10-23 사용자 요구·결정, docs/decisions/2026-10-23-general-award-leave.md).
-- 관리자가 정한 포상 항목(이름·설명·일수)을 직원이 신청하거나 인사관리자가 바로 지급한다. 승인·지급되면 그날이 속한
-- 연차 기간 잔여에 일수를 더하고, 기간이 끝나면 남은 연차와 함께 소멸한다(이월 없음). 장기근속 포상은 그대로다.

-- 잔액: 그 기간에 더한 포상 일수(승인·지급 − 회수). 잔여 = 부여 + 포상 + 이월 − 사용 − 소멸.
-- 부여(granted)와 따로 둔다: 매일 연차 부여가 granted 를 다시 계산해 덮어쓴다.
ALTER TABLE leave_balances ADD COLUMN awarded NUMERIC(6,3) NOT NULL DEFAULT 0;

-- 포상 항목: 이름 | 설명 | 일수(0.5일 단위 0.5~30). 지워도 신청·지급 기록은 스냅샷이라 남는다.
CREATE TABLE award_items (
    id           BIGSERIAL PRIMARY KEY,
    name         VARCHAR(60)  NOT NULL,
    description  VARCHAR(500),
    days         NUMERIC(4,1) NOT NULL,
    sort_order   INTEGER      NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_award_items_days CHECK (days >= 0.5 AND days <= 30)
);

-- 포상 기록: 직원 신청(REQUEST, 결재 대기에서 시작)과 인사관리자 지급(GRANT, 처음부터 승인).
-- 항목 이름·설명·일수는 신청·지급 시점 값을 남긴다(항목을 나중에 바꾸거나 지워도 기록은 그대로).
-- applied_year: 일수를 더한 잔액 행의 연차 기간(승인·지급된 날이 속한 기간). 회수는 이 행에서 뺀다.
CREATE TABLE leave_awards (
    id                BIGSERIAL PRIMARY KEY,
    employee_id       BIGINT       NOT NULL,
    item_id           BIGINT,
    item_name         VARCHAR(60)  NOT NULL,
    item_description  VARCHAR(500),
    days              NUMERIC(4,1) NOT NULL,
    kind              VARCHAR(10)  NOT NULL,
    status            VARCHAR(10)  NOT NULL,
    reason            VARCHAR(500),
    applied_year      INTEGER,
    auto_approved     BOOLEAN      NOT NULL DEFAULT FALSE,
    decided_by        BIGINT,
    decided_at        TIMESTAMPTZ,
    reject_reason     VARCHAR(500),
    revoked_by        BIGINT,
    revoked_at        TIMESTAMPTZ,
    revoke_reason     VARCHAR(500),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version           BIGINT       NOT NULL DEFAULT 0,  -- 낙관적 락: 두 사람이 같은 신청을 동시에 처리
    CONSTRAINT chk_leave_awards_kind CHECK (kind IN ('REQUEST', 'GRANT')),
    CONSTRAINT chk_leave_awards_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'REVOKED')),
    CONSTRAINT fk_leave_awards_employee FOREIGN KEY (employee_id) REFERENCES employees (id) ON DELETE CASCADE,
    CONSTRAINT fk_leave_awards_item FOREIGN KEY (item_id) REFERENCES award_items (id) ON DELETE SET NULL,
    CONSTRAINT fk_leave_awards_decided_by FOREIGN KEY (decided_by) REFERENCES employees (id) ON DELETE SET NULL,
    CONSTRAINT fk_leave_awards_revoked_by FOREIGN KEY (revoked_by) REFERENCES employees (id) ON DELETE SET NULL
);
CREATE INDEX idx_leave_awards_employee ON leave_awards (employee_id, created_at DESC);
CREATE INDEX idx_leave_awards_status ON leave_awards (status, created_at DESC);

-- 포상 신청 자동 승인(인사관리자가 켜고 끈다). 켜면 신청과 함께 승인된다. 기본 꺼짐.
ALTER TABLE leave_policy ADD COLUMN award_auto_approve BOOLEAN NOT NULL DEFAULT FALSE;
