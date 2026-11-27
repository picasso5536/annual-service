-- 휴가 행에 "인사관리자가 직접 등록한 휴가"인지 남긴다(2026-11-27 사용자 결정).
-- 그동안은 직접 등록도 보통 신청과 같은 행으로 저장하고 바로 승인만 해서, 나중의 취소·강제 취소 메일이 그 휴가가
-- 직접 등록한 것인지 알 수 없어 사유 줄을 "신청 사유"로 썼다. 이 칸이 true 면 그 휴가의 모든 메일이 "등록 사유"를 쓴다.
-- 이미 있는 행은 직접 등록이었는지 알 수 없어 false 로 둔다(이 칸이 생긴 뒤 등록한 휴가부터 적용).
-- 자동 승인 여부(auto_approved)와는 다른 축이다: 이 칸은 "누가 만들었나", auto_approved 는 "어떻게 승인됐나".
ALTER TABLE leave_requests
    ADD COLUMN direct_registered BOOLEAN NOT NULL DEFAULT FALSE;
