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

/** 열려 있는 단계: 일정 내용 작성 창, 안내 메일 창(추가·수정·삭제), 없으면 null */
type Step = "content" | EventMailMode | null;

/**
 * 회사·팀 일정 입력과 저장. 날짜는 부르는 쪽이 정한다(수정 창의 날짜 칸, 캘린더 선택).
 * 캘린더에서 여러 날짜를 고르면 spans(달력 날짜가 바로 이어진 묶음)마다 일정 하나를 한 번에 추가한다.
 *
 * 세 단계(2026-10-26 사용자 결정): 패널·수정 창에서는 날짜와 참석 대상만 정하고 →
 * "일정 내용 작성" 창({@link EventContentDialog})에서 제목·시각·장소·내용·비고 →
 * "일정 안내 메일 작성" 창({@link EventMailDialog})에서 메일 발송 또는 메일 없이 저장.
 * 일정에는 제목·기간·참석 대상만 저장한다. 시각·장소·내용·비고는 안내 메일 내용을 채우는 데만 쓴다("상세 내용 = 메일").
 * 참석 대상이 보이는 사람·알림 받는 사람을 정하고(비우면 전체 일정, 인사관리자 이상만), 색은 서버가 고른다.
 *
 * @param event  수정할 일정. 없으면 추가
 * @param detail 수정할 일정의 상세(제목·참석 대상)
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
  // 아래 다섯 칸은 메일 내용에만 쓰고 저장하지 않는다(수정할 때도 빈 칸에서 시작)
  const [startTime, setStartTime] = useState("");
  const [endTime, setEndTime] = useState("");
  /** 종일(시각 없음). 시각을 고르면 끈다 */
  const [allDay, setAllDay] = useState(true);
  const [location, setLocation] = useState("");
  const [description, setDescription] = useState("");
  const [note, setNote] = useState("");
  const [attendees, setAttendees] = useState<AudienceItem[]>(detail?.attendees ?? []);
  const [step, setStep] = useState<Step>(null);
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
    attendees: toAudience(attendees),
    notice,
  });

  const save = useMutation({
    mutationFn: async (notice: EventNotice) => {
      if (isEdit && event) {
        await calendarApi.update(Number(event.id.slice(1)), body(notice));
      } else if (spans) {
        const b = body(notice);
        await calendarApi.createMany({ title: b.title, allDay: b.allDay, attendees: b.attendees, notice, spans });
      } else {
        await calendarApi.create(body(notice));
      }
      return notice;
    },
    onSuccess: (notice) => {
      toast({ title: notice.sendMail ? "저장하고 안내 메일을 보냈습니다." : "저장되었습니다.", variant: "success" });
      setStep(null);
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
      setStep(null);
      onDeleted?.();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  /** 비운 참석 대상(전체 일정)은 인사관리자 이상만. 팀장은 맡은 팀 사람을 하나 이상 골라야 한다 */
  const attendeesRequired = !!audienceOptions && audienceOptions.attendeeDepartmentIds != null;
  /** 날짜·이 참석 대상으로 다음 단계(일정 내용 작성)로 갈 수 있는지 */
  const targetReadyWith = (who: AudienceItem[]) =>
    !!audienceOptions &&
    (!attendeesRequired || who.length > 0) &&
    (spans ? spans.length > 0 : !!startDate && endDate >= startDate);
  /** 일정 내용 창에서 안내 메일 창으로 갈 수 있는지 */
  const contentReady = !!title.trim() && (allDay || !!startTime) && !timeInvalid && !save.isPending;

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
    note: note.trim(),
    attendees,
    scopeLabel: "직원",
  };

  const mailMode = step === "content" ? null : step;

  return {
    isEdit,
    attendees,
    setAttendees,
    attendeesRequired,
    canContinue: targetReadyWith(attendees),
    /**
     * 추가할 때 참석 대상 창에서 "다음": 대상을 넣고 날짜가 정해져 있으면 바로 일정 내용 창으로 넘어간다(2026-10-26 사용자 요청).
     * 수정은 적용만 한다.
     */
    continueFromAudience: isEdit
      ? undefined
      : (items: AudienceItem[]) => {
          setAttendees(items);
          if (targetReadyWith(items)) setStep("content");
          else toast({ title: "빨간 * 칸을 채운 뒤 다음을 눌러 주세요.", variant: "destructive" });
        },
    /** "다음": 일정 내용 작성 창을 연다 */
    openContent: () => setStep("content"),
    openDelete: () => setStep("delete"),
    dialogs: (
      <>
        {step === "content" && (
          <EventContentDialog
            isEdit={isEdit}
            fields={{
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
            }}
            canSubmit={contentReady}
            onCancel={() => setStep(null)}
            onSubmit={() => setStep(isEdit ? "update" : "create")}
          />
        )}
        {mailMode && (
          <EventMailDialog
            mode={mailMode}
            summary={summary}
            defaultRecipients={defaultRecipients()}
            pending={save.isPending || remove.isPending}
            // 추가·수정은 일정 내용 창으로 돌아가 쓴 칸을 그대로 둔다. 삭제는 닫는다
            onCancel={() => setStep(mailMode === "delete" ? null : "content")}
            onSubmit={(notice) => (mailMode === "delete" ? remove.mutate(notice) : save.mutate(notice))}
          />
        )}
      </>
    ),
  };
}

type EventFormState = ReturnType<typeof useEventForm>;

interface ContentFields {
  title: string;
  setTitle: (v: string) => void;
  allDay: boolean;
  setAllDay: (v: boolean) => void;
  startTime: string;
  setStartTime: (v: string) => void;
  endTime: string;
  setEndTime: (v: string) => void;
  timeInvalid: boolean;
  location: string;
  setLocation: (v: string) => void;
  description: string;
  setDescription: (v: string) => void;
  note: string;
  setNote: (v: string) => void;
}

/**
 * "일정 내용 작성" 창: 제목, 시각(종일), 장소, 내용, 비고. 제목만 캘린더에 저장하고 나머지는 안내 메일 내용에 들어간다.
 * 닫아도 쓴 칸은 남는다(다시 "다음"을 누르면 그대로).
 */
function EventContentDialog({
  isEdit,
  fields: f,
  canSubmit,
  onCancel,
  onSubmit,
}: {
  isEdit: boolean;
  fields: ContentFields;
  canSubmit: boolean;
  onCancel: () => void;
  onSubmit: () => void;
}) {
  const id = useId();
  return (
    <Dialog open onOpenChange={(o) => !o && onCancel()}>
      <DialogContent className="max-h-[90dvh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>{isEdit ? "일정 내용 수정" : "일정 내용 작성"}</DialogTitle>
          <DialogDescription>
            캘린더에는 제목만 저장됩니다. 시각·장소·내용·비고는 다음 단계의 안내 메일 내용에 들어갑니다.
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor={`${id}-title`}>
              제목
              <RequiredMark />
            </Label>
            <Input id={`${id}-title`} value={f.title} maxLength={200} onChange={(e) => f.setTitle(e.target.value)} />
          </div>
          <div className="space-y-2">
            <div className="flex items-center justify-between">
              <Label htmlFor={`${id}-start-time`}>
                시각
                {!f.allDay && <RequiredMark />}
              </Label>
              <label className="flex items-center gap-1.5 text-sm">
                <input
                  type="checkbox"
                  checked={f.allDay}
                  onChange={(e) => {
                    f.setAllDay(e.target.checked);
                    if (e.target.checked) {
                      f.setStartTime("");
                      f.setEndTime("");
                    }
                  }}
                />
                종일
              </label>
            </div>
            {!f.allDay && (
              <div className="flex flex-wrap items-center gap-2">
                <TimeSelect id={`${id}-start-time`} label="시작 시각" value={f.startTime} onChange={f.setStartTime} />
                <span className="text-muted-foreground">~</span>
                <TimeSelect label="끝 시각" value={f.endTime} onChange={f.setEndTime} disabled={!f.startTime} />
              </div>
            )}
            {!f.allDay && f.timeInvalid && (
              <p className="text-xs text-destructive">끝 시각은 시작 시각보다 늦어야 합니다.</p>
            )}
          </div>
          <div className="space-y-2">
            <Label htmlFor={`${id}-location`}>장소</Label>
            <Input
              id={`${id}-location`}
              value={f.location}
              maxLength={EVENT_LIMITS.location}
              placeholder="예: 3층 대회의실"
              onChange={(e) => f.setLocation(e.target.value)}
            />
          </div>
          <div className="space-y-2">
            <Label htmlFor={`${id}-description`}>내용</Label>
            <textarea
              id={`${id}-description`}
              value={f.description}
              rows={4}
              maxLength={EVENT_LIMITS.description}
              onChange={(e) => f.setDescription(e.target.value)}
              className={TEXTAREA_CLASS}
            />
          </div>
          <div className="space-y-2">
            <Label htmlFor={`${id}-note`}>비고</Label>
            <Input
              id={`${id}-note`}
              value={f.note}
              maxLength={EVENT_LIMITS.note}
              onChange={(e) => f.setNote(e.target.value)}
            />
          </div>
        </div>
        <DialogFooter className="gap-2">
          <Button variant="outline" onClick={onCancel}>
            취소
          </Button>
          <Button onClick={onSubmit} disabled={!canSubmit}>
            일정 안내 메일 작성
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 패널·수정 창의 칸: (기간), 참석 대상 */
function EventTargetFields({ form, dates }: { form: EventFormState; dates: React.ReactNode }) {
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
          onContinue={form.continueFromAudience}
        />
      </div>
    </div>
  );
}

/**
 * 일정 수정(일정 막대 클릭)·추가 창. 수정이면 상세(제목·참석 대상)를 받아 온 뒤 칸을 채운다.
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
            <DialogDescription>
              {detail?.title ? `"${detail.title}" — ` : ""}날짜와 참석 대상을 정하고 다음을 누르면 제목과 안내 메일을 씁니다.
            </DialogDescription>
          </DialogHeader>
          <EventTargetFields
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
              <Button onClick={form.openContent} disabled={!form.canContinue}>
                다음
              </Button>
            </div>
          </DialogFooter>
        </DialogContent>
      </Dialog>
      {form.dialogs}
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
            <Button onClick={form.openContent} disabled={!form.canContinue}>
              다음
            </Button>
          </>
        }
      >
        <EventTargetFields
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
      {form.dialogs}
    </>
  );
}
