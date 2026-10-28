import { useId, useState } from "react";
import { Info } from "lucide-react";
import { EVENT_LIMITS, eventTimeText, type AudienceItem, type EventNotice } from "@/api/calendar";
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
import { useConfirm } from "@/components/ui/confirm";
import TimeSelect from "@/components/TimeSelect";
import AudiencePicker, { toAudience, useAudienceOptions } from "./AudiencePicker";
import { RequiredMark } from "./EntryPanel";

/** 안내 창을 연 이유: 추가 · 수정 · 삭제 */
export type EventMailMode = "create" | "update" | "delete";

/** 왼쪽 "일정 요약"과 메일 내용 자동 삽입에 쓰는 일정 정보(앞 단계에서 정한 날짜·참석 대상) */
export interface EventSummary {
  /** "2026-11-05" 또는 "11/5 ~ 11/7" */
  period: string;
  /** 하루짜리 일정이 있는지(그 일정은 끝 시각이 시작 시각보다 늦어야 한다) */
  hasSingleDay: boolean;
  /** 참석 대상(비면 전 직원) */
  attendees: AudienceItem[];
  /** 참석 대상이 없을 때 보이는 이름(예: "직원" → "직원 전체") */
  scopeLabel: string;
}

/** 이 창에서 정해 일정에 저장하는 칸: 제목(= 메일 제목), 시각, 상세 내용(= 메일 내용) */
export interface EventMailFields {
  title: string;
  /** "HH:mm", 비면 종일 */
  startTime: string | null;
  endTime: string | null;
  content: string;
}

const INTRO: Record<EventMailMode, string> = {
  create: "아래와 같이 일정을 안내드립니다.",
  update: "아래와 같이 일정이 변경되었습니다.",
  delete: "아래 일정이 취소되었습니다.",
};

const SUBJECT_PREFIX: Record<EventMailMode, string> = { create: "", update: "[변경] ", delete: "[취소] " };

function attendeeText(s: EventSummary): string {
  return s.attendees.length > 0 ? s.attendees.map((a) => a.name).join(", ") : `${s.scopeLabel} 전체`;
}

/** 일정 정보 목록(메일 내용에 넣는 부분). 제목을 아직 안 썼으면 일정 줄은 넣지 않는다 */
function infoBlock(s: EventSummary, title: string, time: string): string {
  return [
    title && `■ 일정: ${title}`,
    `■ 날짜: ${s.period}`,
    `■ 시각: ${time || "종일"}`,
    `■ 참석 대상: ${attendeeText(s)}`,
  ]
    .filter(Boolean)
    .join("\n");
}

/** 미리 채우는 메일 내용: 인사말 + (일정 정보) + 맺음말. 자세한 내용은 사용자가 여기에 쓴다 */
export function defaultMailBody(
  mode: EventMailMode,
  s: EventSummary,
  withInfo: boolean,
  title = "",
  time = "",
): string {
  const parts = ["안녕하세요.", INTRO[mode]];
  if (withInfo) parts.push(infoBlock(s, title, time));
  parts.push(mode === "delete" ? "일정에 참고 부탁드립니다.\n감사합니다." : "참고 부탁드립니다.\n감사합니다.");
  return parts.join("\n\n");
}

/**
 * "일정 안내 메일 작성" 창(2026-10-23 사용자 시안). 왼쪽은 일정 요약, 오른쪽은 받는 사람·제목·시각·메일 내용.
 * 앞 단계(패널·수정 창)에서는 날짜와 참석 대상만 고르고, 제목·시각·내용은 이 창에서 정해 저장한다(2026-10-26 사용자 결정:
 * 창을 두 번 띄우지 않게). 제목 = 일정 제목 = 메일 제목(수정·삭제 메일은 앞에 [변경]/[취소]), 메일 내용 = 일정의 상세 내용,
 * 시각은 일정에 저장된다(V30, 비우면 종일). "메일 없이 저장"해도 같다.
 * 받는 사람은 참석 대상(없으면 최상위 부서 = 전 직원)으로, 내용은 인사말 + 일정 정보 + 맺음말로 미리 채우고,
 * 내용을 고치기 전까지는 제목·시각을 바꾸면 일정 정보도 따라 바뀐다.
 * 버튼: 취소 / 메일 없이 저장(삭제) / 메일 발송. 어느 쪽이든 앱 알림은 지금처럼 간다.
 *
 * @param saved    수정·삭제할 일정에 저장된 제목·시각·상세 내용. 있으면 칸을 이것으로 채운다
 * @param onSubmit 고른 안내와 이 창의 칸으로 저장·삭제한다(실패하면 창은 열려 있다)
 */
export default function EventMailDialog({
  mode,
  summary,
  defaultRecipients,
  saved,
  pending,
  onCancel,
  onSubmit,
}: {
  mode: EventMailMode;
  summary: EventSummary;
  defaultRecipients: AudienceItem[];
  saved?: { title: string; startTime: string | null; endTime: string | null; content: string | null } | null;
  pending: boolean;
  onCancel: () => void;
  onSubmit: (notice: EventNotice, fields: EventMailFields) => void;
}) {
  const id = useId();
  const confirm = useConfirm();
  const readOnly = mode === "delete";
  const [recipients, setRecipients] = useState<AudienceItem[]>(defaultRecipients);
  const [title, setTitle] = useState(saved?.title ?? "");
  // 시각은 늘 보이는 시·분 칸(2026-10-28 사용자 요청: 종일 체크 대신, 시간차 시각 고르기처럼). 비우면 종일이 기본
  const [startTime, setStartTime] = useState(saved?.startTime ?? "");
  const [endTime, setEndTime] = useState(saved?.endTime ?? "");
  const [autoInfo, setAutoInfo] = useState(true);
  /** 사용자가 고친 메일 내용. 고치기 전(null)에는 제목·시각에 맞춰 미리 채운 내용을 보인다. 저장된 상세 내용도 고친 내용으로 본다 */
  const [editedBody, setEditedBody] = useState<string | null>(saved?.content || null);
  const teamCount = summary.attendees.filter((a) => a.type === "DEPARTMENT").length;
  /** 팀장이면 받는 사람을 맡은 팀(하위 포함)으로만 고른다(고르기 칸이 거른다, 보낼 때 서버가 다시 본다) */
  const { data: audienceOptions } = useAudienceOptions();
  const limited = audienceOptions?.attendeeDepartmentIds != null;

  const start = startTime || null;
  const end = start ? endTime || null : null;
  const timeText = eventTimeText({ startTime: start, endTime: end });
  const body = editedBody ?? defaultMailBody(mode, summary, autoInfo, title.trim(), timeText);

  const toggleAutoInfo = async (next: boolean) => {
    if (editedBody != null) {
      const ok = await confirm({
        title: "메일 내용을 다시 채울까요?",
        description: "지금 메일 내용은 사라지고 미리 채운 내용으로 바뀝니다.",
        confirmText: "다시 채우기",
      });
      if (!ok) return;
    }
    setAutoInfo(next);
    setEditedBody(null);
  };

  /** 시각 칸 오류(없으면 null): 하루 일정이면 끝이 시작보다 늦어야 한다. 시작이 비면 종일이라 오류가 없다 */
  const timeError =
    start && end && summary.hasSingleDay && end <= start ? "끝 시각은 시작 시각보다 늦어야 합니다." : null;
  const canSave = readOnly || (!!title.trim() && !timeError);
  const canSend = canSave && recipients.length > 0 && !!body.trim() && !pending;
  const withoutMailLabel = mode === "delete" ? "메일 없이 삭제" : "메일 없이 저장";
  const fields = (): EventMailFields => ({ title: title.trim(), startTime: start, endTime: end, content: body });

  return (
    <Dialog open onOpenChange={(o) => !o && !pending && onCancel()}>
      <DialogContent className="max-h-[90dvh] max-w-4xl overflow-y-auto">
        <DialogHeader>
          <DialogTitle>일정 안내 메일 작성</DialogTitle>
          <DialogDescription>
            {mode === "delete"
              ? "일정을 삭제하면서 받는 사람에게 삭제 안내 메일을 보냅니다."
              : "제목·시각·메일 내용이 일정에 저장되어, 일정을 누르면 볼 수 있습니다(메일 없이 저장해도)."}{" "}
            앱 알림은 메일과 상관없이 참석 대상(없으면 전 직원)에게 갑니다.
          </DialogDescription>
        </DialogHeader>

        <div className="grid gap-6 md:grid-cols-[260px_1fr]">
          <section aria-label="일정 요약" className="space-y-3 rounded-md border bg-muted/40 p-4 text-sm">
            <h3 className="font-semibold">일정 요약</h3>
            <dl className="space-y-2">
              <div>
                <dt className="text-xs text-muted-foreground">제목</dt>
                <dd className="break-words font-medium">{title.trim() || "-"}</dd>
              </div>
              <div>
                <dt className="text-xs text-muted-foreground">날짜</dt>
                <dd>{summary.period}</dd>
              </div>
              <div>
                <dt className="text-xs text-muted-foreground">시각</dt>
                <dd>{timeText || "종일"}</dd>
              </div>
              <div>
                <dt className="text-xs text-muted-foreground">
                  참석 대상{teamCount > 0 && ` (총 ${teamCount}개 팀)`}
                </dt>
                <dd className="break-words">{attendeeText(summary)}</dd>
              </div>
            </dl>
          </section>

          <section aria-label="메일 작성" className="space-y-4">
            <div className="flex items-center justify-between gap-2">
              <h3 className="text-sm font-semibold">메일 작성</h3>
              <label className="flex items-center gap-1.5 text-sm">
                <input type="checkbox" checked={autoInfo} onChange={(e) => void toggleAutoInfo(e.target.checked)} />
                일정 정보 자동 삽입
                <span
                  className="text-muted-foreground"
                  title={
                    "켜면 메일 내용에 일정 제목·날짜·시각·참석 대상을 넣습니다. 장소 같은 자세한 내용은 메일 내용에 직접 씁니다.\n" +
                    "켜고 끌 때마다 메일 내용을 다시 채웁니다(고친 내용이 있으면 먼저 묻습니다)."
                  }
                >
                  <Info className="h-4 w-4" aria-label="일정 정보 자동 삽입 안내" />
                </span>
              </label>
            </div>
            <div className="space-y-2">
              <Label htmlFor={`${id}-to`}>받는 사람</Label>
              <AudiencePicker id={`${id}-to`} value={recipients} onChange={setRecipients} placeholder="팀·이름을 검색해 추가" />
              <p className="text-xs text-muted-foreground">
                선택한 팀(하위 팀 포함)의 모든 구성원에게 메일이 발송됩니다. 받는 사람끼리는 주소가 보이지 않습니다(숨은 참조).
                {limited && " 팀장은 맡은 팀(하위 팀 포함)과 그 소속 사람에게만 보낼 수 있습니다."}
              </p>
            </div>
            <div className="space-y-2">
              <Label htmlFor={`${id}-subject`}>
                제목
                {!readOnly && <RequiredMark />}
              </Label>
              <Input
                id={`${id}-subject`}
                value={title}
                readOnly={readOnly}
                maxLength={EVENT_LIMITS.mailSubject - SUBJECT_PREFIX[mode].length}
                onChange={(e) => setTitle(e.target.value)}
              />
              <p className="text-xs text-muted-foreground">
                일정 제목이자 메일 제목입니다.
                {SUBJECT_PREFIX[mode] && ` 메일 제목: ${SUBJECT_PREFIX[mode]}${title.trim()}`}
              </p>
            </div>
            <div className="space-y-2">
              <Label htmlFor={`${id}-start`}>시각</Label>
              <div className="flex flex-wrap items-center gap-2">
                <TimeSelect
                  id={`${id}-start`}
                  value={startTime}
                  onChange={setStartTime}
                  fromHour={0}
                  toHour={23}
                  minuteStep={5}
                  disabled={readOnly}
                  label="시작 시각"
                />
                <span className="text-muted-foreground">~</span>
                <TimeSelect
                  value={endTime}
                  onChange={setEndTime}
                  fromHour={0}
                  toHour={23}
                  minuteStep={5}
                  disabled={readOnly || !startTime}
                  label="끝 시각(선택)"
                />
                {/* 늘 보이는 버튼(2026-10-28 사용자 요청: 글씨 같아 안 보였다). 시각이 비면 눌린 모양 = 지금 하루 종일 */}
                <Button
                  type="button"
                  variant={start ? "outline" : "default"}
                  size="sm"
                  aria-pressed={!start}
                  disabled={readOnly}
                  onClick={() => {
                    setStartTime("");
                    setEndTime("");
                  }}
                >
                  하루 종일
                </Button>
              </div>
              {timeError ? (
                <p className="text-xs text-destructive">{timeError}</p>
              ) : (
                <p className="text-xs text-muted-foreground">
                  {start
                    ? "끝 시각은 비워도 됩니다. 여러 날 일정이면 시작일의 시작 시각, 종료일의 끝 시각입니다. 하루 종일로 되돌리려면 \"하루 종일\"을 누릅니다."
                    : "지금은 하루 종일 일정입니다. 시각을 정하려면 시작 시각을 고릅니다."}
                </p>
              )}
            </div>
            <div className="space-y-2">
              <Label htmlFor={`${id}-body`}>메일 내용</Label>
              <textarea
                id={`${id}-body`}
                value={body}
                maxLength={EVENT_LIMITS.mailBody}
                rows={12}
                onChange={(e) => setEditedBody(e.target.value)}
                className="flex w-full resize-none rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background placeholder:text-muted-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
              />
              <p className="flex justify-between gap-2 text-xs text-muted-foreground">
                <span>메일 맨 위에는 메일 제목이 큰 글씨로 들어갑니다.</span>
                <span className="shrink-0">
                  {body.length} / {EVENT_LIMITS.mailBody}
                </span>
              </p>
            </div>
          </section>
        </div>

        <DialogFooter className="gap-2 sm:justify-end">
          <Button variant="outline" onClick={onCancel} disabled={pending}>
            취소
          </Button>
          <Button
            variant="secondary"
            onClick={() => onSubmit({ sendMail: false }, fields())}
            disabled={pending || !canSave}
          >
            {withoutMailLabel}
          </Button>
          <Button
            variant={mode === "delete" ? "destructive" : "default"}
            disabled={!canSend}
            onClick={() =>
              onSubmit(
                {
                  sendMail: true,
                  recipients: toAudience(recipients),
                  subject: `${SUBJECT_PREFIX[mode]}${title.trim()}`,
                  body,
                },
                fields(),
              )
            }
          >
            메일 발송
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
