-- 일정에는 제목만 남긴다(2026-10-26 사용자 결정: "캘린더에 일정을 등록할 때는 제목만, 상세 내용 = 메일").
-- 시각·장소·내용·비고는 "일정 내용 작성" 창에서 안내 메일 내용을 채우는 데만 쓰고 저장하지 않는다.
-- 참석 대상(calendar_event_attendees)은 그대로 둔다(보이는 사람·알림 받는 사람).
ALTER TABLE calendar_events DROP CONSTRAINT chk_calendar_events_time;
ALTER TABLE calendar_events DROP COLUMN start_time;
ALTER TABLE calendar_events DROP COLUMN end_time;
ALTER TABLE calendar_events DROP COLUMN location;
ALTER TABLE calendar_events DROP COLUMN description;
ALTER TABLE calendar_events DROP COLUMN note;
