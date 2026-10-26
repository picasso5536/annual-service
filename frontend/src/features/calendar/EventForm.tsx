import { useId, useState } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import {
  calendarApi,
  eventTimeText,
  EVENT_LIMITS,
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
import TimeSelect from "@/components/TimeSelect";
import EntryPanel, { RequiredMark, SelectionPeriod } from "./EntryPanel";
import { todayString } from "./useDateSelection";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";
import { toAudience, useAudienceOptions } from "./AudiencePicker";
import AudienceField from "./AudienceDialog";
import EventMailDialog, { type EventMailMode, type EventSummary } from "./EventMailDialog";

const TEXTAREA_CLASS =
  "flex w-full resize-none rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background " +
  "placeholder:text-muted-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring";

/**
 * 회사·팀 일정 입력과 저장. 날짜는 부르는 쪽이 정한다(수정 창의 날짜 칸, 캘린더 선택).
 * 캘린더에서 여러 날짜를 고르면 spans(달력 날짜가 바로 이어진 묶음)마다 일정 하나를 한 번에 추가한다.
 * 칸: 제목, 시각(비우면 종일), 장소, 참석 대상, 내용, 비고(2026-10-23 사용자 시안).
 * 범위·색상 칸은 2026-10-26 없앴다: 참석 대상이 보이는 사람·알림 받는 사람을 정하고(비우면 전체 일정, 인사관리자 이상만),
 * 색은 서버가 같은 기간 다른 일정과 겹치지 않게 고른다.
 * 저장·삭제는 "일정 안내 메일 작성" 창({@link EventMailDialog})을 거친다: 메일 발송 또는 메일 없이 저장.
 *
 * @param event  수정할 일정. 없으면 추가
 * @param detail 수정할 일정의 상세(시각·장소·참석 대상 등)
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
  const [title, setTitle] = useState(detail?.title ?? event?.title ?? "");
  const [startTime, setStartTime] = useState(detail?.startTime ?? "");
  const [endTime, setEndTime] = useState(detail?.endTime ?? "");
  /** 종일 일정(시각 없음). 시각을 고르면 끈다 */
  const [allDay, setAllDay] = useState(!detail?.startTime);
  const [location, setLocation] = useState(detail?.location ?? "");
  const [description, setDescription] = useState(detail?.description ?? "");
  const [note, setNote] = useState(detail?.note ?? "");
  const [attendees, setAttendees] = useState<AudienceItem[]>(detail?.attendees ?? []);
  /** 열려 있는 안내 창(추가·수정·삭제), 없으면 null */
  const [mailMode, setMailMode] = useState<EventMailMode | null>(null);
  const { data: audienceOptions } = useAudienceOptions();

  const timeStart = allDay ? null : startTime || null;
  const timeEnd = allDay || !startTime ? null : endTime || null;
  const sameDay = spans ? spans.every((s) => s.startDate === s.endDate) : startDate === endDate;
  const timeInvalid = !!timeStart && !!timeEnd && sameDay && timeEnd <= timeStart;

  const body = (notice: EventNotice): CalendarEventInput => ({
    title: title.trim(),
    startDate,
    endDate,
    allDay: event?.allDay ?? true,
    startTime: timeStart,
    endTime: timeEnd,
    location: location.trim() || null,
    description: description.trim() || null,
    note: note.trim() || null,
    attendees: toAudience(attendees),
    notice,
  });

  const save = useMutation({
    mutationFn: async (notice: EventNotice) => {
      if (isEdit && event) {
        await calendarApi.update(Number(event.id.slice(1)), body(notice));
      } else if (spans) {
        const b = body(notice);
        await calendarApi.createMany({
          title: b.title,
          allDay: b.allDay,
          startTime: b.startTime,
          endTime: b.endTime,
          location: b.location,
          description: b.description,
          note: b.note,
          attendees: b.attendees,
          notice: b.notice,
          spans,
        });
      } else {
        await calendarApi.create(body(notice));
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
  /** 이 참석 대상으로 저장(안내 창 열기)할 수 있는지 */
  const readyWith = (who: AudienceItem[]) =>
    !!title.trim() &&
    !!audienceOptions &&
    (!attendeesRequired || who.length > 0) &&
    (spans ? spans.length > 0 : !!startDate && endDate >= startDate) &&
    (allDay || !!startTime) &&
    !timeInvalid &&
    !save.isPending;

  /** 안내 창의 받는 사람 기본값: 참석 대상, 없으면(전체 일정) 최상위 부서들 */
  const defaultRecipients = (): AudienceItem[] => {
    if (attendees.length > 0) return attendees;
    // 최상위 부서는 하나(회사)라 받는 사람 칩도 "전 직원"으로 보인다(2026-10-26 사용자 요청: "MLsoft" 칩이 전 직원이란 뜻이었다)
    const tops = (audienceOptions?.departments ?? []).filter((d) => d.parentId == null);
    return tops.map((d) => ({ type: "DEPARTMENT" as const, id: d.id, name: tops.length === 1 ? "전 직원" : d.name }));
  };

  const summary: EventSummary = {
    title: title.trim(),
    period: spans ? formatSpans(spans) : `${startDate}${endDate !== startDate ? ` ~ ${endDate}` : ""}`,
    time: eventTimeText({ startTime: timeStart, endTime: timeEnd }),
    location: location.trim(),
    description: description.trim(),
    attendees,
    scopeLabel: "직원",
  };

  return {
    isEdit,
    title,
    setTitle,
    allDay,
    setAllDay,
    startTime,
    setStartTime,
    endTime,
    setEndTime,
    timeInvalid,
    location,
    setLocation,
    description,
    setDescription,
    note,
    setNote,
    attendees,
    setAttendees,
    attendeesRequired,
    canSubmit: readyWith(attendees),
    /**
     * 추가할 때 참석 대상 창에서 "다음": 대상을 넣고 다른 칸이 다 차 있으면 바로 안내 메일 창으로 넘어간다(2026-10-26 사용자 요청).
     * 수정은 적용만 한다. 다른 칸이 비어 있으면 적용만 하고 일정 창에 남는다.
     */
    continueToMail: isEdit
      ? undefined
      : (items: AudienceItem[]) => {
          setAttendees(items);
          if (readyWith(items)) setMailMode("create");
          else toast({ title: "빨간 * 칸을 채운 뒤 일정 안내 메일 작성을 눌러 주세요.", variant: "destructive" });
        },
    /** "일정 안내 메일 작성": 안내 창을 연다(저장은 창에서) */
    openMail: () => setMailMode(isEdit ? "update" : "create"),
    openDelete: () => setMailMode("delete"),
    mailDialog: mailMode && (
      <EventMailDialog
        mode={mailMode}
        summary={summary}
        defaultRecipients={defaultRecipients()}
        pending={save.isPending || remove.isPending}
        onCancel={() => setMailMode(null)}
        onSubmit={(notice) => (mailMode === "delete" ? remove.mutate(notice) : save.mutate(notice))}
      />
    ),
  };
}

type EventFormState = ReturnType<typeof useEventForm>;

/** 제목, (기간), 시각, 장소, 참석 대상, 내용, 비고 */
function EventFields({ form, dates }: { form: EventFormState; dates: React.ReactNode }) {
  const id = useId();
  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <Label htmlFor="event-title">
          제목
          <RequiredMark />
        </Label>
        <Input id="event-title" value={form.title} maxLength={200} onChange={(e) => form.setTitle(e.target.value)} />
      </div>
      {dates}
      <div className="space-y-2">
        <div className="flex items-center justify-between">
          <Label htmlFor={`${id}-start-time`}>
            시각
            {!form.allDay && <RequiredMark />}
          </Label>
          <label className="flex items-center gap-1.5 text-sm">
            <input
              type="checkbox"
              checked={form.allDay}
              onChange={(e) => {
                form.setAllDay(e.target.checked);
                if (e.target.checked) {
                  form.setStartTime("");
                  form.setEndTime("");
                }
              }}
            />
            종일
          </label>
        </div>
        {!form.allDay && (
          <div className="flex flex-wrap items-center gap-2">
            <TimeSelect id={`${id}-start-time`} label="시작 시각" value={form.startTime} onChange={form.setStartTime} />
            <span className="text-muted-foreground">~</span>
            <TimeSelect
              label="끝 시각"
              value={form.endTime}
              onChange={form.setEndTime}
              disabled={!form.startTime}
            />
          </div>
        )}
        {!form.allDay && form.timeInvalid && (
          <p className="text-xs text-destructive">끝 시각은 시작 시각보다 늦어야 합니다.</p>
        )}
      </div>
      <div className="space-y-2">
        <Label htmlFor={`${id}-location`}>장소</Label>
        <Input
          id={`${id}-location`}
          value={form.location}
          maxLength={EVENT_LIMITS.location}
          placeholder="예: 3층 대회의실"
          onChange={(e) => form.setLocation(e.target.value)}
        />
      </div>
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
      <div className="space-y-2">
        <Label htmlFor={`${id}-description`}>내용</Label>
        <textarea
          id={`${id}-description`}
          value={form.description}
          rows={3}
          maxLength={EVENT_LIMITS.description}
          onChange={(e) => form.setDescription(e.target.value)}
          className={TEXTAREA_CLASS}
        />
      </div>
      <div className="space-y-2">
        <Label htmlFor={`${id}-note`}>비고</Label>
        <Input
          id={`${id}-note`}
          value={form.note}
          maxLength={EVENT_LIMITS.note}
          onChange={(e) => form.setNote(e.target.value)}
        />
      </div>
    </div>
  );
}

/**
 * 일정 수정(일정 막대 클릭)·추가 창. 수정이면 상세(시각·장소·참석 대상 등)를 받아 온 뒤 칸을 채운다.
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
  const eventId = event ? Number(event.id.slice(1)) : null;
  const { data: detail, isLoading, error } = useQuery({
    queryKey: ["calendarEventDetail", eventId],
    queryFn: () => calendarApi.detail(eventId!),
    enabled: eventId != null,
    // 창을 열 때마다 새로 받는다(다른 사람이 고쳤을 수 있다)
    gcTime: 0,
  });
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
              제목·기간·시각·장소·참석 대상·내용·비고·범위·색상을 정해 캘린더 일정을 저장합니다.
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
                일정 안내 메일 작성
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
              일정 안내 메일 작성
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
