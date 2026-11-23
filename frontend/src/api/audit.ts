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

/** 조회 기간(YYYY-MM-DD, 한국 날짜, 양끝 포함). 비우면 서버가 최근 6개월로 정한다. 한 번에 1년까지 */
export interface AuditPeriod {
  from?: string;
  to?: string;
}

export const auditApi = {
  /** order: 기간 안 전체 기록의 시간 순서(asc 오래된 순, desc 최신순). 정렬한 뒤 페이지를 나눈다 */
  list: (keyword: string, period: AuditPeriod, page = 0, size = 30, order: "asc" | "desc" = "desc") =>
    unwrap<Page<AuditLog>>(
      api.get("/audit-logs", {
        params: {
          keyword: keyword || undefined,
          from: period.from || undefined,
          to: period.to || undefined,
          page,
          size,
          order,
        },
      }),
    ),
  /** 기록이 있는 연도(가장 오래된 기록의 연도 ~ 올해, 최신 연도 먼저). 기록이 없으면 올해 하나 */
  years: () => unwrap<number[]>(api.get("/audit-logs/years")),
};
