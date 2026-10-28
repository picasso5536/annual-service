import { useId, useState } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import {
  calendarApi,
  eventTimeText,
  type AudienceItem,
  type CalendarEventDetail,
  type CalendarEventDto,
  type CalendarEventInput,
  type EventNotice,
} from "@/api/calendar";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { useToast } from "@/components/ui/toast";
import EntryPanel, { RequiredMark, SelectionPeriod } from "./EntryPanel";
import { todayString } from "./useDateSelection";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";
import { allowedDepartments, toAudience, useAudienceOptions, withinAllowed } from "./AudiencePicker";
import AudienceField from "./AudienceDialog";
import EventMailDialog, { type EventMailFields, type EventMailMode, type EventSummary } from "./EventMailDialog";

/** 일정 상세는 창을 열 때마다 새로 받는다(다른 사람이 고쳤을 수 있다) */
function useEventDetail(event: CalendarEventDto | null) {
  const eventId = event ? Number(event.id.slice(1)) : null;
  return useQuery({
    queryKey: ["calendarEventDetail", eventId],
    queryFn: () => calendarApi.detail(eventId!),
    enabled: eventId != null,
    gcTime: 0,
  });
}

/** "2026-11-05" 또는 "2026-11-05 ~ 2026-11-07" */
function periodText(startDate: string, endDate: string): string {
  return `${startDate}${endDate !== startDate ? ` ~ ${endDate}` : ""}`;
}

/**
 * 회사·팀 일정 입력과 저장. 날짜는 부르는 쪽이 정한다(수정 창의 날짜 칸, 캘린더 선택).
 * 캘린더에서 여러 날짜를 고르면 spans(달력 날짜가 바로 이어진 묶음)마다 일정 하나를 한 번에 추가한다.
 *
 * 두 단계(2026-10-26 사용자 결정): 패널·수정 창에서는 날짜·참석 대상만 정하고 "다음"(참석 대상 창의 "다음"도) →
 * "일정 안내 메일 작성" 창({@link EventMailDialog})에서 제목·시각·메일 내용을 쓰고 메일 발송 또는 메일 없이 저장.
 * 제목 = 메일 제목, 메일 내용 = 일정의 상세 내용, 시각은 일정에 저장된다(V30, 메일 없이 저장해도). 수정하면 저장된
 * 제목·시각·내용이 메일 창에 다시 채워진다. 일정을 볼 수 있는 사람은 일정을 누르면 상세를 본다({@link EventViewDialog}).
 * 참석 대상이 보이는 사람·알림 받는 사람을 정하고(비우면 전체 일정, 인사관리자 이상만), 색은 서버가 고른다.
 *
 * @param event  수정할 일정. 없으면 추가
 * @param detail 수정할 일정의 상세(제목·시각·상세 내용·참석 대상)
 */
function useEventForm({
  event,
  detail,
  startDate,
  endDate,
  spans,
  onSaved,
  onDeleted,
}: {
  event: CalendarEventDto | null;
  detail?: CalendarEventDetail;
  startDate: string;
  endDate: string;
  spans?: DateSpan[];
  onSaved: () => void;
  onDeleted?: () => void;
}) {
  const { toast } = useToast();
  const isEdit = !!event;
  const [attendees, setAttendees] = useState<AudienceItem[]>(detail?.attendees ?? []);
  /** 열려 있는 안내 창(추가·수정·삭제), 없으면 null */
  const [mailMode, setMailMode] = useState<EventMailMode | null>(null);
  const { data: audienceOptions } = useAudienceOptions();

  const body = (notice: EventNotice, f: EventMailFields): CalendarEventInput => ({
    title: f.title,
    startDate,
    endDate,
    allDay: event?.allDay ?? true,
    content: f.content.trim() || null,
    startTime: f.startTime,
    endTime: f.endTime,
    attendees: toAudience(attendees),
    notice,
  });

  const save = useMutation({
    mutationFn: async ({ notice, fields }: { notice: EventNotice; fields: EventMailFields }) => {
      if (isEdit && event) {
        await calendarApi.update(Number(event.id.slice(1)), body(notice, fields));
      } else if (spans) {
        const b = body(notice, fields);
        await calendarApi.createMany({
          title: b.title,
          allDay: b.allDay,
          content: b.content,
          startTime: b.startTime,
          endTime: b.endTime,
          attendees: b.attendees,
          notice,
          spans,
        });
      } else {
        await calendarApi.create(body(notice, fields));
      }
      return notice;
    },
    onSuccess: (notice) => {
      toast({ title: notice.sendMail ? "저장하고 안내 메일을 보냈습니다." : "저장되었습니다.", variant: "success" });
      setMailMode(null);
      onSaved();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const remove = useMutation({
    mutationFn: async (notice: EventNotice) => {
      await calendarApi.remove(Number(event!.id.slice(1)), notice);
      return notice;
    },
    onSuccess: (notice) => {
      toast({ title: notice.sendMail ? "삭제하고 안내 메일을 보냈습니다." : "일정이 삭제되었습니다.", variant: "success" });
      setMailMode(null);
      onDeleted?.();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  /** 비운 참석 대상(전체 일정)은 인사관리자 이상만. 팀장은 맡은 팀 사람을 하나 이상 골라야 한다 */
  const attendeesRequired = !!audienceOptions && audienceOptions.attendeeDepartmentIds != null;
  /** 이 참석 대상으로 안내 메일 창으로 갈 수 있는지(제목·시각은 메일 창에서 정한다) */
  const readyWith = (who: AudienceItem[]) =>
    !!audienceOptions &&
    (!attendeesRequired || who.length > 0) &&
    (spans ? spans.length > 0 : !!startDate && endDate >= startDate) &&
    !save.isPending;

  /**
   * 안내 창의 받는 사람 기본값: 참석 대상, 없으면(전체 일정) 최상위 부서들.
   * 팀장은 받는 사람도 맡은 팀(하위 포함)과 그 소속 사람만이라(2026-10-28 보안 점검 M4) 범위 밖 참석 대상은 빼고,
   * 남는 것이 없으면(예전 부서 일정 등) "전 직원" 대신 맡은 팀 중 가장 위의 팀들로 채운다.
   */
  const defaultRecipients = (): AudienceItem[] => {
    const allowed = allowedDepartments(audienceOptions);
    const inRange = attendees.filter((a) => withinAllowed(a, allowed, audienceOptions));
    if (inRange.length > 0) return inRange;
    const departments = audienceOptions?.departments ?? [];
    if (allowed) {
      return departments
        .filter((d) => allowed.has(d.id) && (d.parentId == null || !allowed.has(d.parentId)))
        .map((d) => ({ type: "DEPARTMENT" as const, id: d.id, name: d.name }));
    }
    // 최상위 부서는 하나(회사)라 받는 사람 칩도 "전 직원"으로 보인다(2026-10-26 사용자 요청: "MLsoft" 칩이 전 직원이란 뜻이었다)
    const tops = departments.filter((d) => d.parentId == null);
    return tops.map((d) => ({ type: "DEPARTMENT" as const, id: d.id, name: tops.length === 1 ? "전 직원" : d.name }));
  };

  const summary: EventSummary = {
    period: spans ? formatSpans(spans) : periodText(startDate, endDate),
    hasSingleDay: spans ? spans.some((s) => s.startDate === s.endDate) : startDate === endDate,
    attendees,
    scopeLabel: "직원",
  };

  return {
    isEdit,
    attendees,
    setAttendees,
    attendeesRequired,
    canSubmit: readyWith(attendees),
    /**
     * 추가할 때 참석 대상 창에서 "다음": 대상을 넣고 다른 칸이 다 차 있으면 바로 안내 메일 창으로 넘어간다(2026-10-26 사용자 요청).
     * 추가할 때는 "적용" 버튼이 없다(2026-10-28). 다른 칸이 비어 있으면 대상만 넣고 일정 창에 남는다. 수정은 적용만 한다.
     */
    continueToMail: isEdit
      ? undefined
      : (items: AudienceItem[]) => {
          setAttendees(items);
          if (readyWith(items)) setMailMode("create");
          else toast({ title: "날짜와 참석 대상을 고른 뒤 다음을 눌러 주세요.", variant: "destructive" });
        },
    /** "다음": 안내 창을 연다(저장은 창에서) */
    openMail: () => setMailMode(isEdit ? "update" : "create"),
    openDelete: () => setMailMode("delete"),
    mailDialog: mailMode && (
      <EventMailDialog
        mode={mailMode}
        summary={summary}
        defaultRecipients={defaultRecipients()}
        saved={mailMode === "create" ? null : detail}
        pending={save.isPending || remove.isPending}
        onCancel={() => setMailMode(null)}
        onSubmit={(notice, fields) =>
          mailMode === "delete" ? remove.mutate(notice) : save.mutate({ notice, fields })
        }
      />
    ),
  };
}

type EventFormState = ReturnType<typeof useEventForm>;

/** (기간), 참석 대상. 제목·시각·자세한 내용은 다음 단계의 안내 메일 창에서 쓴다 */
function EventFields({ form, dates }: { form: EventFormState; dates: React.ReactNode }) {
  const id = useId();
  return (
    <div className="space-y-4">
      {dates}
      <div className="space-y-2">
        <Label htmlFor={`${id}-attendees`}>
          참석 대상
          {form.attendeesRequired && <RequiredMark />}
        </Label>
        <AudienceField
          id={`${id}-attendees`}
          value={form.attendees}
          onChange={form.setAttendees}
          onContinue={form.continueToMail}
        />
      </div>
      <p className="text-xs text-muted-foreground">
        제목·시각·자세한 내용은 다음 단계(일정 안내 메일 작성)에서 씁니다. 메일 없이 저장할 수도 있습니다.
      </p>
    </div>
  );
}

/** 참석 대상 표시: 이름을 ", " 로, 없으면 "전 직원" */
function attendeeNames(items: AudienceItem[]): string {
  return items.length > 0 ? items.map((a) => a.name).join(", ") : "전 직원";
}

/**
 * 일정을 누르면 열리는 보기 창(2026-10-26 사용자 결정): 제목·날짜·시각·참석 대상·등록한 사람·상세 내용(안내 메일에 쓴 내용).
 * 일정을 볼 수 있는 사람은 누구나 연다. 고칠 수 있는 사람(만든 사람·인사관리자 등)에게는 "수정" 버튼이 있다.
 *
 * @param onEdit 있으면 고칠 수 있는 일정에 "수정" 버튼을 보인다
 */
export function EventViewDialog({
  event,
  onClose,
  onEdit,
}: {
  event: CalendarEventDto;
  onClose: () => void;
  onEdit?: () => void;
}) {
  const { data: detail, isLoading, error } = useEventDetail(event);
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-h-[90dvh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle className="break-words pr-6">{detail?.title ?? event.title}</DialogTitle>
          <DialogDescription>
            {detail
              ? periodText(detail.startDate, detail.endDate)
              : isLoading
                ? "일정을 불러오는 중입니다."
                : extractErrorMessage(error) || "일정을 불러오지 못했습니다."}
          </DialogDescription>
        </DialogHeader>
        {detail && (
          <div className="space-y-4 text-sm">
            <dl className="grid grid-cols-[72px_1fr] gap-x-3 gap-y-2">
              <dt className="text-muted-foreground">시각</dt>
              <dd>{eventTimeText(detail) || "종일"}</dd>
              <dt className="text-muted-foreground">참석 대상</dt>
              <dd className="break-words">{attendeeNames(detail.attendees)}</dd>
              <dt className="text-muted-foreground">등록</dt>
              <dd>{detail.createdByName ?? "-"}</dd>
            </dl>
            <div className="space-y-1">
              <h3 className="text-xs font-semibold text-muted-foreground">상세 내용</h3>
              {detail.content ? (
                <p className="whitespace-pre-wrap break-words rounded-md border bg-muted/40 p-3 leading-relaxed">
                  {detail.content}
                </p>
              ) : (
                <p className="text-muted-foreground">상세 내용이 없습니다.</p>
              )}
            </div>
          </div>
        )}
        <DialogFooter className="gap-2">
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          {detail?.editable && onEdit && <Button onClick={onEdit}>수정</Button>}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/**
 * 일정 수정·추가 창(날짜·참석 대상). 수정이면 상세(제목·시각·상세 내용·참석 대상)를 받아 온 뒤 칸을 채운다.
 *
 * @param onDeleted 있으면 삭제 버튼을 보이고, 삭제(안내 창을 거침)가 끝나면 부른다
 */
export function EventDialog({
  event,
  onClose,
  onSaved,
  onDeleted,
}: {
  event: CalendarEventDto | null;
  onClose: () => void;
  onSaved: () => void;
  onDeleted?: () => void;
}) {
  const { data: detail, isLoading, error } = useEventDetail(event);
  if (event && !detail) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>일정 수정</DialogTitle>
            <DialogDescription>
              {isLoading ? "일정을 불러오는 중입니다." : extractErrorMessage(error) || "일정을 불러오지 못했습니다."}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={onClose}>
              닫기
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    );
  }
  return <EventDialogBody event={event} detail={detail} onClose={onClose} onSaved={onSaved} onDeleted={onDeleted} />;
}

function EventDialogBody({
  event,
  detail,
  onClose,
  onSaved,
  onDeleted,
}: {
  event: CalendarEventDto | null;
  detail?: CalendarEventDetail;
  onClose: () => void;
  onSaved: () => void;
  onDeleted?: () => void;
}) {
  const [startDate, setStartDate] = useState(detail?.startDate ?? todayString());
  const [endDate, setEndDate] = useState(detail?.endDate ?? todayString());
  const form = useEventForm({ event, detail, startDate, endDate, onSaved, onDeleted });

  return (
    <>
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent className="max-h-[90dvh] overflow-y-auto">
          <DialogHeader>
            <DialogTitle>{form.isEdit ? "일정 수정" : "일정 추가"}</DialogTitle>
            <DialogDescription className="sr-only">
              기간·참석 대상을 정하고, 다음 단계에서 제목·시각·안내 메일(= 상세 내용)을 씁니다.
            </DialogDescription>
          </DialogHeader>
          <EventFields
            form={form}
            dates={
              <div className="grid grid-cols-2 gap-3">
                <div className="space-y-2">
                  <Label htmlFor="event-start">
                    시작일
                    <RequiredMark />
                  </Label>
                  <Input id="event-start" type="date" value={startDate} onChange={(e) => setStartDate(e.target.value)} />
                </div>
                <div className="space-y-2">
                  <Label htmlFor="event-end">
                    종료일
                    <RequiredMark />
                  </Label>
                  <Input id="event-end" type="date" value={endDate} onChange={(e) => setEndDate(e.target.value)} />
                </div>
              </div>
            }
          />
          <DialogFooter className="sm:justify-between">
            {onDeleted ? (
              <Button variant="destructive" onClick={form.openDelete}>
                삭제
              </Button>
            ) : (
              <span />
            )}
            <div className="flex gap-2">
              <Button variant="outline" onClick={onClose}>
                취소
              </Button>
              <Button onClick={form.openMail} disabled={!form.canSubmit}>
                다음
              </Button>
            </div>
          </DialogFooter>
        </DialogContent>
      </Dialog>
      {form.mailDialog}
    </>
  );
}

/** 캘린더에서 고른 날짜로 회사·팀 일정 추가(팀장·인사관리자·시스템 관리자). 바로 이어진 날짜끼리 일정 하나 */
export function EventEntryPanel({
  spans,
  variant = "floating",
  hidden,
  onChangeDates,
  onClose,
  onSaved,
  heading,
}: {
  spans: DateSpan[];
  variant?: "floating" | "sheet";
  hidden?: boolean;
  onChangeDates?: () => void;
  onClose: () => void;
  onSaved: () => void;
  heading?: React.ReactNode;
}) {
  const form = useEventForm({
    event: null,
    startDate: spans[0]?.startDate ?? "",
    endDate: spans[spans.length - 1]?.endDate ?? "",
    spans,
    onSaved,
  });
  return (
    <>
      <EntryPanel
        title="일정 추가"
        heading={heading}
        variant={variant}
        hidden={hidden}
        onClose={onClose}
        footer={
          <>
            <Button variant="outline" onClick={onClose}>
              취소
            </Button>
            <Button onClick={form.openMail} disabled={!form.canSubmit}>
              다음
            </Button>
          </>
        }
      >
        <EventFields
          form={form}
          dates={
            <SelectionPeriod
              spans={spans}
              sheet={variant === "sheet"}
              splitNote={`떨어진 날짜는 나눠서 일정 ${spans.length}개로 추가합니다.`}
              onChangeDates={onChangeDates}
              required
              hideHint
            />
          }
        />
      </EntryPanel>
      {form.mailDialog}
    </>
  );
}
