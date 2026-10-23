-- 경조사 규정의 일수 기준(2026-10-23 사용자 승인). 근무일 기준(주말·공휴일 제외) 또는 달력일 기준(주말·공휴일 포함).
-- 기존 규정은 지금처럼 근무일 기준이다.
ALTER TABLE special_leave_rules ADD COLUMN day_basis VARCHAR(20) NOT NULL DEFAULT 'WORKDAYS';
ALTER TABLE special_leave_rules ADD CONSTRAINT chk_special_leave_rules_day_basis
    CHECK (day_basis IN ('WORKDAYS', 'CALENDAR_DAYS'));

-- 신청 당시 규정의 일수 기준(규정 이름·일수처럼 신청에 남긴다. 규정을 나중에 바꿔도 이미 낸 신청의 일수는 그대로).
-- 규정 없이 낸 신청은 NULL, 이미 규정을 골라 낸 신청은 근무일 기준으로 셌다.
ALTER TABLE leave_requests ADD COLUMN special_rule_day_basis VARCHAR(20);
ALTER TABLE leave_requests ADD CONSTRAINT chk_leave_requests_special_rule_day_basis
    CHECK (special_rule_day_basis IS NULL OR special_rule_day_basis IN ('WORKDAYS', 'CALENDAR_DAYS'));
UPDATE leave_requests SET special_rule_day_basis = 'WORKDAYS' WHERE special_rule_name IS NOT NULL;
