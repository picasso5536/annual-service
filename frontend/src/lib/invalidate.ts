import type { QueryClient } from "@tanstack/react-query";
import { useAuthStore } from "@/store/auth";

/**
 * 휴가·잔여 연차가 바뀌었을 때(신청·취소·승인·반려·직접 등록·강제 취소, 금지 기간 저장, 전 직원 연차 부여,
 * 공휴일 동기화, 정책 저장) 다시 불러올 데이터. 화면에 떠 있는 것만 바로 다시 요청된다.
 * 내 탭이 바꾼 것은 실시간 신호로 다시 오지 않으므로(useRealtime) 바꾼 화면이 여기서 함께 새로 받아야
 * 늘 떠 있는 사이드바 요약 등이 옛 값으로 남지 않는다.
 */
const LEAVE_KEYS = [
  "dashboard",
  "myRequests",
  "myBalance",
  "calendarEvents",
  "calendarDay",
  "pendingApprovals",
  "leaveList",
  "eligibility",
  "leavePreview",
  "notifications",
  "promotionTargets",
  "team", // 팀 › 팀원 현황(오늘 부재·잔여, 오류 분석 L8)
  "awards", // 일반 포상(승인·지급·회수가 잔여를 바꾼다)
];

export function invalidateLeaveData(qc: QueryClient) {
  for (const key of LEAVE_KEYS) void qc.invalidateQueries({ queryKey: [key] });
}

/**
 * 휴직이 바뀌었을 때(신청·철회·승인·반려·직접 등록·기간 변경·취소). 휴직 목록·결재 대기(메뉴 "대기 N" 포함)와 함께
 * 휴가 데이터도 새로 받는다: 확정된 휴직은 겹치는 휴가를 반려·취소하고 다음 연차 계산에 들어간다(결정 7·8).
 * 사용자 목록과 직원 고르기 표(보고서 엑셀·포상 지급, ["employees", …])의 휴직 배지도 바뀌므로 함께 새로 받는다.
 */
export function invalidateAbsenceData(qc: QueryClient) {
  void qc.invalidateQueries({ queryKey: ["absences"] });
  void qc.invalidateQueries({ queryKey: ["employees"] });
  invalidateLeaveData(qc);
}

/**
 * 사용자·부서가 바뀌었을 때(사용자 저장·퇴사·복원·일괄 등록, 부서 추가·수정·이동·삭제) 다시 불러올 데이터.
 * 사용자의 권한·부서가 바뀌면 서버가 부서장(결재자)도 바꾸므로 부서 트리와 결재 경로를 함께 새로 받는다.
 * 내 이름·부서가 바뀌었을 수 있어 로그인한 내 정보도 새로 받는다.
 */
export function invalidateOrgData(qc: QueryClient) {
  for (const key of ["employees", "departments", "approvalRoute", "dashboard", "registerEmployeeSearch", "team"]) {
    void qc.invalidateQueries({ queryKey: [key] });
  }
  void useAuthStore.getState().refreshMe();
}
