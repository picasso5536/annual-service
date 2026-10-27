-- 일반 포상 중 휴가로 쓴 일수(2026-10-27 사용자 요청: 연차를 쓰면 포상휴가가 먼저 차감된다).
-- used 는 그대로 전체 사용 일수이고, 그중 포상에서 나간 몫을 따로 남긴다(잔여 계산은 바뀌지 않는다).
ALTER TABLE leave_balances ADD COLUMN award_used NUMERIC(6,3) NOT NULL DEFAULT 0;

-- 이미 있는 잔액: 그 기간에 쓴 휴가가 포상부터 나간 것으로 본다(포상 일수와 사용 일수 중 작은 쪽)
UPDATE leave_balances SET award_used = LEAST(GREATEST(awarded, 0), used) WHERE awarded > 0 AND used > 0;
