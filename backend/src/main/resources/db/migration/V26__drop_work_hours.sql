-- 근무 시간 칸 없앰(2026-10-26 사용자 결정, docs/decisions/2026-10-26-flexible-work-hours.md).
--   유연근무제라 사람·파트마다 출퇴근·점심시간이 달라 회사 하나의 근무 시간(V21)이 맞지 않았다.
--   시간차는 본인이 고른 시작 시각부터 시간 수만큼이고(leave_requests.start_time·end_time 은 그대로), 반차는 정오로만 나눈다.
ALTER TABLE leave_policy DROP COLUMN work_start_time;
ALTER TABLE leave_policy DROP COLUMN lunch_start_time;
ALTER TABLE leave_policy DROP COLUMN lunch_end_time;
ALTER TABLE leave_policy DROP COLUMN work_end_time;
ALTER TABLE leave_policy DROP COLUMN half_day_split_time;
