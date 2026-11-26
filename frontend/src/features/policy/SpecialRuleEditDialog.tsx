import { useState } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { policyRulesApi, type SpecialRule } from "@/api/policy";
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
import { DAY_BASIS_LABEL, type SpecialRuleDayBasis } from "@/types";
import DayBasisSelect from "./DayBasisSelect";

/**
 * 경조사·공가 규정 추가·수정 창: 사유·일수·일수 기준·연간 사용 횟수.
 * 추가는 카드의 "추가" 버튼으로 연다(입력에만 집중하게 창으로, 2026-10-26 사용자 요청).
 * 수정은 연결된 휴가 종류와 정렬 순서를 그대로 둔다.
 */
export default function SpecialRuleEditDialog({
  rule,
  create,
  onClose,
}: {
  /** 고칠 규정. 없으면 추가 창 */
  rule?: SpecialRule;
  /** 추가할 휴가 종류 */
  create?: { typeCode: string; typeName: string };
  onClose: () => void;
}) {
  const { toast } = useToast();
  const qc = useQueryClient();
  const typeCode = rule?.leaveTypeCode ?? create?.typeCode ?? null;
  const [name, setName] = useState(rule?.name ?? "");
  const [days, setDays] = useState(rule?.days ?? 1);
  const [limit, setLimit] = useState(rule?.annualLimit != null ? String(rule.annualLimit) : "");
  // 추가할 때 기본은 근무일 기준(기존 규정과 같음)
  const [dayBasis, setDayBasis] = useState<SpecialRuleDayBasis>(rule?.dayBasis ?? "WORKDAYS");

  const limitValue = limit.trim() === "" ? null : Number(limit);
  const limitInvalid = limitValue != null && (!Number.isInteger(limitValue) || limitValue < 1);

  const save = useMutation({
    mutationFn: () => {
      const body = { name: name.trim(), days, leaveTypeCode: typeCode, annualLimit: limitValue, dayBasis };
      return rule
        ? policyRulesApi.updateSpecial(rule.id, { ...body, sortOrder: rule.sortOrder })
        : policyRulesApi.createSpecial({ ...body, sortOrder: 0 });
    },
    onSuccess: () => {
      toast({ title: rule ? "규정을 고쳤습니다." : "규정을 추가했습니다.", variant: "success" });
      // 신청 창의 규정 목록은 휴가 종류에 붙어 온다: 함께 새로 받아야 지운·바뀐 규정을 고르지 않는다(오류 분석 L7)
      qc.invalidateQueries({ queryKey: ["specialRules"] });
      qc.invalidateQueries({ queryKey: ["leaveTypes"] });
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-sm">
        <DialogHeader>
          <DialogTitle>{rule ? "규정 수정" : `${create?.typeName ?? ""} 규정 추가`}</DialogTitle>
          <DialogDescription>
            {rule
              ? "이미 신청된 휴가에는 영향이 가지 않고, 정책을 변경한 이후 시점부터 반영됩니다."
              : "신청할 때 규정 하나를 골라야 하고, 규정 일수까지 쓸 수 있습니다(연차에서 빼지 않음)."}
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            {/* 경조사는 "사유/관계", 공가 등은 "사유" */}
            <Label htmlFor="rule-edit-name">{typeCode === "CONDOLENCE" ? "사유/관계" : "사유"}</Label>
            <Input
              id="rule-edit-name"
              value={name}
              maxLength={60}
              autoFocus={!rule}
              onChange={(e) => setName(e.target.value)}
              placeholder={typeCode === "CONDOLENCE" ? "예: 본인 결혼" : typeCode === "OFFICIAL" ? "예: 예비군" : "예: 사유"}
            />
          </div>
          <div className="space-y-2">
            <Label htmlFor="rule-edit-days">일수</Label>
            <Input id="rule-edit-days" type="number" step="0.5" className="w-28" value={days} onChange={(e) => setDays(Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="rule-edit-basis">일수 기준</Label>
            <DayBasisSelect id="rule-edit-basis" className="w-60" value={dayBasis} onChange={setDayBasis} />
            <p className="text-xs text-muted-foreground">
              {DAY_BASIS_LABEL[dayBasis]}으로 신청 기간의 일수를 세어 규정 일수까지 쓸 수 있습니다. 예: 목~월은 근무일 3일, 달력일
              5일입니다.
            </p>
          </div>
          <div className="space-y-2">
            <Label htmlFor="rule-edit-limit">연간 사용 횟수</Label>
            <Input
              id="rule-edit-limit"
              type="number"
              min={1}
              className="w-28"
              value={limit}
              placeholder="제한 없음"
              onChange={(e) => setLimit(e.target.value)}
            />
            <p className="text-xs text-muted-foreground">
              1년(1~12월, 휴가 시작일 기준)에 쓸 수 있는 횟수입니다. 비우면 제한이 없습니다. 결재 대기·승인·취소 요청 중인
              신청을 셉니다.
            </p>
            {limitInvalid && <p className="text-xs text-destructive">1 이상의 정수로 입력해 주세요.</p>}
          </div>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button onClick={() => save.mutate()} disabled={!name.trim() || limitInvalid || save.isPending}>
            {rule ? "저장" : "추가"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
