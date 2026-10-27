import { api, unwrap } from "./client";

/** 직급(시스템 설정 › 직급, V32). 사용자 관리에서 하나를 골라 부여한다 */
export interface Position {
  id: number;
  name: string;
  sortOrder: number;
  /** 이 직급을 쓰는 사용자 수(퇴사자 포함). 0 보다 크면 지울 수 없다 */
  employeeCount: number;
}

/** 인사관리자·시스템 관리자만 */
export const positionApi = {
  list: () => unwrap<Position[]>(api.get("/positions")),
  create: (name: string) => unwrap<Position>(api.post("/positions", { name })),
  rename: (id: number, name: string) => unwrap<Position>(api.put(`/positions/${id}`, { name })),
  /** 모든 직급 id 를 새 순서대로 */
  reorder: (ids: number[]) => unwrap<Position[]>(api.put("/positions/order", { ids })),
  remove: (id: number) => unwrap<void>(api.delete(`/positions/${id}`)),
};
