-- 휴가 종류마다 "동료에게 종류 숨기기"(보안 점검 L15, 2026-10-20 결정).
-- 예전에는 병가·경조사만 코드에 고정해 숨겨서, 인사관리자가 새로 만든 민감한 종류(예: 난임치료)는 전 직원에게 보였다.
-- 켜면 본인·결재자(맡은 팀장·인사관리자·시스템 관리자)가 아닌 사람에게는 캘린더·대시보드에서 "휴가"로만 보인다.
-- 기존 병가·경조사는 지금처럼 숨긴다.

ALTER TABLE leave_types ADD COLUMN hidden_from_coworkers BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE leave_types SET hidden_from_coworkers = TRUE WHERE code IN ('SICK', 'CONDOLENCE');
