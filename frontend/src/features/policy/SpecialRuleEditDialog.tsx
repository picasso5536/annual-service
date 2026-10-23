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

/** 경조사·공가 규정 수정: 사유·일수·일수 기준·연간 사용 횟수. 연결된 휴가 종류와 정렬 순서는 그대로 둔다. */
export default function SpecialRuleEditDialog({ rule, onClose }: { rule: SpecialRule; onClose: () => void }) {
  const { toast } = useToast();
  const qc = useQueryClient();
  const [name, setName] = useState(rule.name);
  const [days, setDays] = useState(rule.days);
  const [limit, setLimit] = useState(rule.annualLimit != null ? String(rule.annualLimit) : "");
  const [dayBasis, setDayBasis] = useState<SpecialRuleDayBasis>(rule.dayBasis);

  const limitValue = limit.trim() === "" ? null : Number(limit);
  const limitInvalid = limitValue != null && (!Number.isInteger(limitValue) || limitValue < 1);

  const save = useMutation({
    mutationFn: () =>
      policyRulesApi.updateSpecial(rule.id, {
        name: name.trim(),
        days,
        leaveTypeCode: rule.leaveTypeCode,
        sortOrder: rule.sortOrder,
        annualLimit: limitValue,
        dayBasis,
      }),
    onSuccess: () => {
      toast({ title: "규정을 고쳤습니다.", variant: "success" });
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
          <DialogTitle>규정 수정</DialogTitle>
          <DialogDescription>이미 신청된 휴가에는 영향이 없고, 앞으로의 신청부터 적용됩니다.</DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            {/* 카드와 같게: 경조사는 "사유/관계", 공가 등은 "사유" */}
            <Label htmlFor="rule-edit-name">{rule.leaveTypeCode === "CONDOLENCE" ? "사유/관계" : "사유"}</Label>
            <Input id="rule-edit-name" value={name} onChange={(e) => setName(e.target.value)} />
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
            저장
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
