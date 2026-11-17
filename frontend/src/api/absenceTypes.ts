import { api, unwrap } from "./client";
import type { AbsenceType, AbsenceTypeInput } from "@/types";

/** 휴직 종류(V38). 목록은 누구나, 추가·수정·순서 바꾸기·삭제는 인사관리자·시스템 관리자만 */
export const absenceTypeApi = {
  list: () => unwrap<AbsenceType[]>(api.get("/absence-types")),
  create: (body: AbsenceTypeInput) => unwrap<AbsenceType>(api.post("/absence-types", body)),
  update: (id: number, body: AbsenceTypeInput) => unwrap<AbsenceType>(api.put(`/absence-types/${id}`, body)),
  /** 모든 휴직 종류 id 를 새 순서대로 */
  reorder: (ids: number[]) => unwrap<AbsenceType[]>(api.put("/absence-types/order", { ids })),
  remove: (id: number) => unwrap<void>(api.delete(`/absence-types/${id}`)),
};
