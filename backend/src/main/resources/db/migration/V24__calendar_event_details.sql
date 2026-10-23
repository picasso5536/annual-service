-- 일정 칸 추가(2026-10-23 사용자 결정, "일정 안내 메일 작성" 화면): 시각·장소·내용·비고와 참석 대상.
-- 모두 비워도 된다. 시작 시각을 비우면 종일 일정(all_day 는 달력 막대 표시용으로 그대로 둔다).
ALTER TABLE calendar_events ADD COLUMN start_time TIME;
ALTER TABLE calendar_events ADD COLUMN end_time TIME;
ALTER TABLE calendar_events ADD COLUMN location VARCHAR(200);
ALTER TABLE calendar_events ADD COLUMN description VARCHAR(2000);
ALTER TABLE calendar_events ADD COLUMN note VARCHAR(1000);
-- 끝 시각만 있는 일정은 없다(같은 날 끝 시각이 시작보다 늦어야 하는 검사는 서버에서 한다)
ALTER TABLE calendar_events ADD CONSTRAINT chk_calendar_events_time
    CHECK (end_time IS NULL OR start_time IS NOT NULL);

-- 참석 대상: 팀(부서) 또는 사용자 하나씩. 앱 알림을 받는 사람이고, 안내 메일 받는 사람의 기본값이다.
-- 일정·부서·사용자가 지워지면 함께 지운다. 메일 받는 사람·제목·내용은 저장하지 않는다(보낼 때만 쓴다).
CREATE TABLE calendar_event_attendees (
    id             BIGSERIAL PRIMARY KEY,
    event_id       BIGINT NOT NULL,
    department_id  BIGINT,
    employee_id    BIGINT,
    CONSTRAINT fk_cea_event FOREIGN KEY (event_id) REFERENCES calendar_events (id) ON DELETE CASCADE,
    CONSTRAINT fk_cea_department FOREIGN KEY (department_id) REFERENCES departments (id) ON DELETE CASCADE,
    CONSTRAINT fk_cea_employee FOREIGN KEY (employee_id) REFERENCES employees (id) ON DELETE CASCADE,
    CONSTRAINT chk_cea_one_target CHECK ((department_id IS NULL) <> (employee_id IS NULL)),
    CONSTRAINT uq_cea_department UNIQUE (event_id, department_id),
    CONSTRAINT uq_cea_employee UNIQUE (event_id, employee_id)
);
CREATE INDEX idx_cea_event ON calendar_event_attendees (event_id);
