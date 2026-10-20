-- 휴가 메일 참조(개인 설정, 2026-10-20 결정): 직원마다 "내 휴가 메일을 참조로 받을 사람"을 여러 명 고른다.
-- 고른 사람이 없으면(행이 없거나 고른 사람이 모두 퇴사) 재직자 전원(관리 전용 계정·본인 제외)에게 보낸다.
-- 퇴사자 행은 지우지 않고 조회 때 뺀다(복직하면 다시 받는다). 직원 행은 지우지 않지만 지우면 함께 지운다.

CREATE TABLE employee_mail_cc (
    employee_id    BIGINT      NOT NULL REFERENCES employees (id) ON DELETE CASCADE,
    cc_employee_id BIGINT      NOT NULL REFERENCES employees (id) ON DELETE CASCADE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_employee_mail_cc PRIMARY KEY (employee_id, cc_employee_id),
    CONSTRAINT ck_employee_mail_cc_not_self CHECK (employee_id <> cc_employee_id)
);

CREATE INDEX ix_employee_mail_cc_cc ON employee_mail_cc (cc_employee_id);
