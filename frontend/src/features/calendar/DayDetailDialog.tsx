import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { CalendarPlus, Loader2 } from "lucide-react";
import { calendarApi, eventTimeText, type DayLeaveDto } from "@/api/calendar";
import { policyRulesApi } from "@/api/policy";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { useAuthStore } from "@/store/auth";
import { HALF_DAY_LABEL } from "@/types";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import ForceCancelDialog from "@/features/leave/ForceCancelDialog";
import { formatKoreanDate } from "./useDateSelection";

const SCOPE_LABEL = { COMPANY: "전사", DEPARTMENT: "부서", PERSONAL: "개인" } as const;
/** 블랙아웃(연차 사용 제한) 기간 색: 캘린더의 빨간 막대와 같다 */
const BLACKOUT_COLOR = "#ef4444";

/** 휴가 단위 표시: 종일 · 오전 반차 · 시간차 2시간 */
function portionLabel(l: DayLeaveDto): string {
  switch (l.portion) {
    case "FULL":
      return "종일";
    case "HALF":
      if (l.halfDayPart) return `${l.leaveTypeName} · ${HALF_DAY_LABEL[l.halfDayPart]} 반차`;
      return l.leaveTypeName.includes("반차") ? l.leaveTypeName : "반차";
    case "HOURLY":
      return l.hours != null ? `시간차 ${l.hours}시간${l.timeRange ? ` (${l.timeRange})` : ""}` : "시간차";
  }
}

function StatusBadge({ status }: { status: DayLeaveDto["status"] }) {
  switch (status) {
    case "APPROVED":
      return <Badge variant="success">승인</Badge>;
    case "CANCEL_REQUESTED":
      return <Badge variant="secondary">승인 · 취소 요청 중</Badge>;
    default:
      return <Badge variant="warning">결재 대기</Badge>;
  }
}

function shortPeriod(start: string, end: string): string {
  const md = (d: string) => `${Number(d.slice(5, 7))}/${Number(d.slice(8, 10))}`;
  return start === end ? md(start) : `${md(start)}~${md(end)}`;
}

/** 날짜 상세 창의 휴직 줄: 캘린더의 휴직 시작·종료 표시 하나(제목은 서버가 정한 "이름 - 휴직 시작(종류)") */
export interface DayAbsenceMark {
  id: string;
  title: string;
  colorHex: string;
  departmentName?: string;
}

/** 날짜 상세: 그날 휴가자(부서별)·휴직 시작·종료·등록 일정·공휴일. 휴가·일정이 몰린 날 확인용. */
export default function DayDetailDialog({
  date,
  absences = [],
  canApply,
  applyLabel = "이 날짜로 신청하기",
  onApply,
  onClose,
}: {
  date: string;
  /** 그날의 휴직 시작·종료 표시(2026-11-20). 캘린더가 이미 받은 목록에서 고른다 */
  absences?: DayAbsenceMark[];
  canApply: boolean;
  /** 관리자가 직접 등록·연차 제한 등록을 고른 경우 문구가 바뀐다 */
  applyLabel?: string;
  onApply: (date: string) => void;
  onClose: () => void;
}) {
  const { data, isLoading } = useQuery({
    queryKey: ["calendarDay", date],
    queryFn: () => calendarApi.day(date),
  });
  // 그날 걸린 블랙아웃(연차 사용 제한) 기간: 캘린더와 같은 목록 캐시를 쓴다
  const { data: blackouts = [] } = useQuery({ queryKey: ["blackouts"], queryFn: policyRulesApi.blackouts });
  const dayBlackouts = blackouts.filter((b) => b.startDate <= date && b.endDate >= date);
  // 인사관리자·시스템 관리자는 승인된 휴가를 강제 취소할 수 있다(사유 필수)
  const canForceCancel = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  // 본인 휴가도 강제 취소할 수 있다(2026-10-27 사용자 요청). 내 휴가 화면의 취소는 지금처럼 본인 규칙
  const [forceCancelling, setForceCancelling] = useState<DayLeaveDto | null>(null);

  const leaves = data?.leaves ?? [];
  const events = data?.events ?? [];
  const peopleCount = new Set(leaves.map((l) => l.employeeId)).size;
  const byDepartment = new Map<string, DayLeaveDto[]>();
  for (const l of leaves) {
    const key = l.departmentName ?? "부서 없음";
    byDepartment.set(key, [...(byDepartment.get(key) ?? []), l]);
  }

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle>{formatKoreanDate(date)}</DialogTitle>
          <DialogDescription className="flex flex-wrap items-center gap-2">
            <span>휴가 {peopleCount}명</span>
            <span>·</span>
            {absences.length > 0 && (
              <>
                <span>휴직 {absences.length}건</span>
                <span>·</span>
              </>
            )}
            <span>일정 {dayBlackouts.length + events.length}건</span>
            {data?.holidayName && <Badge variant="destructive">{data.holidayName}</Badge>}
          </DialogDescription>
        </DialogHeader>

        {isLoading ? (
          <div className="flex justify-center py-8">
            <Loader2 className="h-5 w-5 animate-spin text-muted-foreground" />
          </div>
        ) : (
          <div className="space-y-5">
            <section className="space-y-3">
              <h3 className="text-sm font-semibold">휴가</h3>
              {leaves.length === 0 ? (
                <p className="text-sm text-muted-foreground">이날 휴가자가 없습니다.</p>
              ) : (
                [...byDepartment.entries()].map(([dept, items]) => (
                  <div key={dept} className="space-y-1">
                    <p className="text-xs font-medium text-muted-foreground">
                      {dept} · {items.length}건
                    </p>
                    <ul className="divide-y rounded-md border">
                      {items.map((l) => (
                        <li key={l.id} className="flex items-center gap-3 px-3 py-2 text-sm">
                          <span
                            className="inline-block h-2.5 w-2.5 shrink-0 rounded-full"
                            style={{ backgroundColor: l.leaveTypeColor }}
                          />
                          <div className="min-w-0 flex-1">
                            <p className="font-medium">
                              {l.employeeName}
                              {l.mine && (
                                <Badge variant="default" className="ml-2 px-1.5 py-0">
                                  나
                                </Badge>
                              )}
                              <span className="ml-2 text-xs font-normal text-muted-foreground">
                                {l.departmentName ?? "-"}
                              </span>
                            </p>
                            <p className="text-xs text-muted-foreground">
                              {l.portion === "FULL" ? `${l.leaveTypeName} · 종일` : portionLabel(l)}
                              {l.startDate !== l.endDate && ` (${shortPeriod(l.startDate, l.endDate)})`}
                            </p>
                          </div>
                          <StatusBadge status={l.status} />
                          {canForceCancel && l.status === "APPROVED" && (
                            <Button
                              size="sm"
                              variant="ghost"
                              className="h-7 px-2 text-destructive hover:text-destructive"
                              onClick={() => setForceCancelling(l)}
                            >
                              강제 취소
                            </Button>
                          )}
                        </li>
                      ))}
                    </ul>
                  </div>
                ))
              )}
            </section>

            {absences.length > 0 && (
              <section className="space-y-2">
                {/* 캘린더처럼 휴직 시작일·종료일에만 나온다(2026-11-20 사용자 요청). 종류는 본인·인사관리자에게만 보인다 */}
                <h3 className="text-sm font-semibold">휴직</h3>
                <ul className="divide-y rounded-md border">
                  {absences.map((a) => {
                    const cut = a.title.indexOf(" - ");
                    const name = cut > 0 ? a.title.slice(0, cut) : a.title;
                    const label = cut > 0 ? a.title.slice(cut + 3) : "";
                    return (
                      <li key={a.id} className="flex items-center gap-3 px-3 py-2 text-sm">
                        <span
                          className="inline-block h-2.5 w-2.5 shrink-0 rounded-full"
                          style={{ backgroundColor: a.colorHex }}
                        />
                        <div className="min-w-0 flex-1">
                          <p className="font-medium">
                            {name}
                            <span className="ml-2 text-xs font-normal text-muted-foreground">
                              {a.departmentName ?? "-"}
                            </span>
                          </p>
                          {label && <p className="text-xs text-muted-foreground">{label}</p>}
                        </div>
                      </li>
                    );
                  })}
                </ul>
              </section>
            )}

            <section className="space-y-2">
              {/* 블랙아웃(연차 사용 제한) 기간, 회사 일정과 부서 일정이 함께 나온다 */}
              <h3 className="text-sm font-semibold">일정</h3>
              {dayBlackouts.length + events.length === 0 ? (
                <p className="text-sm text-muted-foreground">등록된 일정이 없습니다.</p>
              ) : (
                <ul className="divide-y rounded-md border">
                  {dayBlackouts.map((b) => (
                    <li key={`B${b.id}`} className="flex items-center gap-3 px-3 py-2 text-sm" title="이 기간에는 연차를 신청할 수 없습니다">
                      <span
                        className="inline-block h-2.5 w-2.5 shrink-0 rounded-full"
                        style={{ backgroundColor: BLACKOUT_COLOR }}
                      />
                      <span className="min-w-0 flex-1 truncate">연차 제한 · {b.name}</span>
                      <span className="text-xs text-muted-foreground">
                        {SCOPE_LABEL.COMPANY} · {shortPeriod(b.startDate, b.endDate)}
                      </span>
                    </li>
                  ))}
                  {events.map((e) => (
                    <li
                      key={e.id}
                      className="flex items-center gap-3 px-3 py-2 text-sm"
                      title={[
                        e.title,
                        eventTimeText(e) && `시각: ${eventTimeText(e)}`,
                        e.createdByName && `등록: ${e.createdByName}`,
                      ]
                        .filter(Boolean)
                        .join("\n")}
                    >
                      <span
                        className="inline-block h-2.5 w-2.5 shrink-0 rounded-full"
                        style={{ backgroundColor: e.colorHex }}
                      />
                      <span className="min-w-0 flex-1 truncate">{e.title}</span>
                      <span className="text-xs text-muted-foreground">
                        {SCOPE_LABEL[e.scope]} · {shortPeriod(e.start, e.end)}
                        {eventTimeText(e) && ` ${eventTimeText(e)}`}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          </div>
        )}

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          {canApply && (
            <Button onClick={() => onApply(date)}>
              <CalendarPlus className="h-4 w-4" /> {applyLabel}
            </Button>
          )}
        </DialogFooter>
      </DialogContent>

      {forceCancelling && (
        <ForceCancelDialog leave={forceCancelling} onClose={() => setForceCancelling(null)} />
      )}
    </Dialog>
  );
}
