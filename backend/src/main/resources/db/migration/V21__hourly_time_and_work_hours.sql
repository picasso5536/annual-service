-- 시간차 시간대와 근무 시간(2026-10-23 사용자 결정).
--   시간차는 시작 시각(시·분)을 고르고, 끝 시각은 시간 수만큼(점심시간을 지나면 그만큼 늦게) 정해 저장한다.
--   같은 날 반차와 시각이 겹치는 시간차는 막는다. 반차 시각은 연차 정책의 근무 시간에서 정한다.
--   예전 시간차(시각 없음)는 NULL 로 남는다.
ALTER TABLE leave_requests ADD COLUMN start_time TIME;
ALTER TABLE leave_requests ADD COLUMN end_time TIME;

-- 근무 시간: 출근·점심·퇴근, 오전·오후 반차 경계(오전 반차 = 출근~경계, 오후 반차 = 경계~퇴근)
ALTER TABLE leave_policy ADD COLUMN work_start_time TIME NOT NULL DEFAULT '09:00';
ALTER TABLE leave_policy ADD COLUMN lunch_start_time TIME NOT NULL DEFAULT '12:00';
ALTER TABLE leave_policy ADD COLUMN lunch_end_time TIME NOT NULL DEFAULT '13:00';
ALTER TABLE leave_policy ADD COLUMN work_end_time TIME NOT NULL DEFAULT '18:00';
ALTER TABLE leave_policy ADD COLUMN half_day_split_time TIME NOT NULL DEFAULT '14:00';
