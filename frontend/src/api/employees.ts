import { api, unwrap } from "./client";
import { downloadPost } from "@/lib/download";
import type { Employee, EmployeeImportResult, EmployeeStatus, Page, ProtectedExportBody, Role } from "@/types";

/** 휴가 메일 참조로 고르는 직원 */
export interface MailCcPerson {
  id: number;
  name: string;
  departmentId: number | null;
  /** 부서를 체크하면 그 부서 사람을 함께 체크하는 데 쓴다(여러 팀을 맡은 팀장은 맡은 팀 모두) */
  departmentIds: number[];
  departmentName: string | null;
  position: string | null;
}

export interface EmployeeCreate {
  email: string;
  name: string;
  /** 소속 부서. 팀장이면 맡을 부서(여럿 가능, 맡은 부서 모두에 소속), 그 밖은 하나(비우면 미배정) */
  departmentIds: number[];
  /** 직급(시스템 관리 › 직급 목록의 id). null 이면 없음 */
  positionId?: number | null;
  phone?: string;
  hireDate: string;
  /** 권한(팀장·인사관리자, 둘 다 가능). 비우면 사원. 인사관리자는 최상위 부서(회사 전체) 권한 */
  roles: Role[];
  /** 다른 팀장이 있는 부서를 맡기면 교체한다(저장 전에 "팀장이 A → B님으로 교체됩니다"를 확인받았을 때만 true) */
  replaceLeads?: boolean;
}

/**
 * 초기 비밀번호는 서버가 생성해 본인 메일로만 보낸다(관리자 입력 없음).
 * 관리 전용 계정은 아이디(email)·권한(roles)이 바뀌지 않아 둘 다 비워 보낸다.
 */
export type EmployeeUpdate = Omit<EmployeeCreate, "email" | "roles"> & { email?: string; roles?: Role[] };

export interface EmployeeSearchParams {
  keyword?: string;
  /** 부서 트리에서 체크한 부서(그 부서 소속만). 비면 조건 없음 */
  departmentIds?: number[];
  status?: EmployeeStatus;
  page?: number;
  size?: number;
}

export const employeeApi = {
  search: (params: EmployeeSearchParams) =>
    unwrap<Page<Employee>>(
      api.get("/employees", { params: { ...params, departmentIds: params.departmentIds?.join(",") || undefined } }),
    ),
  create: (body: EmployeeCreate) => unwrap<Employee>(api.post("/employees", body)),
  update: (id: number, body: EmployeeUpdate) => unwrap<Employee>(api.put(`/employees/${id}`, body)),
  resign: (id: number, resignedDate?: string) =>
    unwrap<void>(api.delete(`/employees/${id}`, { params: { resignedDate } })),
  reactivate: (id: number) => unwrap<void>(api.patch(`/employees/${id}/reactivate`)),
  /** 관리자: 비밀번호는 그대로 두고 본인에게 재설정 링크 메일 발송 */
  sendPasswordResetMail: (id: number) => unwrap<void>(api.patch(`/employees/${id}/password`)),
  /** 본인이 바꾸는 칸은 이름·전화번호뿐(직급은 인사관리자가 사용자 관리에서) */
  updateMyProfile: (body: { name: string; phone?: string }) =>
    unwrap<Employee>(api.put("/employees/me/profile", body)),
  changeMyPassword: (currentPassword: string, newPassword: string) =>
    unwrap<void>(api.patch("/employees/me/password", { currentPassword, newPassword })),
  /** 개인 설정 › 휴가 메일 참조: 내가 고른 사람(비어 있으면 재직자 전체에게 보냄) */
  myMailCc: () => unwrap<MailCcPerson[]>(api.get("/employees/me/mail-cc")),
  saveMyMailCc: (ccEmployeeIds: number[]) =>
    unwrap<MailCcPerson[]>(api.put("/employees/me/mail-cc", { ccEmployeeIds })),
  /** 참조로 고를 수 있는 직원(재직자, 본인·관리 전용 계정 제외) */
  mailCcCandidates: () => unwrap<MailCcPerson[]>(api.get("/employees/me/mail-cc/candidates")),
  /**
   * 사용자 엑셀(비밀번호를 건 파일). 비밀번호는 메일로만 오고, 메일이 실패하면 파일도 오지 않는다.
   * 저장 이름은 서버가 정한 "사용자_목록_내려받은날.xlsx"(Content-Disposition)이고, 아래 이름은 머리글이 없을 때만 쓴다.
   */
  exportExcel: (body: ProtectedExportBody) =>
    downloadPost("/employees/export", body, "사용자_목록.xlsx", "사용자 목록을 내려받지 못했습니다."),
  importExcel: (file: File) => {
    const form = new FormData();
    form.append("file", file);
    return unwrap<EmployeeImportResult>(
      api.post("/employees/import", form, { headers: { "Content-Type": "multipart/form-data" } }),
    );
  },
};
