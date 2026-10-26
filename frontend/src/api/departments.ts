import { api, unwrap } from "./client";
import type { Department } from "@/types";

/** 부서장은 부서 추가·수정 요청에 넣지 않는다: 사용자 관리의 맡을 부서나 departmentApi.assignLead 로 정한다 */
export interface DepartmentCreate {
  name: string;
  parentId?: number | null;
  sortOrder?: number;
}

export interface DepartmentUpdate {
  name: string;
  sortOrder?: number;
}

export const departmentApi = {
  tree: () => unwrap<Department[]>(api.get("/departments", { params: { view: "tree" } })),
  flat: () => unwrap<Department[]>(api.get("/departments", { params: { view: "flat" } })),
  create: (body: DepartmentCreate) => unwrap<Department>(api.post("/departments", body)),
  update: (id: number, body: DepartmentUpdate) =>
    unwrap<Department>(api.put(`/departments/${id}`, body)),
  move: (id: number, newParentId: number | null) =>
    unwrap<Department>(api.patch(`/departments/${id}/move`, { newParentId })),
  remove: (id: number) => unwrap<void>(api.delete(`/departments/${id}`)),
  /**
   * 부서 수정 창의 팀장 지정(2026-10-26). employeeId 가 null 이면 공석. 사용자 관리에서 맡을 부서를 고른 것과 같다:
   * 팀장 권한이 없던 사람은 팀장이 되고 이 부서 소속이 된다. replaceLead 는 "팀장을 교체할까요?"를 확인받았을 때만 true
   */
  assignLead: (id: number, employeeId: number | null, replaceLead: boolean) =>
    unwrap<void>(api.put(`/departments/${id}/lead`, { employeeId, replaceLead })),
};
