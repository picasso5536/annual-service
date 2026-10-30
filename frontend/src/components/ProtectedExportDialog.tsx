import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Download, LockKeyhole } from "lucide-react";
import { employeeApi } from "@/api/employees";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import { useAuthStore } from "@/store/auth";
import type { ProtectedDownloadResult, ProtectedExportBody } from "@/types";

/** 사유 최대 글자 수(서버 ProtectedExportService.MAX_REASON) */
export const MAX_EXPORT_REASON = 200;

const TEXTAREA_CLASS =
  "flex w-full resize-none rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background " +
  "placeholder:text-muted-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring";

/**
 * 비밀번호를 건 엑셀 내려받기 창(2026-10-30): 연차현황표와 사용자 엑셀이 함께 쓴다.
 * 사유를 꼭 적고, 내 메일 주소가 없으면(관리 전용 계정) 비밀번호를 받을 재직자를 고른다. 파일은 내려받을 때마다 새 비밀번호로 잠기고
 * 비밀번호는 메일로만 간다. 메일이 실패하면 서버가 파일을 주지 않으므로 창을 닫지 않고 안내를 띄운다.
 */
export default function ProtectedExportDialog({
  open,
  onOpenChange,
  title,
  summary,
  onDownload,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  /** 예: "연차현황표 엑셀 내려받기" */
  title: string;
  /** 무엇을 내려받는지 한 줄(예: "2026년 · 사용자 12명") */
  summary?: string;
  onDownload: (body: ProtectedExportBody) => Promise<ProtectedDownloadResult>;
}) {
  const { toast } = useToast();
  const hasMail = useAuthStore((s) => s.user?.hasMailAddress ?? true);
  const [reason, setReason] = useState("");
  const [recipientId, setRecipientId] = useState("");
  const [pending, setPending] = useState(false);

  // 내 메일 주소가 없을 때만 받는 사람 후보(재직 중이고 메일 주소가 있는 사람, 관리 전용 계정 제외)를 받는다
  const { data: page } = useQuery({
    queryKey: ["employees", "export-password-recipients"],
    queryFn: () => employeeApi.search({ status: "ACTIVE", size: 1000 }),
    enabled: open && !hasMail,
  });
  const candidates = useMemo(
    () =>
      (page?.content ?? [])
        .filter((e) => !e.systemAccount && e.status === "ACTIVE" && e.email.includes("@"))
        .sort((a, b) => a.name.localeCompare(b.name, "ko")),
    [page],
  );

  const trimmed = reason.trim();
  const ready = trimmed.length > 0 && (hasMail || recipientId !== "") && !pending;

  const close = (next: boolean) => {
    if (pending) return;
    if (!next) {
      setReason("");
      setRecipientId("");
    }
    onOpenChange(next);
  };

  const submit = async () => {
    setPending(true);
    try {
      const result = await onDownload({
        reason: trimmed,
        passwordRecipientId: hasMail ? null : Number(recipientId),
      });
      toast({
        title: result.mailTo
          ? `비밀번호를 ${result.mailTo} 메일로 보냈습니다.`
          : "비밀번호를 메일로 보냈습니다.",
        description: "파일을 열 때 메일에 적힌 비밀번호를 입력하세요.",
        variant: "success",
      });
      setReason("");
      setRecipientId("");
      onOpenChange(false);
    } catch (e) {
      toast({ title: (e as Error).message, variant: "destructive" });
    } finally {
      setPending(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <LockKeyhole className="h-5 w-5 text-primary" /> {title}
          </DialogTitle>
          <DialogDescription>
            파일에는 비밀번호가 걸립니다. 비밀번호는 내려받을 때마다 새로 만들어{" "}
            {hasMail ? "내 메일" : "아래에서 고른 사람의 메일"}로만 보내며, 메일을 보내지 못하면 파일도 내려받지 않습니다.
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          {summary && <p className="rounded-md bg-muted px-3 py-2 text-sm">{summary}</p>}
          <div className="space-y-2">
            <Label htmlFor="export-reason">내려받는 사유 (필수)</Label>
            <textarea
              id="export-reason"
              rows={3}
              maxLength={MAX_EXPORT_REASON}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="예: 연말 연차 사용 현황 보고"
              className={TEXTAREA_CLASS}
            />
            <p className="text-right text-xs text-muted-foreground">
              {reason.length} / {MAX_EXPORT_REASON}자 · 사유는 이벤트 로그에 남습니다.
            </p>
          </div>
          {!hasMail && (
            <div className="space-y-2">
              <Label htmlFor="export-recipient">비밀번호 받는 사람 (필수)</Label>
              <Select value={recipientId} onValueChange={setRecipientId}>
                <SelectTrigger id="export-recipient">
                  <SelectValue placeholder="재직 중인 사람을 고르세요" />
                </SelectTrigger>
                <SelectContent className="max-h-72">
                  {candidates.map((e) => (
                    <SelectItem key={e.id} value={String(e.id)}>
                      {e.name}
                      {e.departmentName ? ` · ${e.departmentName}` : ""}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              <p className="text-xs text-muted-foreground">
                이 계정에는 메일 주소가 없어, 고른 사람의 메일로 비밀번호를 보냅니다.
              </p>
            </div>
          )}
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={() => close(false)} disabled={pending}>
            취소
          </Button>
          <Button onClick={submit} disabled={!ready}>
            <Download className="h-4 w-4" /> {pending ? "내려받는 중…" : "내려받기"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
