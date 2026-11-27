import { useMemo } from "react";
import type { EventContentArg, EventInput } from "@fullcalendar/core";
import { useQuery } from "@tanstack/react-query";
import { leaveApi } from "@/api/leave";
import { HALF_DAY_LABEL, type LeaveRequest } from "@/types";

/**
 * 결재 대기 휴가(아직 승인 전)를 달력에 그리는 공통 도우미. 캘린더 화면과 날짜 고르기 창이 같이 쓴다.
 * 승인된 휴가는 서버 캘린더 일정에 들어 있지만 결재 대기는 들어 있지 않아, 로그인한 사람 본인의 신청 목록에서 따로 받는다.
 * 그래서 다른 사람의 결재 대기는 권한과 관계없이 그리지 않는다.
 */

/** 내 신청 목록 중 지나가지 않은 것(끝나는 날이 어제 이전인 것은 빼고, 한 번에 최대 100건). 신청·취소 때 "myRequests" 무효화로 다시 받는다 */
export function useMyUpcomingRequests(enabled = true): LeaveRequest[] {
  const { data } = useQuery({
    queryKey: ["myRequests", "upcoming"],
    queryFn: () => leaveApi.myRequests(0, 100, false),
    enabled,
  });
  return data?.content ?? NONE;
}

const NONE: LeaveRequest[] = [];

/** 내 결재 대기 신청만(목록이 바뀔 때만 새 배열) */
export function useMyPendingLeaves(enabled = true): LeaveRequest[] {
  const requests = useMyUpcomingRequests(enabled);
  return useMemo(() => requests.filter((r) => r.status === "PENDING"), [requests]);
}

/**
 * 결재 대기 막대 제목: 승인되면 서버가 만드는 캘린더 일정 제목과 같은 모양
 * ("이름 - 종류(규정) 2시간 10:00~12:00", "이름 - 종류 오전 반차")
 */
export function pendingLeaveTitle(r: LeaveRequest): string {
  const rule = r.specialRuleName ? `(${r.specialRuleName})` : "";
  const hourly = r.portion === "HOURLY" && r.hours != null ? ` ${r.hours}시간${r.timeRange ? ` ${r.timeRange}` : ""}` : "";
  const half = r.halfDayPart ? ` ${HALF_DAY_LABEL[r.halfDayPart]} 반차` : "";
  return `${r.employeeName} - ${r.leaveTypeName}${rule}${hourly}${half}`;
}

/**
 * 결재 대기 막대 모양: 흰 바탕에 종류 색의 굵은 점선 테두리·글씨(index.css .picker-pending), 글 앞의 "대기" 표시는
 * {@link renderPendingEventContent}. 예전의 반투명 바탕은 앞뒤 달 날짜의 흐림과 구별되지 않아 보이지 않았다
 */
export function pendingEventStyle(
  color: string,
): Pick<EventInput, "backgroundColor" | "borderColor" | "textColor" | "classNames" | "editable"> {
  return {
    backgroundColor: "hsl(var(--card))",
    borderColor: color,
    textColor: color,
    classNames: ["picker-pending"],
    editable: false,
  };
}

/** extendedProps.pending 이 있는 막대는 글 앞에 "대기" 표시를 붙인다(막대가 좁아 글이 잘려도 보이게). 나머지는 기본 모양(true) */
export function renderPendingEventContent(arg: EventContentArg) {
  return arg.event.extendedProps.pending ? (
    <div className="fc-event-main-frame">
      <div className="fc-event-title-container">
        <div className="fc-event-title fc-sticky">
          <span className="picker-pending-badge" style={{ backgroundColor: arg.event.borderColor }}>
            대기
          </span>
          {arg.event.title}
        </div>
      </div>
    </div>
  ) : (
    true
  );
}

/** 범례의 결재 대기 표시(막대와 같은 흰 바탕 + 점선 테두리) */
export const PENDING_LEGEND_CLASS = "rounded border-2 border-dashed border-primary bg-card";
export const PENDING_LEGEND_LABEL = "결재 대기(승인 전)";
/** 휴대폰 범례의 결재 대기 점(MobileMonthView 의 PENDING 점과 같은 속이 빈 점) */
export const PENDING_MOBILE_DOT_CLASS = "rounded-full border-2 border-primary";
