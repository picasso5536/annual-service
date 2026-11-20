import { useQuery } from "@tanstack/react-query";
import { useSearchParams } from "react-router-dom";
import { ChevronRight } from "lucide-react";
import { automationApi, type AutomationJob, type AutomationJobState } from "@/api/policy";
import QueryError from "@/components/QueryError";
import { formatDateTime } from "@/lib/dateFormat";
import { cn } from "@/lib/utils";
import { Badge } from "@/components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

/**
 * 자동 작업 줄을 누르면 그 작업을 설정·확인하는 정책 탭으로(2026-10-21 사용자 요청). 연차 부여는 연차 정책 탭,
 * 연차 촉진 자동 발송은 촉진 · 미사용 탭의 자동 설정 칸(sub)
 */
const JOB_TAB: Record<string, { tab: string; sub?: string; label: string }> = {
  "holiday-sync": { tab: "holidays", label: "공휴일" },
  "leave-grant": { tab: "policy", label: "연차 정책" },
  "promotion-auto": { tab: "promotion", sub: "auto", label: "촉진 · 미사용 › 자동 설정" },
  "backup-auto": { tab: "backup", label: "백업" },
};

const STATE_LABEL: Record<AutomationJobState, { text: string; variant: "secondary" | "success" | "outline" | "warning" }> = {
  ALWAYS: { text: "항상 실행", variant: "secondary" },
  ON: { text: "켜짐", variant: "success" },
  OFF: { text: "꺼짐", variant: "outline" },
  NOT_CONFIGURED: { text: "설정 없음", variant: "warning" },
};

/** 일이 생길 때(스케줄러가 아니라 처리하는 순간) 자동으로 가는 메일·알림 */
// 메일이 나가는 모든 상황(2026-11-20 사용자 요청: 한 줄씩, 빠짐없이). 코드: LeaveMessenger·AbsenceMessenger·AwardMessenger·
// LeavePromotionService·AnnouncementMessenger·AccountMailService·ExportPasswordMailService·BackupMessenger.
// 시스템 관리자에게는 어떤 메일도 가지 않는다(SystemAdminRecipientFilter, 카드 설명에 적음)
const EVENT_MAILS: { when: string; to: string }[] = [
  { when: "휴가 신청·결재·취소", to: "신청자, 결재자, 담당 팀장, 휴가 메일 참조 대상" },
  { when: "휴직 신청·결재·변경·취소", to: "신청자, 결재자, 휴가 메일 참조 대상(고른 사람만)" },
  { when: "일반 포상 신청·결재·지급·회수", to: "신청자, 인사관리자(신청 때)" },
  { when: "연차 촉진 안내(자동·수동 발송)", to: "남은 연차가 있는 대상 직원" },
  { when: "연차 사용 금지 기간 추가·변경·삭제", to: "재직자 전원(처리한 본인·휴직자 제외)" },
  { when: "일정 저장·삭제 때 '메일 발송' 선택", to: "그 창에서 고른 사람" },
  { when: "계정 생성, 비밀번호 찾기", to: "본인" },
  { when: "엑셀 내려받기", to: "내려받은 사람(파일 비밀번호)" },
  { when: "자동 백업 실패", to: "인사관리자" },
  { when: "데이터 복원", to: "인사관리자, 재직자 전원" },
];

/**
 * 정책 → 자동화: 자동 작업(스케줄러) 목록과 마지막 실행 결과, 일이 생길 때 자동으로 가는 메일 안내.
 * 연차 촉진 자동 발송 설정은 촉진 · 미사용 탭의 자동 설정으로 옮겼다(2026-11-06).
 */
export default function AutomationTab() {
  const { data, isLoading, error, refetch } = useQuery({ queryKey: ["automation"], queryFn: automationApi.get });

  if (error && !data) return <QueryError error={error} onRetry={() => void refetch()} />;
  if (isLoading || !data) return <p className="text-sm text-muted-foreground">불러오는 중…</p>;

  return (
    <div className="space-y-6">
      <JobList jobs={data.jobs} />
      <EventMails />
    </div>
  );
}

function JobList({ jobs }: { jobs: AutomationJob[] }) {
  const [, setParams] = useSearchParams();
  const open = (key: string) => {
    const target = JOB_TAB[key];
    if (!target) return;
    setParams(target.tab === "policy" ? {} : { tab: target.tab, ...(target.sub ? { sub: target.sub } : {}) });
    window.scrollTo({ top: 0 });
  };
  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">자동 작업 목록</CardTitle>
        <p className="text-sm text-muted-foreground">
          서버가 정해진 시각에 스스로 실행하는 작업과 마지막 실행 결과입니다. 줄을 누르면 그 작업의 탭으로 이동합니다.
        </p>
      </CardHeader>
      <CardContent className="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>작업</TableHead>
              <TableHead className="w-[110px]">실행 시각</TableHead>
              <TableHead className="w-[100px]">상태</TableHead>
              <TableHead className="w-[320px]">마지막 실행</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {jobs.map((j) => (
              <TableRow
                key={j.key}
                className={cn(JOB_TAB[j.key] && "cursor-pointer")}
                title={JOB_TAB[j.key] ? `${JOB_TAB[j.key].label} 탭으로 이동` : undefined}
                tabIndex={JOB_TAB[j.key] ? 0 : undefined}
                onClick={() => open(j.key)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") open(j.key);
                }}
              >
                <TableCell>
                  <p className="flex items-center gap-1 font-medium">
                    {j.name}
                    {JOB_TAB[j.key] && <ChevronRight className="h-4 w-4 text-muted-foreground" />}
                  </p>
                  {/* 작업 설명(j.description)은 보이지 않는다: 줄을 눌러 들어가는 탭에 같은 내용이 있다(2026-11-20 사용자 요청) */}
                </TableCell>
                <TableCell className="whitespace-nowrap">{j.schedule}</TableCell>
                <TableCell>
                  <Badge variant={STATE_LABEL[j.state].variant}>{STATE_LABEL[j.state].text}</Badge>
                </TableCell>
                <TableCell className="text-sm">
                  {/* 마지막 실행은 시각과 결과만(실행 메시지 j.lastMessage 는 보이지 않는다, 2026-11-20 사용자 요청) */}
                  {j.lastStartedAt ? (
                    <p className="flex items-center gap-2 whitespace-nowrap">
                      <span className="text-muted-foreground">{formatDateTime(j.lastStartedAt)}</span>
                      <LastResult job={j} />
                    </p>
                  ) : (
                    <span className="text-muted-foreground">아직 실행 기록이 없습니다.</span>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  );
}

function LastResult({ job }: { job: AutomationJob }) {
  if (job.lastFinishedAt == null) return <Badge variant="warning">실행 중</Badge>;
  if (job.lastSuccess === true) return <Badge variant="success">성공</Badge>;
  if (job.lastSuccess === false) return <Badge variant="destructive">실패</Badge>;
  return <Badge variant="outline">건너뜀</Badge>;
}

function EventMails() {
  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">메일이 발송되는 상황</CardTitle>
        <p className="text-sm text-muted-foreground">
          시스템이 메일을 보내는 경우는 아래가 전부입니다. 시스템 관리자에게는 메일이 가지 않습니다(앱 알림은 갑니다).
        </p>
      </CardHeader>
      <CardContent className="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>언제</TableHead>
              <TableHead>받는 사람</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {EVENT_MAILS.map((m) => (
              <TableRow key={m.when}>
                {/* 한 줄로(2026-11-20 사용자 요청). 좁은 화면은 표가 옆으로 밀린다 */}
                <TableCell className="whitespace-nowrap font-medium">{m.when}</TableCell>
                <TableCell className="whitespace-nowrap text-muted-foreground">{m.to}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  );
}
