import { api, unwrap } from "./client";
import type { Employee, EmployeeStatus, Page, Role } from "@/types";

/** 휴가 메일 참조로 고르는 직원 */
export interface MailCcPerson {
  id: number;
  name: string;
  /** 부서를 체크하면 그 부서 사람을 함께 체크하는 데 쓴다 */
  departmentId: number | null;
  departmentName: string | null;
  position: string | null;
}

export interface EmployeeCreate {
  email: string;
  name: string;
  departmentId?: number | null;
  position?: string;
  phone?: string;
  hireDate: string;
  /** 권한(하나). 상위 권한은 하위 권한의 기능을 모두 쓴다 */
  role: Role;
}

/**
 * 초기 비밀번호는 서버가 생성해 본인 메일로만 보낸다(관리자 입력 없음).
 * 관리 전용 계정은 아이디(email)·권한(role)이 바뀌지 않아 둘 다 비워 보낸다.
 */
export type EmployeeUpdate = Omit<EmployeeCreate, "email" | "role"> & { email?: string; role?: Role };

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
  get: (id: number) => unwrap<Employee>(api.get(`/employees/${id}`)),
  create: (body: EmployeeCreate) => unwrap<Employee>(api.post("/employees", body)),
  update: (id: number, body: EmployeeUpdate) => unwrap<Employee>(api.put(`/employees/${id}`, body)),
  resign: (id: number, resignedDate?: string) =>
    unwrap<void>(api.delete(`/employees/${id}`, { params: { resignedDate } })),
  reactivate: (id: number) => unwrap<void>(api.patch(`/employees/${id}/reactivate`)),
  /** 관리자: 비밀번호는 그대로 두고 본인에게 재설정 링크 메일 발송 */
  sendPasswordResetMail: (id: number) => unwrap<void>(api.patch(`/employees/${id}/password`)),
  updateMyProfile: (body: { name: string; position?: string; phone?: string }) =>
    unwrap<Employee>(api.put("/employees/me/profile", body)),
  changeMyPassword: (currentPassword: string, newPassword: string) =>
    unwrap<void>(api.patch("/employees/me/password", { currentPassword, newPassword })),
  /** 개인 설정 › 휴가 메일 참조: 내가 고른 사람(비어 있으면 재직자 전체에게 보냄) */
  myMailCc: () => unwrap<MailCcPerson[]>(api.get("/employees/me/mail-cc")),
  saveMyMailCc: (ccEmployeeIds: number[]) =>
    unwrap<MailCcPerson[]>(api.put("/employees/me/mail-cc", { ccEmployeeIds })),
  /** 참조로 고를 수 있는 직원(재직자, 본인·관리 전용 계정 제외) */
  mailCcCandidates: () => unwrap<MailCcPerson[]>(api.get("/employees/me/mail-cc/candidates")),
  exportUrl: "/api/employees/export",
  importExcel: (file: File) => {
    const form = new FormData();
    form.append("file", file);
    return unwrap<{ created: number; errors: string[] }>(
      api.post("/employees/import", form, { headers: { "Content-Type": "multipart/form-data" } }),
    );
  },
};
