import { useEffect, useMemo, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import { CalendarRange, Loader2, Search, X } from "lucide-react";
import { employeeApi } from "@/api/employees";
import { leaveApi } from "@/api/leave";
import { extractErrorCode, extractErrorMessage } from "@/api/client";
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
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import TimeSelect from "@/components/TimeSelect";
import { useConfirm } from "@/components/ui/confirm";
import { formatDays, REASON_MAX } from "@/lib/leaveFormat";
import {
  formatSpans,
  ruleAutoFill,
  spanDays,
  useHolidayStatus,
  useSpecialRuleAutoDates,
  type DateSpan,
} from "@/lib/dateSpans";
import { DAY_BASIS_LABEL, HALF_DAY_LABEL, type Employee, type HalfDayPart } from "@/types";
import DateRangePickerDialog from "@/features/calendar/DateRangePickerDialog";
import { HalfDayPartSelect } from "./LeaveRequestForm";
import { shortOfRule, shortOfRuleConfirm } from "./ruleShortfall";

/**
 * 휴가 직접 등록 입력과 등록. 날짜(이어진 묶음)는 부르는 쪽이 정한다(등록 창의 달력, 캘린더 선택).
 * 묶음마다 등록 한 건(바로 승인)이고, 하나라도 걸리면 아무것도 등록하지 않는다.
 * 반차·시간차·반일 규정이면 isPartial 이 켜지고 첫 날짜 하나만 보낸다.
 */
export function useLeaveRegisterForm({ spans, onDone, onAutoDates }: {
  spans: DateSpan[];
  onDone: () => void;
  /** 경조사·공가 규정을 처음 고를 때 시작일부터 규정 일수만큼 자동으로 고른 근무일(신청 창과 같음) */
  onAutoDates?: (dates: string[], spans: DateSpan[]) => void;
}) {
  const start = spans[0]?.startDate ?? "";
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();

  const [employee, setEmployee] = useState<Employee | null>(null);
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [typeId, setTypeId] = useState("");
  const [specialRuleId, setSpecialRuleId] = useState("");
  const [halfDayPart, setHalfDayPart] = useState<HalfDayPart | "">("");
  const [hours, setHours] = useState("");
  // 시간차 시작 시각 "HH:mm"(2026-10-23)
  const [startTime, setStartTime] = useState("");
  const [reason, setReason] = useState("");

  // 입력이 잠깐 멈추면 검색한다
  useEffect(() => {
    const t = setTimeout(() => setSearch(keyword.trim()), 250);
    return () => clearTimeout(t);
  }, [keyword]);

  // 검색어가 없어도 재직자 전체를 보여 줘 바로 고를 수 있게 한다(2026-10-22 사용자 요청). 사내 인원이라 한 번에 받는다
  const { data: found, isFetching: searching } = useQuery({
    queryKey: ["registerEmployeeSearch", search],
    queryFn: () => employeeApi.search({ keyword: search || undefined, page: 0, size: 1000 }),
    enabled: !employee,
  });
  const candidates = (found?.content ?? []).filter((e) => e.status !== "RESIGNED");

  const { data: types = [] } = useQuery({ queryKey: ["leaveTypes", "active"], queryFn: leaveApi.activeTypes });
  const usableTypes = useMemo(() => types.filter((t) => t.policyEnabled), [types]);
  const selectedType = usableTypes.find((t) => String(t.id) === typeId);
  const specialRules = selectedType?.specialRules ?? [];
  const needsRule = specialRules.length > 0;
  // 1일 미만 규정(예: 생일 0.5일)은 오전·오후 반차로만 등록한다
  const selectedRule = specialRules.find((r) => String(r.id) === specialRuleId);
  const halfDayRule = !!selectedRule && selectedRule.days < 1;
  useSpecialRuleAutoDates(start, specialRuleId, selectedRule?.days, spans, onAutoDates,
    selectedRule?.dayBasis === "CALENDAR_DAYS");
  // 종일이 아닌 종류(반차·시간차)와 반일 규정은 하루만 등록한다
  const isPartial = (!!selectedType && selectedType.portion !== "FULL") || halfDayRule;
  const isHourly = selectedType?.portion === "HOURLY";
  const sendSpans: DateSpan[] = isPartial ? (start ? [{ startDate: start, endDate: start }] : []) : spans;
  // 규정보다 적게 등록하는지 셀 때 쓰는 공휴일(고른 날짜의 연도)
  const holidayStatus = useHolidayStatus(sendSpans.flatMap((s) => [s.startDate, s.endDate]));
  const holidays = holidayStatus.holidays;
  // 근무일 기준 규정은 공휴일을 빼고 세므로, 공휴일을 받기 전(또는 받지 못했을 때) 등록하면 공휴일을 근무일로 세어
  // "등록 일수 확인"이 빠질 수 있다. 그동안은 등록 단추를 막는다. 달력일 기준·반일 규정·규정 없는 종류는 공휴일과 관계없다
  const countsHolidays =
    !!selectedRule && !halfDayRule && selectedRule.dayBasis !== "CALENDAR_DAYS" && sendSpans.length > 0;
  const holidayHint =
    !countsHolidays || holidayStatus.ready
      ? null
      : holidayStatus.failed
        ? "공휴일 정보를 불러오지 못해 등록 일수를 셀 수 없습니다. 잠시 뒤 다시 시도하세요."
        : "공휴일 정보를 불러오는 중입니다.";

  useEffect(() => {
    setSpecialRuleId("");
    setHours("");
    setStartTime("");
  }, [typeId]);
  useEffect(() => {
    setHalfDayPart("");
  }, [typeId, specialRuleId]);

  const register = useMutation({
    mutationFn: (limitAcknowledged: boolean) =>
      leaveApi.registerMany({
        employeeId: employee!.id,
        leaveTypeId: Number(typeId),
        spans: sendSpans,
        reason: reason.trim() || undefined,
        hours: isHourly ? Number(hours) : undefined,
        specialRuleId: needsRule ? Number(specialRuleId) : undefined,
        halfDayPart: halfDayRule && halfDayPart ? halfDayPart : undefined,
        limitAcknowledged: limitAcknowledged || undefined,
        startTime: isHourly && startTime ? startTime : undefined,
      }),
    onSuccess: (created) => {
      toast({
        title: created.length > 1
          ? `휴가 ${created.length}건을 등록했습니다. 바로 승인 상태입니다.`
          : "휴가를 등록했습니다. 바로 승인 상태입니다.",
        variant: "success",
      });
      invalidateLeaveData(qc);
      onDone();
    },
    onError: async (e) => {
      // 경조사·공가 규정의 연간 사용 횟수(예: 생일 반차 연 1회)를 넘거나 잔여 연차가 모자라면(당겨쓰기 상한 초과·당겨쓰기 꺼짐 포함)
      // 막지 않고 경고를 확인받아 다시 보낸다.
      // 어느 쪽인지(둘 다일 수도)는 서버 안내 문장에 들어 있다
      if (extractErrorCode(e) === "LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED") {
        const ok = await confirm({
          title: "확인이 필요한 등록입니다",
          description: `${extractErrorMessage(e)}
그래도 등록할까요?`,
          confirmText: "그래도 등록",
          destructive: true,
        });
        if (ok) register.mutate(true);
        return;
      }
      toast({ title: extractErrorMessage(e), variant: "destructive" });
    },
  });

  const canSubmit =
    !!employee &&
    !!selectedType &&
    sendSpans.length > 0 &&
    (!isHourly || (!!hours && !!startTime)) &&
    (!needsRule || !!specialRuleId) &&
    (!halfDayRule || !!halfDayPart) &&
    !holidayHint &&
    !register.isPending;

  // 확인 창 순서: ① 규정보다 적게 고르면 "등록 일수 확인"(직원 신청 창과 같은 문구) → ② "휴가를 직접 등록할까요?" 요약 →
  // ③ 서버가 연간 횟수·잔여 초과 확인을 요구할 때만 "확인이 필요한 등록입니다". 앞 창에서 돌아가면 뒤 창은 뜨지 않는다
  const submit = async () => {
    if (!employee || !selectedType || holidayHint) return;
    // 등록 창에는 서버 미리보기가 없어 고른 묶음으로 센다(근무일 기준은 주말·공휴일 제외, 달력일 기준은 모두)
    const requested = shortOfRule(
      selectedRule,
      halfDayRule,
      spanDays(sendSpans, selectedRule?.dayBasis === "CALENDAR_DAYS", holidays),
    );
    if (selectedRule && requested != null) {
      if (!(await confirm(shortOfRuleConfirm(selectedRule, requested, "등록")))) return;
    }
    const period = formatSpans(sendSpans) + (sendSpans.length > 1 ? ` (${sendSpans.length}건)` : "");
    const rule = needsRule ? specialRules.find((r) => String(r.id) === specialRuleId)?.name : null;
    const ok = await confirm({
      title: "휴가를 직접 등록할까요?",
      description:
        `${employee.name} · ${selectedType.name}${rule ? ` (${rule})` : ""} ${period}` +
        (isHourly ? ` ${startTime}부터 ${hours}시간` : "") +
        (halfDayRule && halfDayPart ? ` ${HALF_DAY_LABEL[halfDayPart]} 반차` : "") +
        "\n결재 없이 바로 승인되고, 본인과 담당 팀장에게 알림이 갑니다.",
      confirmText: "등록",
    });
    if (ok) register.mutate(false);
  };

  return {
    employee,
    setEmployee,
    keyword,
    setKeyword,
    search,
    setSearch,
    searching,
    candidates,
    usableTypes,
    typeId,
    setTypeId,
    needsRule,
    specialRules,
    specialRuleId,
    setSpecialRuleId,
    selectedRule,
    halfDayRule,
    halfDayPart,
    setHalfDayPart,
    isPartial,
    isHourly,
    sendSpans,
    hours,
    setHours,
    startTime,
    setStartTime,
    reason,
    setReason,
    canSubmit,
    holidayHint,
    pending: register.isPending,
    submit,
  };
}

export type LeaveRegisterFormState = ReturnType<typeof useLeaveRegisterForm>;

/** 직원·종류·규정·시간·사유 입력. 기간 칸은 dates 로 받아 종류 아래에 둔다 */
export function LeaveRegisterFields({ form, dates }: { form: LeaveRegisterFormState; dates: React.ReactNode }) {
  const {
    employee,
    setEmployee,
    keyword,
    setKeyword,
    search,
    setSearch,
    searching,
    candidates,
    usableTypes,
    typeId,
    setTypeId,
    needsRule,
    specialRules,
    specialRuleId,
    setSpecialRuleId,
    halfDayRule,
    halfDayPart,
    setHalfDayPart,
    isHourly,
    hours,
    setHours,
    startTime,
    setStartTime,
    reason,
    setReason,
    holidayHint,
  } = form;
  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <Label htmlFor={employee ? undefined : "leave-register-employee"}>직원</Label>
        {employee ? (
          <div className="flex items-center justify-between rounded-md border px-3 py-2 text-sm">
            <span>
              <span className="font-medium">{employee.name}</span>
              <span className="ml-2 text-xs text-muted-foreground">
                {employee.departmentName ?? "부서 없음"} · {employee.email}
              </span>
            </span>
            <Button
              size="sm"
              variant="ghost"
              aria-label="직원 다시 고르기"
              onClick={() => {
                setEmployee(null);
                setKeyword("");
                setSearch("");
              }}
            >
              <X className="h-4 w-4" />
            </Button>
          </div>
        ) : (
          <div className="space-y-1">
            <div className="relative">
              <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                id="leave-register-employee"
                className="pl-9"
                value={keyword}
                onChange={(e) => setKeyword(e.target.value)}
                maxLength={100}
                placeholder="이름 또는 이메일로 검색"
                autoFocus
              />
            </div>
            <ul className="max-h-48 divide-y overflow-y-auto rounded-md border">
              {searching && candidates.length === 0 ? (
                <li className="flex justify-center py-3">
                  <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" />
                </li>
              ) : candidates.length === 0 ? (
                <li className="px-3 py-2 text-sm text-muted-foreground">
                  {search ? "검색 결과가 없습니다." : "등록할 수 있는 직원이 없습니다."}
                </li>
              ) : (
                candidates.map((e) => (
                  <li key={e.id}>
                    <button
                      type="button"
                      className="w-full px-3 py-2 text-left text-sm hover:bg-accent"
                      onClick={() => setEmployee(e)}
                    >
                      <span className="font-medium">{e.name}</span>
                      <span className="ml-2 text-xs text-muted-foreground">
                        {e.departmentName ?? "부서 없음"} · {e.email}
                      </span>
                    </button>
                  </li>
                ))
              )}
            </ul>
          </div>
        )}
      </div>

      <div className="space-y-2">
        <Label htmlFor="leave-register-type">휴가 종류</Label>
        <Select value={typeId} onValueChange={setTypeId}>
          <SelectTrigger id="leave-register-type">
            <SelectValue placeholder="종류 선택" />
          </SelectTrigger>
          <SelectContent>
            {usableTypes.map((t) => (
              <SelectItem key={t.id} value={String(t.id)}>
                {t.name} ({formatDays(t.deductDays)}일 차감)
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
      </div>

      {needsRule && (
        <div className="space-y-2">
          <Label htmlFor="leave-register-rule">사유(규정)</Label>
          <Select value={specialRuleId} onValueChange={setSpecialRuleId}>
            <SelectTrigger id="leave-register-rule">
              <SelectValue placeholder="규정 선택" />
            </SelectTrigger>
            <SelectContent>
              {specialRules.map((r) => (
                // 마우스를 올리면 일수 기준(근무일·달력일)이 보인다(신청 창과 같음)
                <SelectItem key={r.id} value={String(r.id)} title={DAY_BASIS_LABEL[r.dayBasis]}>
                  {r.name} ({r.dayBasis === "CALENDAR_DAYS" ? "달력일 " : ""}최대 {formatDays(r.days)}일)
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
      )}
      {halfDayRule && <HalfDayPartSelect value={halfDayPart} onChange={setHalfDayPart} />}

      {dates}

      {isHourly && (
        <div className="space-y-2">
          <Label htmlFor="leave-register-hours">시간</Label>
          <Select value={hours} onValueChange={setHours}>
            <SelectTrigger id="leave-register-hours">
              <SelectValue placeholder="시간 선택 (1~3시간)" />
            </SelectTrigger>
            <SelectContent>
              {[1, 2, 3].map((h) => (
                <SelectItem key={h} value={String(h)}>
                  {h}시간
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
      )}
      {isHourly && (
        <div className="space-y-2">
          <Label htmlFor="leave-register-start-time">시작 시각</Label>
          <TimeSelect id="leave-register-start-time" value={startTime} onChange={setStartTime} label="시작 시각" />
          <p className="text-xs text-muted-foreground">
            같은 날 반차와 시각이 겹치면 등록할 수 없습니다(오전 반차 = 12시 전, 오후 반차 = 12시부터).
          </p>
        </div>
      )}

      <div className="space-y-2">
        <Label htmlFor="leave-register-reason">사유 (선택)</Label>
        <Input
          id="leave-register-reason"
          value={reason}
          maxLength={REASON_MAX}
          onChange={(e) => setReason(e.target.value)}
          placeholder="예: 구두 신청분 사후 등록"
        />
      </div>
      {holidayHint && (
        <p className="text-xs text-muted-foreground" role="status">
          {holidayHint}
        </p>
      )}
    </div>
  );
}

/**
 * 인사관리자·시스템 관리자의 휴가 직접 등록: 다른 직원의 휴가를 바로 승인 상태로 등록한다.
 * 지난 날짜도 가능하지만 근무일만 고르고, 블랙아웃·사전 신청 기한은 적용하지 않는다(서버 검사).
 * 날짜는 일정만 보이는 달력에서 누를 때마다 넣고 뺀다. 떨어진 날짜는 나눠서 여러 건으로 등록한다.
 * 캘린더 화면에서는 날짜를 눌러 등록하는 패널을 쓴다.
 */
export default function LeaveRegisterDialog({ onClose }: { onClose: () => void }) {
  const [spans, setSpans] = useState<DateSpan[]>([]);
  const [dates, setDates] = useState<string[]>([]);
  const [picking, setPicking] = useState(false);
  const form = useLeaveRegisterForm({
    spans,
    onDone: onClose,
    onAutoDates: (picked, pickedSpans) => {
      setDates(picked);
      setSpans(pickedSpans);
    },
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>휴가 직접 등록</DialogTitle>
          <DialogDescription>
            다른 직원의 휴가를 바로 승인 상태로 등록합니다. 지난 날짜도 등록할 수 있고, 근무일만 고를 수 있습니다.
          </DialogDescription>
        </DialogHeader>

        <LeaveRegisterFields
          form={form}
          dates={
            <div className="space-y-2">
              <Label>날짜</Label>
              <div className="flex items-center gap-2">
                <p className="flex-1 text-sm font-medium">
                  {form.sendSpans.length > 0 ? formatSpans(form.sendSpans) : "고른 날짜 없음"}
                </p>
                <Button type="button" size="sm" variant="outline" onClick={() => setPicking(true)}>
                  <CalendarRange className="h-4 w-4" /> 달력에서 고르기
                </Button>
              </div>
              {form.sendSpans.length > 1 && (
                <p className="text-xs text-primary">떨어진 날짜는 나눠서 {form.sendSpans.length}건으로 등록합니다.</p>
              )}
            </div>
          }
        />

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button onClick={form.submit} disabled={!form.canSubmit}>
            {form.pending && <Loader2 className="h-4 w-4 animate-spin" />}
            {form.sendSpans.length > 1 ? `${form.sendSpans.length}건 등록` : "등록"}
          </Button>
        </DialogFooter>
      </DialogContent>
      {picking && (
        <DateRangePickerDialog
          title="등록할 날짜 선택"
          initialDates={form.isPartial ? dates.slice(0, 1) : dates}
          single={form.isPartial}
          workdayOnly
          bridge="workday"
          employee={form.employee}
          autoFill={ruleAutoFill(form.selectedRule)}
          onPick={(picked, pickedSpans) => {
            setDates(picked);
            setSpans(pickedSpans);
            setPicking(false);
          }}
          onClose={() => setPicking(false)}
        />
      )}
    </Dialog>
  );
}
