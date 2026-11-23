import { useState } from "react";
import { Link, useNavigate, useLocation } from "react-router-dom";
import { Clock, Loader2 } from "lucide-react";
import { LOGO_SRC } from "@/lib/brand";
import { useAuthStore } from "@/store/auth";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { ABSENCE_LOGIN_BLOCKED, extractErrorCode, extractErrorMessage, safeReturnPath } from "@/api/client";
import { readSavedLoginId, writeSavedLoginId } from "./savedLoginId";
import { readReturnPathOwner } from "@/lib/signedInUser";
import AbsenceBlockedScreen from "./AbsenceBlockedScreen";

/**
 * 로그인 화면. 휴직 중이라 막혔으면(로그인 거부·켜져 있던 화면·앱을 열 때 확인) 로그인 창 대신 휴직 안내 전체 화면을 보인다.
 * "로그인 화면으로"는 안내를 지우고 로그인 창을 새로 띄운다(입력값·비밀번호는 비우고 저장된 아이디만 다시 채움 → 같은 PC에서 다른 사람이 로그인).
 */
export default function LoginPage() {
  const absenceBlock = useAuthStore((s) => s.absenceBlock);
  if (absenceBlock) {
    return (
      <AbsenceBlockedScreen
        message={absenceBlock}
        onBack={() => useAuthStore.setState({ absenceBlock: null, signedOutNotice: null })}
      />
    );
  }
  return <LoginForm />;
}

function LoginForm() {
  const navigate = useNavigate();
  const location = useLocation();
  const login = useAuthStore((s) => s.login);
  /** 자동 로그아웃 등으로 로그인 화면에 온 이유 */
  const notice = useAuthStore((s) => s.signedOutNotice);
  const [savedId] = useState(readSavedLoginId);
  const [email, setEmail] = useState(savedId);
  const [password, setPassword] = useState("");
  const [saveId, setSaveId] = useState(savedId !== "");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // 돌아갈 화면: 앱 안 이동은 라우터 state, 세션이 끊겨 페이지를 새로 연 경우는 ?from=
  const from =
    safeReturnPath((location.state as { from?: string } | null)?.from) ??
    safeReturnPath(new URLSearchParams(location.search).get("from")) ??
    "/";

  const onSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setLoading(true);
    try {
      // 돌아갈 주소는 그 주소를 보던 사람이 다시 로그인할 때만 쓴다. 다른 사람이면 앞사람이 보던 화면·검색어가
      // 보이지 않게 첫 화면으로(Fable 점검 L5). 로그인하면 기록이 바뀌므로 먼저 읽어 둔다
      const owner = readReturnPathOwner();
      await login(email, password);
      writeSavedLoginId(saveId ? email.trim() : null);
      const me = useAuthStore.getState().user;
      navigate(owner == null || owner === me?.id ? from : "/", { replace: true });
    } catch (err) {
      if (extractErrorCode(err) === ABSENCE_LOGIN_BLOCKED) {
        // 휴직 중: 로그인 창 안 오류 대신 휴직 안내 전체 화면
        useAuthStore.setState({ absenceBlock: extractErrorMessage(err), signedOutNotice: null });
      } else {
        setError(extractErrorMessage(err, "로그인에 실패했습니다."));
      }
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="flex min-h-dvh items-center justify-center bg-gradient-to-br from-[#eef4fc] via-white to-slate-100 p-4">
      <Card className="w-full max-w-sm">
        <CardHeader className="space-y-3 text-center">
          {/* 회사 로고(파란 둥근 사각형이 그림에 들어 있어 바탕 상자를 따로 두지 않는다, 2026-10-28 사용자 요청) */}
          <img src={LOGO_SRC} alt="MLsoft" className="mx-auto block h-12 w-12" />
          <CardTitle className="text-xl">연차관리 시스템</CardTitle>
          <CardDescription>회사 이메일로 로그인하세요 (관리자는 아이디)</CardDescription>
        </CardHeader>
        <CardContent>
          {notice && (
            <p
              role="status"
              className="mb-4 flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-900"
            >
              <Clock className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
              {notice}
            </p>
          )}
          <form onSubmit={onSubmit} className="space-y-4">
            <div className="space-y-2">
              <Label htmlFor="email">이메일 또는 아이디</Label>
              <Input
                id="email"
                type="text"
                autoComplete="username"
                autoFocus={savedId === ""}
                placeholder="you@company.com"
                value={email}
                maxLength={255}
                onChange={(e) => setEmail(e.target.value)}
                required
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="password">비밀번호</Label>
              <Input
                id="password"
                type="password"
                autoComplete="current-password"
                autoFocus={savedId !== ""}
                placeholder="••••••••"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
              />
            </div>
            <div className="space-y-1">
              <label className="flex items-center gap-2 text-sm">
                <input
                  type="checkbox"
                  className="h-4 w-4 shrink-0 accent-primary"
                  checked={saveId}
                  onChange={(e) => setSaveId(e.target.checked)}
                  aria-describedby="save-id-note"
                />
                <span className="whitespace-nowrap">아이디 저장</span>
              </label>
              {/* 좁은 화면에서 첫 줄이 쪼개지지 않게 주의 문구는 아래 줄로(체크박스 폭만큼 들여쓰기) */}
              <p id="save-id-note" className="pl-6 text-xs text-muted-foreground">
                공용 PC에서는 체크하지 마세요.
              </p>
            </div>
            {error && <p className="text-sm text-destructive">{error}</p>}
            <Button type="submit" className="w-full" disabled={loading}>
              {loading && <Loader2 className="h-4 w-4 animate-spin" />}
              로그인
            </Button>
            <Link
              to="/forgot-password"
              className="block text-center text-sm text-muted-foreground hover:text-foreground"
            >
              비밀번호를 잊으셨나요?
            </Link>
          </form>
        </CardContent>
      </Card>
    </div>
  );
}
