-- 일정 시각을 다시 저장한다(2026-10-26 사용자 결정: 제목·시각·내용을 "일정 안내 메일 작성" 창에서 정하고 저장).
-- V27 에서 지운 시작·끝 시각 칸과 제약을 되살린다. 비우면 종일 일정, 끝 시각은 시작 시각이 있을 때만.
-- 장소·비고는 되살리지 않는다(메일 내용 = 상세 내용에 쓴다).
ALTER TABLE calendar_events ADD COLUMN start_time TIME;
ALTER TABLE calendar_events ADD COLUMN end_time TIME;
ALTER TABLE calendar_events ADD CONSTRAINT chk_calendar_events_time
    CHECK (end_time IS NULL OR start_time IS NOT NULL);
