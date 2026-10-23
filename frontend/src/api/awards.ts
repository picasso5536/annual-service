import { api, unwrap } from "./client";
import type { EmployeeStatus } from "@/types";

/** 일반 포상 항목(관리자 정의): 이름 | 설명 | 일수 */
export interface AwardItem {
  id: number;
  name: string;
  description: string | null;
  days: number;
  sortOrder: number;
}

export type AwardItemInput = Pick<AwardItem, "name" | "description" | "days"> & { sortOrder?: number | null };

export type AwardKind = "REQUEST" | "GRANT";
export type AwardStatus = "PENDING" | "APPROVED" | "REJECTED" | "WITHDRAWN" | "REVOKED";

export const AWARD_STATUS_LABEL: Record<AwardStatus, string> = {
  PENDING: "결재 대기",
  APPROVED: "승인",
  REJECTED: "반려",
  WITHDRAWN: "철회",
  REVOKED: "회수",
};

export const AWARD_KIND_LABEL: Record<AwardKind, string> = { REQUEST: "신청", GRANT: "지급" };

/** 포상 기록 하나(신청 또는 지급). 항목 이름·설명·일수는 신청·지급 시점 값 */
export interface Award {
  id: number;
  employeeId: number;
  employeeName: string;
  teamNames: string | null;
  employeeStatus: EmployeeStatus;
  itemId: number | null;
  itemName: string;
  itemDescription: string | null;
  days: number;
  kind: AwardKind;
  status: AwardStatus;
  reason: string | null;
  /** 일수를 더한 연차 기간(승인·지급 전에는 null) */
  appliedYear: number | null;
  autoApproved: boolean;
  decidedByName: string | null;
  decidedAt: string | null;
  rejectReason: string | null;
  revokedByName: string | null;
  revokedAt: string | null;
  revokeReason: string | null;
  createdAt: string;
  /** 지금 회수할 수 있는지(인사관리자 목록에만) */
  revocable: boolean | null;
  /** 더한 기간의 지금 잔여(인사관리자 목록에만): 회수하면 마이너스가 되는지 경고 */
  remaining: number | null;
}

export const awardApi = {
  items: () => unwrap<AwardItem[]>(api.get("/awards/items")),
  createItem: (b: AwardItemInput) => unwrap<AwardItem>(api.post("/awards/items", b)),
  updateItem: (id: number, b: AwardItemInput) => unwrap<AwardItem>(api.put(`/awards/items/${id}`, b)),
  removeItem: (id: number) => unwrap<void>(api.delete(`/awards/items/${id}`)),
  settings: () => unwrap<{ autoApprove: boolean }>(api.get("/awards/settings")),
  saveSettings: (autoApprove: boolean) =>
    unwrap<{ autoApprove: boolean }>(api.put("/awards/settings", { autoApprove })),
  apply: (itemId: number, reason: string | null) => unwrap<Award>(api.post("/awards", { itemId, reason })),
  mine: () => unwrap<Award[]>(api.get("/awards/me")),
  withdraw: (id: number) => unwrap<Award>(api.post(`/awards/${id}/withdraw`)),
  list: (status?: AwardStatus[]) =>
    unwrap<Award[]>(api.get("/awards", { params: status ? { status: status.join(",") } : undefined })),
  approve: (id: number) => unwrap<Award>(api.post(`/awards/${id}/approve`)),
  reject: (id: number, reason: string | null) => unwrap<Award>(api.post(`/awards/${id}/reject`, { reason })),
  grant: (itemId: number, employeeIds: number[], reason: string | null) =>
    unwrap<Award[]>(api.post("/awards/grants", { itemId, employeeIds, reason })),
  revoke: (id: number, reason: string) => unwrap<Award>(api.post(`/awards/${id}/revoke`, { reason })),
};
