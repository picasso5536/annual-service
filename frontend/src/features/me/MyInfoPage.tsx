import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { z } from "zod";
import { Loader2 } from "lucide-react";
import { useAuthStore } from "@/store/auth";
import { employeeApi } from "@/api/employees";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { ChangePasswordForm } from "@/features/auth/ChangePasswordForm";
import { Badge } from "@/components/ui/badge";
import { ROLE_LABEL, type Me } from "@/types";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { SETTINGS_TABS, sectionOf } from "@/lib/pageSections";
import { useServerForm } from "@/lib/useServerForm";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import MailCcCard from "./MailCcCard";

// 서버 검증과 동일: 이름 필수(100자), 직급 50자, 전화번호 30자
const profileSchema = z.object({
  name: z.string().trim().min(1, "이름을 입력하세요.").max(100, "이름은 100자 이하여야 합니다."),
  position: z.string().max(50, "직급은 50자 이하여야 합니다."),
  phone: z.string().max(30, "전화번호는 30자 이하여야 합니다."),
});
type ProfileValues = z.infer<typeof profileSchema>;


/** 입사일부터 오늘까지 근속 기간: "4년 3개월", 한 달이 안 되면 "1개월 미만" */
function tenure(hireDate: string, today = new Date()): string {
  const [y, m, d] = hireDate.split("-").map(Number);
  let months = (today.getFullYear() - y) * 12 + (today.getMonth() + 1 - m);
  if (today.getDate() < d) months -= 1;
  if (months < 1) return "1개월 미만";
  const years = Math.floor(months / 12);
  const rest = months % 12;
  return [years > 0 ? `${years}년` : "", rest > 0 ? `${rest}개월` : ""].filter(Boolean).join(" ");
}

/** 읽기 전용 기본 정보: 관리자가 정하는 항목(이메일·부서·권한·입사일)과 프로필 값을 한눈에 */
function BasicInfo({ user }: { user: Me }) {
  const rows: { label: string; value: React.ReactNode }[] = [
    { label: "이름", value: user.name },
    { label: "이메일", value: user.email },
    { label: "부서", value: user.departmentName ?? "부서 없음" },
    { label: "직급", value: user.position || "-" },
    {
      label: "권한",
      value: (
        <span className="flex flex-wrap gap-1">
          {/* 겸직이면 모두(예: 인사관리자, 팀장). 권한 줄이 없으면 사원 */}
          {(user.roles?.length ? user.roles : [user.role]).map((r) => (
            <Badge key={r} variant="secondary">
              {ROLE_LABEL[r]}
            </Badge>
          ))}
          {user.systemAccount && <Badge variant="outline">관리 전용 계정</Badge>}
        </span>
      ),
    },
    {
      label: "입사일",
      value: user.hireDate ? (
        <>
          {user.hireDate.replace(/-/g, ".")}
          <span className="ml-2 text-muted-foreground">근속 {tenure(user.hireDate)}</span>
        </>
      ) : "-",
    },
    { label: "전화번호", value: user.phone || "-" },
  ];
  return (
    <dl className="grid grid-cols-[6rem_1fr] gap-x-4 gap-y-3 text-sm">
      {rows.map((r) => (
        <div key={r.label} className="contents">
          <dt className="text-muted-foreground">{r.label}</dt>
          <dd>{r.value}</dd>
        </div>
      ))}
    </dl>
  );
}

/**
 * 개인 설정(/settings?tab=). 시스템 설정처럼 위쪽 탭으로 나눈다: 기본 정보(보기 + 프로필 수정) / 비밀번호 / 휴가 메일 참조.
 * 탭은 주소로 열 수 있고(상단 위치 표시 "개인 설정 > 비밀번호"), 한 번 연 탭은 숨기기만 해서 저장하지 않은 입력이 남는다.
 */
export default function MyInfoPage() {
  const user = useAuthStore((s) => s.user);
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(SETTINGS_TABS, params.get("tab")).value;
  const changeTab = (v: string) => setParams(v === SETTINGS_TABS[0].value ? {} : { tab: v }, { replace: true });
  // 한 번 연 탭은 다른 탭으로 옮겨도 숨기기만 하고 그대로 둔다(정책 화면과 같음): 저장하지 않은 입력이 사라지지 않게
  const [visited, setVisited] = useState<Set<string>>(() => new Set([tab]));
  if (!visited.has(tab)) setVisited(new Set(visited).add(tab));
  const panel = (value: string, className: string, content: React.ReactNode) =>
    visited.has(value) && (
      <TabsContent value={value} forceMount className={`${className} data-[state=inactive]:hidden`}>
        {content}
      </TabsContent>
    );

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold">개인 설정</h1>
        <p className="text-sm text-muted-foreground">{user?.email}</p>
      </div>
      <Tabs value={tab} onValueChange={changeTab}>
        <TabsList className="flex-wrap h-auto">
          {SETTINGS_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        {panel("profile", "max-w-2xl space-y-6", <ProfileTab />)}
        {panel("password", "max-w-2xl", <PasswordTab />)}
        {panel("mail-cc", "max-w-5xl", <MailCcCard />)}
      </Tabs>
    </div>
  );
}

const profileForm = (p: { name: string; position?: string | null; phone?: string | null }): ProfileValues => ({
  name: p.name,
  position: p.position ?? "",
  phone: p.phone ?? "",
});

/**
 * 기본 정보: 관리자가 정하는 항목(읽기 전용) + 직접 바꾸는 프로필(이름·직급·전화번호).
 * 프로필 입력은 useServerForm(바탕은 로그인 정보), 나갈 때 저장 확인은 useUnsavedChanges(다른 설정 화면과 같음).
 */
function ProfileTab() {
  const { user, loadMe } = useAuthStore();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { form, setForm, dirty, changedElsewhere, reload, reset } = useServerForm(user ? profileForm(user) : undefined);
  const [errors, setErrors] = useState<Partial<Record<keyof ProfileValues, string>>>({});
  const [saving, setSaving] = useState(false);

  /** 서버 검증과 같은 규칙으로 먼저 본다. 틀리면 칸 아래에 알리고 null */
  const validate = (values: ProfileValues): ProfileValues | null => {
    const parsed = profileSchema.safeParse(values);
    if (parsed.success) {
      setErrors({});
      return parsed.data;
    }
    const next: Partial<Record<keyof ProfileValues, string>> = {};
    for (const issue of parsed.error.issues) {
      const key = issue.path[0] as keyof ProfileValues;
      next[key] ??= issue.message;
    }
    setErrors(next);
    return null;
  };

  /** 저장에 성공하면 true(오류는 알림으로 보여 준다) */
  const store = async (values: ProfileValues) => {
    setSaving(true);
    try {
      const saved = await employeeApi.updateMyProfile({
        name: values.name,
        position: values.position || undefined,
        phone: values.phone || undefined,
      });
      reset(profileForm(saved), values);
      await loadMe();
      toast({ title: "프로필이 저장되었습니다.", variant: "success" });
      return true;
    } catch (err) {
      toast({ title: extractErrorMessage(err), variant: "destructive" });
      return false;
    } finally {
      setSaving(false);
    }
  };

  const saveProfile = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form) return;
    const values = validate(form);
    if (!values) return;
    const ok = await confirm({ title: "프로필을 저장할까요?", confirmText: "저장" });
    if (!ok) return;
    await store(values);
  };

  // 나갈 때 확인 창에서 "저장"을 고르면 저장 여부는 이미 답한 것이라 다시 묻지 않는다
  useUnsavedChanges("프로필", dirty, async () => {
    if (!form) return false;
    const values = validate(form);
    if (!values) {
      toast({ title: "프로필: 입력을 확인해 주세요.", variant: "destructive" });
      return false;
    }
    return store(values);
  });

  const field = (key: keyof ProfileValues) => ({
    id: key,
    value: form?.[key] ?? "",
    onChange: (e: React.ChangeEvent<HTMLInputElement>) => {
      const value = e.target.value;
      setForm((f) => (f ? { ...f, [key]: value } : f));
    },
  });

  return (
    <>
      {user && (
        <Card>
          <CardHeader>
            <CardTitle>기본 정보</CardTitle>
            <CardDescription>이메일·부서·권한·입사일은 관리자만 바꿀 수 있습니다. 틀린 곳이 있으면 인사관리자에게 알려 주세요.</CardDescription>
          </CardHeader>
          <CardContent>
            <BasicInfo user={user} />
          </CardContent>
        </Card>
      )}

      <Card>
        <CardHeader>
          <CardTitle>프로필 수정</CardTitle>
          <CardDescription>이름·직급·전화번호는 직접 바꿀 수 있습니다.</CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
          <form onSubmit={(e) => void saveProfile(e)} className="space-y-4" noValidate>
            <div className="space-y-2">
              <Label htmlFor="name">이름</Label>
              <Input {...field("name")} />
              {errors.name && <p className="text-sm text-destructive">{errors.name}</p>}
            </div>
            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <div className="space-y-2">
                <Label htmlFor="position">직급</Label>
                <Input {...field("position")} />
                {errors.position && <p className="text-sm text-destructive">{errors.position}</p>}
              </div>
              <div className="space-y-2">
                <Label htmlFor="phone">전화번호</Label>
                <Input {...field("phone")} />
                {errors.phone && <p className="text-sm text-destructive">{errors.phone}</p>}
              </div>
            </div>
            <Button type="submit" disabled={saving || !dirty}>
              {saving && <Loader2 className="h-4 w-4 animate-spin" />}
              저장
            </Button>
          </form>
        </CardContent>
      </Card>
    </>
  );
}

function PasswordTab() {
  const { toast } = useToast();
  return (
    <Card>
      <CardHeader>
        <CardTitle>비밀번호 변경</CardTitle>
        <CardDescription>변경하면 다른 기기에서의 로그인은 모두 종료됩니다.</CardDescription>
      </CardHeader>
      <CardContent>
        <ChangePasswordForm onChanged={() => toast({ title: "비밀번호가 변경되었습니다.", variant: "success" })} />
      </CardContent>
    </Card>
  );
}
