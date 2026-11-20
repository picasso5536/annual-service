-- 휴직(2026-11-17 회사 답·사용자 결정, docs/decisions/2026-11-17-leave-of-absence.md).
-- 직원 상태(재직·퇴사)는 그대로 두고 휴직은 기간 기록으로 남긴다. "오늘이 확정된 휴직 기간 안이면 휴직 중"으로 판단한다.
-- 휴직 종류는 인사관리자가 시스템 설정 › 휴직 종류에서 관리한다. 이 파일은 두 표를 모두 만들고, 기록 표의 엔티티는 다음 단계에서 붙인다.

-- 휴직 종류: 이름 | 구분(법정·약정) | 연차 계산(출근으로 봄·비율로 줄임) | 최대 기간(숫자 + 일·개월, 비우면 제한 없음) | 사유 필수.
-- 최대 기간은 한 번 신청의 상한이다(육아휴직은 자녀마다 따로 세고 나눠 쓸 수 있어 사람별 합계로 막지 않는다).
-- 개월 상한(120개월)은 화면·서비스가 따로 지키고, DB 는 넉넉한 1~3650 만 막는다.
-- 지워도 휴직 기록은 이름·구분·연차 계산을 스냅샷으로 남기므로 그대로다(기록의 type_id 만 비워진다).
CREATE TABLE absence_types (
    id                    BIGSERIAL PRIMARY KEY,
    name                  VARCHAR(60) NOT NULL,
    category              VARCHAR(12) NOT NULL,
    counts_as_attendance  BOOLEAN     NOT NULL,  -- 연차 계산에서 출근으로 봄(TRUE) / 휴직한 근무일 비율만큼 줄임(FALSE)
    max_amount            INTEGER,
    max_unit              VARCHAR(6),
    reason_required       BOOLEAN     NOT NULL DEFAULT FALSE,
    sort_order            INTEGER     NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_absence_types_name UNIQUE (name),
    CONSTRAINT chk_absence_types_category CHECK (category IN ('STATUTORY', 'CONTRACTUAL')),
    CONSTRAINT chk_absence_types_max_unit CHECK (max_unit IN ('DAYS', 'MONTHS')),
    -- 최대 기간은 숫자와 단위를 함께 두거나 함께 비운다
    CONSTRAINT chk_absence_types_max_pair CHECK ((max_amount IS NULL) = (max_unit IS NULL)),
    CONSTRAINT chk_absence_types_max_amount CHECK (max_amount IS NULL OR max_amount BETWEEN 1 AND 3650)
);

-- 기본 휴직 종류 다섯 가지(결정 2, 2026-11-19 사용자 결정). 마이그레이션에서 한 번만 넣는다: 이미 쓰던 DB 에도 들어가고,
-- 관리자가 지운 종류가 재시작 때 되살아나지 않는다.
--   육아휴직: 출근으로 봄(근로기준법 제60조 제6항). 조건(부모 각각 3개월 이상 등)을 시스템이 모르므로 상한은 최대치 18개월이다.
--   가족돌봄휴직: 남녀고용평등법 제22조의2, 연 합계 90일. 시스템의 최대 기간은 한 번 신청의 상한이라 연 합계로는 막지 않고,
--     결재자에게 같은 해 같은 종류의 사용 일수를 보여 준다.
--   업무상 재해 휴직: 출근으로 봄(근로기준법 제60조 제6항).
--   병역 휴직: 병역법 제74조. 법제처 해석(20-0289)에 따라 소정근로일수에서 빼므로 "비율로 줄임"이다.
--   약정 휴직(개인 사유): 회사와 약정한 휴직. 사유 필수.
INSERT INTO absence_types (name, category, counts_as_attendance, max_amount, max_unit, reason_required, sort_order) VALUES
    ('육아휴직',             'STATUTORY',   TRUE,  18,   'MONTHS', FALSE, 0),
    ('가족돌봄휴직',         'STATUTORY',   FALSE, 90,   'DAYS',   FALSE, 1),
    ('업무상 재해 휴직',     'STATUTORY',   TRUE,  NULL, NULL,     FALSE, 2),
    ('병역 휴직',            'STATUTORY',   FALSE, NULL, NULL,     FALSE, 3),
    ('약정 휴직(개인 사유)', 'CONTRACTUAL', FALSE, NULL, NULL,     TRUE,  4);

-- 휴직 기록: 사원 신청(REQUEST, 결재 대기에서 시작)과 인사관리자 강제 등록(REGISTER, 처음부터 승인).
-- 종류 이름·구분·연차 계산은 신청 시점 값을 남긴다(종류를 나중에 바꾸거나 지워도 지난 계산은 그대로).
-- 날짜는 겹침 조회를 하려고 평문 DATE 로 둔다. 사유·반려 사유·취소 사유는 개인정보라 앱이 암호화해 넣으므로 TEXT 다(V33 과 같다).
-- 상태: 결재 대기(PENDING) · 승인(APPROVED) · 반려(REJECTED) · 철회(WITHDRAWN, 사원이 대기 중에) · 취소(CANCELLED, 인사관리자).
-- 기간 변경(조기 복직·연장)은 인사관리자가 end_date 를 바꾼다(따로 칸이 없다). 한 사람의 대기·승인 휴직끼리 겹침 금지는 앱이 지킨다.
CREATE TABLE leave_of_absences (
    id                    BIGSERIAL PRIMARY KEY,
    employee_id           BIGINT      NOT NULL,
    type_id               BIGINT,
    type_name             VARCHAR(60) NOT NULL,
    category              VARCHAR(12) NOT NULL,
    counts_as_attendance  BOOLEAN     NOT NULL,
    start_date            DATE        NOT NULL,
    end_date              DATE        NOT NULL,
    reason                TEXT,
    kind                  VARCHAR(10) NOT NULL,
    status                VARCHAR(10) NOT NULL,
    auto_approved         BOOLEAN     NOT NULL DEFAULT FALSE,  -- 부서 자동 승인·본인 결재로 바로 승인됐는지
    decided_by            BIGINT,
    decided_at            TIMESTAMPTZ,
    reject_reason         TEXT,
    cancelled_by          BIGINT,
    cancelled_at          TIMESTAMPTZ,
    cancel_reason         TEXT,
    created_by            BIGINT,  -- 신청한 사람(사원 본인) 또는 강제 등록한 인사관리자
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    version               BIGINT      NOT NULL DEFAULT 0,  -- 낙관적 락: 두 사람이 같은 신청을 동시에 처리
    CONSTRAINT chk_leave_of_absences_category CHECK (category IN ('STATUTORY', 'CONTRACTUAL')),
    CONSTRAINT chk_leave_of_absences_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_leave_of_absences_kind CHECK (kind IN ('REQUEST', 'REGISTER')),
    CONSTRAINT chk_leave_of_absences_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'CANCELLED')),
    CONSTRAINT fk_leave_of_absences_employee FOREIGN KEY (employee_id) REFERENCES employees (id) ON DELETE CASCADE,
    CONSTRAINT fk_leave_of_absences_type FOREIGN KEY (type_id) REFERENCES absence_types (id) ON DELETE SET NULL,
    CONSTRAINT fk_leave_of_absences_decided_by FOREIGN KEY (decided_by) REFERENCES employees (id) ON DELETE SET NULL,
    CONSTRAINT fk_leave_of_absences_cancelled_by FOREIGN KEY (cancelled_by) REFERENCES employees (id) ON DELETE SET NULL,
    CONSTRAINT fk_leave_of_absences_created_by FOREIGN KEY (created_by) REFERENCES employees (id) ON DELETE SET NULL
);
CREATE INDEX idx_leave_of_absences_employee ON leave_of_absences (employee_id, start_date);
CREATE INDEX idx_leave_of_absences_status ON leave_of_absences (status, created_at DESC);
