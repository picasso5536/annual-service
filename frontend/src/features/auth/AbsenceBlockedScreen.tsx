import { CalendarOff } from "lucide-react";
import { Button } from "@/components/ui/button";

/** 서버 안내 "휴직 기간(2026-11-19 ~ 2026-12-19)에는 …"에서 기간만 꺼낸다. 형식이 다르면 null(그때는 안내를 그대로 보인다) */
function periodOf(message: string): string | null {
  return /휴직 기간\((\d{4}-\d{2}-\d{2} ~ \d{4}-\d{2}-\d{2})\)/.exec(message)?.[1] ?? null;
}

/**
 * 휴직 중이라 로그인·화면 사용이 막혔을 때의 전체 화면 안내. 접근 금지 화면(routes/ProtectedRoute)과 같은 모양이다
 * (2026-11-19 사용자 요청: 로그인 창 안의 빨간 글씨 대신 따로 된 화면).
 */
export default function AbsenceBlockedScreen({ message, onBack }: { message: string; onBack: () => void }) {
  const period = periodOf(message);
  return (
    <div className="flex min-h-dvh items-center justify-center p-4">
      <div role="alert" className="w-full max-w-sm space-y-3 rounded-lg border bg-card p-6 text-center shadow-sm">
        <CalendarOff className="mx-auto h-8 w-8 text-destructive" />
        <p className="font-medium">휴직 기간에는 이용할 수 없습니다</p>
        {period ? (
          <p className="text-sm text-muted-foreground">
            휴직 기간: {period}
            <br />
            인사관리자에게 문의하세요.
          </p>
        ) : (
          <p className="text-sm text-muted-foreground">{message}</p>
        )}
        <Button onClick={onBack}>로그인 화면으로</Button>
      </div>
    </div>
  );
}
