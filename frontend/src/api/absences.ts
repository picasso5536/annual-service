import { api, unwrap } from "./client";
import type {
  AbsenceApplyInput,
  AbsenceImpact,
  AbsenceRegisterInput,
  AbsenceStatus,
  LeaveOfAbsence,
  Page,
} from "@/types";

/** 휴직 기록 목록 찾기(인사관리자): 상태, 기간(from~to 와 겹치는 휴직), 부서(그 부서 소속만). 마지막으로 바뀐 때(신청·처리) 최신순 */
export interface AbsenceSearchParams {
  statuses?: AbsenceStatus[];
  from?: string;
  to?: string;
  departmentIds?: number[];
  page: number;
  size: number;
}

/** 내가 결재할 휴직 신청 목록 키. 관리 › 휴직 결재(예전 이름 휴직 목록)의 승인·반려 버튼, 휴직 결재 이름 옆 건수, 메뉴의 "대기 N"이 같은 데이터를 쓴다 */
export const PENDING_ABSENCES_KEY = ["absences", "pending"];

/**
 * 휴직(2026-11-17 결정 3~5). 신청·내 기록·철회는 모든 직원, 결재 대기·승인·반려는 팀장 이상(건마다 서버가 결재할 수 있는
 * 사람인지 다시 본다), 목록·직접 등록·기간 변경(조기 복직·연장)·취소는 인사관리자·시스템 관리자만.
 * 화면 데이터 키는 모두 ["absences", ...] 아래에 둔다(바꾼 뒤 lib/invalidate 의 invalidateAbsenceData 로 함께 새로 받는다).
 */
export const absenceApi = {
  mine: () => unwrap<LeaveOfAbsence[]>(api.get("/absences/me")),
  apply: (body: AbsenceApplyInput) => unwrap<LeaveOfAbsence>(api.post("/absences", body)),
  withdraw: (id: number) => unwrap<LeaveOfAbsence>(api.post(`/absences/${id}/withdraw`)),

  /** 내가 결재할 수 있는 결재 대기 휴직(팀장 이상) */
  pending: () => unwrap<LeaveOfAbsence[]>(api.get("/absences/pending")),
  approve: (id: number) => unwrap<LeaveOfAbsence>(api.post(`/absences/${id}/approve`)),
  reject: (id: number, reason: string) => unwrap<LeaveOfAbsence>(api.post(`/absences/${id}/reject`, { reason })),

  search: (params: AbsenceSearchParams) =>
    unwrap<Page<LeaveOfAbsence>>(
      api.get("/absences", {
        params: {
          ...params,
          statuses: params.statuses?.join(",") || undefined,
          departmentIds: params.departmentIds?.join(",") || undefined,
        },
      }),
    ),
  register: (body: AbsenceRegisterInput) => unwrap<LeaveOfAbsence>(api.post("/absences/register", body)),
  /**
   * 기간 변경: 새 마지막 휴직일. 지금 종료일보다 앞이면 조기 복직(시작일까지), 뒤면 연장(횟수 제한 없음, 시작일부터
   * 지금 종류의 최대 기간까지, 다른 휴직과 겹치면 안 됨)
   */
  changeEndDate: (id: number, endDate: string) =>
    unwrap<LeaveOfAbsence>(api.post(`/absences/${id}/end-date`, { endDate })),
  cancel: (id: number, reason: string) => unwrap<LeaveOfAbsence>(api.post(`/absences/${id}/cancel`, { reason })),

  // --- 확정 미리보기: 겹치는 휴가(휴직 결정 7, 반려·취소될 휴가와 그대로 두는 휴가)와 연차 계산 영향(결정 8, accrual).
  //     실제 처리·부여와 같은 계산 ---

  /** 신청 창: 내 기간이 승인되면 처리될 내 휴가. typeId 를 주면 연차 영향도 */
  myImpact: (startDate: string, endDate: string, typeId?: number) =>
    unwrap<AbsenceImpact>(api.get("/absences/impact/me", { params: { startDate, endDate, typeId } })),
  /** 직접 등록 창(인사관리자). typeId 를 주면 연차 영향도 */
  registerImpact: (employeeId: number, startDate: string, endDate: string, typeId?: number) =>
    unwrap<AbsenceImpact>(api.get("/absences/impact", { params: { employeeId, startDate, endDate, typeId } })),
  /**
   * 기록된 휴직: endDate 가 없으면 승인 전(결재할 수 있는 사람), 있으면 기간 변경 전(인사관리자, 처리될 휴가는 연장이면
   * 늘어난 날만, 앞당기기면 없음). 연차 영향은 기록에 남은 종류 값으로 승인·앞당기기·연장 모두
   */
  absenceImpact: (id: number, endDate?: string) =>
    unwrap<AbsenceImpact>(api.get(`/absences/${id}/impact`, { params: endDate ? { endDate } : undefined })),
};
