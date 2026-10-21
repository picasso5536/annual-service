import { api, unwrap } from "./client";
import type { Page } from "@/types";

export interface AuditLog {
  id: number;
  actorId: number | null;
  actorName: string;
  action: string;
  /** 서버가 정한 한글 표시 이름(검색과 같은 이름). 모르는 코드면 코드 그대로 */
  actionLabel: string;
  entityType: string;
  entityLabel: string | null;
  entityId: string | null;
  detail: string;
  success: boolean;
  createdAt: string;
}

export const auditApi = {
  /** order: 전체 기록의 시간 순서(asc 오래된 순, desc 최신순). 정렬한 뒤 페이지를 나눈다 */
  list: (keyword: string, page = 0, size = 30, order: "asc" | "desc" = "desc") =>
    unwrap<Page<AuditLog>>(
      api.get("/audit-logs", { params: { keyword: keyword || undefined, page, size, order } }),
    ),
};
