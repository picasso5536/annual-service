-- 쓰지 않는 옛 칸 9개를 지운다(2026-11-16 사용자 결정). 모두 엔티티에서 이미 빠졌거나(읽지 않음) 다른 칸을 따라 저장만 하던 칸이다.
--   employees.self_auto_approve_requests·self_auto_approve_cancellations: 예전 "내 연차 자동 승인"(V17). 2026-10-20 본인 설정을 없앴다
--   leave_policy.lead_approval_required: 예전 2단계 결재 스위치. 단일 결재로 바뀌어 읽지 않았다
--   leave_policy.carry_over_enabled·max_carry_over_days: 남은 연차 이월 스위치·한도. 2026-10-20 이월을 없앴다
--   leave_requests.lead_approver_id·lead_approved_at: 예전 2단계 결재 기록. lead_approver_id 의 외래 키(employees 참조)는
--     칸과 함께 지워진다
--   leave_types.deduct_from_annual·requires_annual_exhausted: 차감 방식 두 스위치. V2 에서 annual_deduction_mode 하나로 합친 뒤
--     같은 값을 저장만 했다(앱은 annual_deduction_mode 만 읽는다)
-- leave_requests.forfeited_days 는 남긴다: 예전 병가 승인 때 소멸한 연차를 취소하면 되돌리는 데 아직 쓴다.
-- 예전 백업(V36 까지)을 복원하면 복원 뒤 Flyway 가 이 파일을 적용해 같은 칸이 지워진다.
ALTER TABLE employees
    DROP COLUMN self_auto_approve_requests,
    DROP COLUMN self_auto_approve_cancellations;

ALTER TABLE leave_policy
    DROP COLUMN lead_approval_required,
    DROP COLUMN carry_over_enabled,
    DROP COLUMN max_carry_over_days;

ALTER TABLE leave_requests
    DROP COLUMN lead_approver_id,
    DROP COLUMN lead_approved_at;

ALTER TABLE leave_types
    DROP COLUMN deduct_from_annual,
    DROP COLUMN requires_annual_exhausted;
