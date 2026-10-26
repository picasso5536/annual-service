import { useId, useMemo, useState } from "react";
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
  type EventScopeOption,
} from "@/api/calendar";
import { departmentApi } from "@/api/departments";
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
import { Select, SelectContent, SelectTreeItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import TimeSelect from "@/components/TimeSelect";
import { flattenDepartments } from "@/lib/departmentTree";
import EntryPanel, { SelectionPeriod } from "./EntryPanel";
import { todayString } from "./useDateSelection";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";
import AudiencePicker, { departmentItem, toAudience, useAudienceOptions } from "./AudiencePicker";
import EventMailDialog, { type EventMailMode, type EventSummary } from "./EventMailDialog";

/** 일정 범위 선택지의 Select 값: "COMPANY" 또는 "DEPARTMENT:3" */
function scopeKey(scope: string, departmentId: number | null | undefined): string {
  return scope === "DEPARTMENT" ? `DEPARTMENT:${departmentId ?? ""}` : scope;
}

const TEXTAREA_CLASS =
  "flex w-full resize-none rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background " +
  "placeholder:text-muted-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring";

/**
 * 회사·팀 일정 입력과 저장. 날짜는 부르는 쪽이 정한다(수정 창의 날짜 칸, 캘린더 선택).
 * 캘린더에서 여러 날짜를 고르면 spans(달력 날짜가 바로 이어진 묶음)마다 일정 하나를 한 번에 추가한다.
 * 칸: 제목, 시각(비우면 종일), 장소, 참석 대상(팀·사용자), 내용, 비고, 범위, 색상(2026-10-23 사용자 시안).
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
  const [colorHex, setColorHex] = useState(detail?.colorHex ?? event?.colorHex ?? "#4f46e5");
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

  // 범위는 드롭다운 하나로 고른다(관리자: 전체 일정 + 모든 팀, 팀장: 맡은 팀). 기본값은 "선택"(미선택),
  // 수정이면 그 일정의 범위가 선택된 상태. 선택지에 없는 기존 범위(개인 일정 등)는 다시 고르게 한다.
  const { data: scopeOptions, isLoading: scopesLoading } = useQuery({
    queryKey: ["eventScopes"],
    queryFn: calendarApi.eventScopes,
  });
  const [selectedKey, setSelectedKey] = useState(() => (event ? scopeKey(event.scope, event.departmentId) : ""));
  const selectedScope: EventScopeOption | undefined = scopeOptions?.find(
    (o) => scopeKey(o.scope, o.departmentId) === selectedKey,
  );
  const previousScopeMissing = isEdit && !!scopeOptions && !selectedScope;
  // 부서 선택지는 서버가 트리 순서로 준다. 부서 트리로 깊이를 붙여 하위 부서를 들여쓴다
  // (팀장은 맡은 부서부터 보이므로 선택지 중 가장 얕은 부서를 0단계로 맞춘다)
  const { data: departmentTree = [] } = useQuery({
    queryKey: ["departments", "tree"],
    queryFn: departmentApi.tree,
  });
  const scopeDepth = useMemo(() => {
    const depthById = new Map(flattenDepartments(departmentTree).map((d) => [d.id, d.depth]));
    const depths = (scopeOptions ?? [])
      .filter((o) => o.departmentId != null)
      .map((o) => depthById.get(o.departmentId!) ?? 0);
    const base = depths.length > 0 ? Math.min(...depths) : 0;
    return (o: EventScopeOption) =>
      o.departmentId != null ? (depthById.get(o.departmentId) ?? base) - base : 0;
  }, [departmentTree, scopeOptions]);

  const timeStart = allDay ? null : startTime || null;
  const timeEnd = allDay || !startTime ? null : endTime || null;
  const sameDay = spans ? spans.every((s) => s.startDate === s.endDate) : startDate === endDate;
  const timeInvalid = !!timeStart && !!timeEnd && sameDay && timeEnd <= timeStart;

  const body = (notice: EventNotice): CalendarEventInput => ({
    title: title.trim(),
    startDate,
    endDate,
    allDay: event?.allDay ?? true,
    scope: selectedScope?.scope === "DEPARTMENT" ? "DEPARTMENT" : "COMPANY",
    departmentId: selectedScope?.departmentId ?? null,
    colorHex,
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
          scope: b.scope,
          departmentId: b.departmentId,
          colorHex: b.colorHex,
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

  /** 안내 창의 받는 사람 기본값: 참석 대상, 없으면 범위(부서 일정은 그 부서, 전체 일정은 최상위 부서들) */
  const defaultRecipients = (): AudienceItem[] => {
    if (attendees.length > 0) return attendees;
    if (selectedScope?.scope === "DEPARTMENT") {
      const item = departmentItem(audienceOptions, selectedScope.departmentId);
      return item ? [item] : [];
    }
    return (audienceOptions?.departments ?? [])
      .filter((d) => d.parentId == null)
      .map((d) => ({ type: "DEPARTMENT" as const, id: d.id, name: d.name }));
  };

  const summary: EventSummary = {
    title: title.trim(),
    period: spans ? formatSpans(spans) : `${startDate}${endDate !== startDate ? ` ~ ${endDate}` : ""}`,
    time: eventTimeText({ startTime: timeStart, endTime: timeEnd }),
    location: location.trim(),
    description: description.trim(),
    attendees,
    scopeLabel: selectedScope?.label ?? "",
  };

  return {
    isEdit,
    title,
    setTitle,
    colorHex,
    setColorHex,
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
    scopeOptions,
    scopesLoading,
    selectedKey,
    setSelectedKey,
    selectedScope,
    previousScopeMissing,
    scopeDepth,
    canSubmit:
      !!title.trim() &&
      !!selectedScope &&
      (spans ? spans.length > 0 : !!startDate && endDate >= startDate) &&
      (allDay || !!startTime) &&
      !timeInvalid &&
      !save.isPending,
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

/** 제목, (기간), 시각, 장소, 참석 대상, 내용, 비고, 범위·색상 */
function EventFields({ form, dates }: { form: EventFormState; dates: React.ReactNode }) {
  const { scopeOptions, selectedScope, selectedKey } = form;
  const id = useId();
  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <Label htmlFor="event-title">제목</Label>
        <Input id="event-title" value={form.title} maxLength={200} onChange={(e) => form.setTitle(e.target.value)} />
      </div>
      {dates}
      <div className="space-y-2">
        <div className="flex items-center justify-between">
          <Label htmlFor={`${id}-start-time`}>시각</Label>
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
        {!form.allDay && (
          <p className="text-xs text-muted-foreground">
            {form.timeInvalid
              ? "끝 시각은 시작 시각보다 늦어야 합니다."
              : "시작 시각은 첫날, 끝 시각은 마지막 날의 시각입니다. 끝 시각은 비워도 됩니다."}
          </p>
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
        <Label htmlFor={`${id}-attendees`}>참석 대상</Label>
        <AudiencePicker id={`${id}-attendees`} value={form.attendees} onChange={form.setAttendees} />
        <p className="text-xs text-muted-foreground">
          참석 대상이 알림을 받고, 안내 메일 받는 사람으로 미리 채워집니다. 비우면 일정 범위 전체가 대상입니다.
        </p>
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
      <div className="grid grid-cols-2 gap-3">
        <div className="space-y-2">
          <Label htmlFor="event-scope">범위</Label>
          <Select
            value={selectedScope ? selectedKey : ""}
            onValueChange={form.setSelectedKey}
            disabled={form.scopesLoading || scopeOptions?.length === 0}
          >
            <SelectTrigger id="event-scope">
              <SelectValue placeholder="선택" />
            </SelectTrigger>
            <SelectContent>
              {scopeOptions?.map((o) => {
                const key = scopeKey(o.scope, o.departmentId);
                return (
                  <SelectTreeItem key={key} value={key} depth={form.scopeDepth(o)}>
                    {o.label}
                  </SelectTreeItem>
                );
              })}
            </SelectContent>
          </Select>
          {scopeOptions?.length === 0 && <p className="text-xs text-destructive">등록할 수 있는 범위가 없습니다.</p>}
          {form.previousScopeMissing && (scopeOptions?.length ?? 0) > 0 && (
            <p className="text-xs text-muted-foreground">기존 범위는 고를 수 없는 범위입니다. 다시 선택해 주세요.</p>
          )}
        </div>
        <div className="space-y-2">
          <Label htmlFor="event-color">색상</Label>
          <Input id="event-color" type="color" value={form.colorHex} onChange={(e) => form.setColorHex(e.target.value)} />
        </div>
      </div>
      <p className="text-xs text-muted-foreground">범위는 캘린더에서 이 일정을 볼 수 있는 사람입니다.</p>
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
                  <Label htmlFor="event-start">시작일</Label>
                  <Input id="event-start" type="date" value={startDate} onChange={(e) => setStartDate(e.target.value)} />
                </div>
                <div className="space-y-2">
                  <Label htmlFor="event-end">종료일</Label>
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
            />
          }
        />
      </EntryPanel>
      {form.mailDialog}
    </>
  );
}
