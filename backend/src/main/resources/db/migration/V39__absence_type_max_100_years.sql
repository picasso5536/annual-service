-- 휴직 종류의 최대 기간을 100년까지 정할 수 있게 한다(2026-11-20 사용자 결정, docs/decisions/2026-11-17-leave-of-absence.md).
-- 화면·서비스(AbsenceMaxUnit)는 일 1~36500, 개월 1~1200(100년)을 받는다. V38 의 DB 제약은 1~3650 이라 36500일을 넣으면
-- DB 가 막으므로 넉넉한 1~36500 으로 다시 만든다(개월 상한 1200 은 그대로 화면·서비스가 지킨다).
-- 최대 기간을 비운 종류는 한 번에 10년까지이고, 종류와 상관없이 한 건은 100년까지다(LeaveOfAbsenceService, 코드에 고정).
-- 이미 있는 값(1~3650)은 새 범위 안이라 바꿀 데이터는 없다.
ALTER TABLE absence_types DROP CONSTRAINT chk_absence_types_max_amount;
ALTER TABLE absence_types
    ADD CONSTRAINT chk_absence_types_max_amount CHECK (max_amount IS NULL OR max_amount BETWEEN 1 AND 36500);
