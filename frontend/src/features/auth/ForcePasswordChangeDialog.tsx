import { LogOut } from "lucide-react";
import { useNavigate } from "react-router-dom";
import { useAuthStore } from "@/store/auth";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { useToast } from "@/components/ui/toast";
import { authApi } from "@/api/auth";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";
import { ChangePasswordForm } from "./ChangePasswordForm";
import { InitialAccountForm } from "./InitialAccountForm";
import { replaceSavedInitialLoginId } from "./savedLoginId";

/** 처음 관리 계정의 아이디·비밀번호를 바꾼 뒤 로그인 화면에 보여 줄 안내 */
const INITIAL_ACCOUNT_CHANGED_NOTICE = "아이디와 비밀번호를 변경했습니다. 새 아이디로 다시 로그인하세요.";

/**
 * 비밀번호 변경이 필요한 사용자(임시 비밀번호·기존 계정 이관)에게 띄우는 창.
 * 닫기 버튼·ESC·바깥 클릭으로 닫을 수 없다. 서버도 변경 전 다른 API 를 403 으로 막으므로
 * 이 창을 개발자도구로 지워도 기능을 쓸 수 없다. 나갈 수 있는 방법은 로그아웃뿐.
 * 처음 설치한 관리 계정(아이디 admin, loginIdChangeRequired)이면 같은 창에 "새 아이디" 칸을 더한 폼을 보여 주고,
 * 바꾸면 서버가 모든 로그인을 끝내므로 로그인 화면으로 간다(2026-11-12).
 */
export default function ForcePasswordChangeDialog() {
  const { user, loadMe, logout } = useAuthStore();
  const navigate = useNavigate();
  const { toast } = useToast();
  const initialAccount = !!user?.loginIdChangeRequired;

  const onChanged = async () => {
    toast({ title: "비밀번호가 변경되었습니다.", variant: "success" });
    await loadMe(); // passwordChangeRequired=false 로 갱신 → 창 닫힘
  };

  const onInitialAccountChanged = async (newLoginId: string) => {
    // 이 브라우저가 처음 아이디(admin)를 기억하고 있으면 새 아이디로 바꿔 둔다
    replaceSavedInitialLoginId(newLoginId);
    useUnsavedChangesStore.getState().discardAll();
    // 서버가 세션을 이미 끝냈다: 로그아웃 요청 없이 화면만 로그인 상태를 지운다
    useAuthStore.setState({ user: null, signedOutNotice: INITIAL_ACCOUNT_CHANGED_NOTICE });
    await authApi.csrf().catch(() => undefined);
    navigate("/login", { replace: true });
  };

  const onLogout = async () => {
    await logout().catch(() => undefined);
    navigate("/login", { replace: true });
  };

  return (
    <Dialog open onOpenChange={() => undefined}>
      <DialogContent
        hideClose
        className="max-w-sm"
        onEscapeKeyDown={(e) => e.preventDefault()}
        onPointerDownOutside={(e) => e.preventDefault()}
        onInteractOutside={(e) => e.preventDefault()}
      >
        <DialogHeader>
          <DialogTitle>비밀번호를 변경하세요</DialogTitle>
          {/* 이 창을 띄우는 표시는 직원 생성·임시 비밀번호 발급·첫 관리 계정에서만 켜진다(2026-11-27 UI 테스트 S04-16).
              첫 관리 계정은 새 아이디 칸도 있어 아이디도 함께 말한다 */}
          <DialogDescription>
            {initialAccount
              ? "임시 비밀번호로 로그인하셨습니다. 아이디와 비밀번호를 변경해 주세요."
              : "임시 비밀번호로 로그인하셨습니다. 비밀번호를 변경해 주세요."}
          </DialogDescription>
        </DialogHeader>
        {initialAccount ? (
          <InitialAccountForm
            currentLabel="현재(임시) 비밀번호"
            submitLabel="변경하고 다시 로그인"
            onChanged={onInitialAccountChanged}
          />
        ) : (
          <ChangePasswordForm
            currentLabel="현재(임시) 비밀번호"
            submitLabel="변경하고 계속하기"
            onChanged={onChanged}
          />
        )}
        <Button variant="ghost" className="w-full" onClick={onLogout}>
          <LogOut className="h-4 w-4" />
          로그아웃
        </Button>
      </DialogContent>
    </Dialog>
  );
}
