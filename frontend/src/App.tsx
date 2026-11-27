import { useEffect } from "react";
import { Routes, Route, Navigate } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { licenseApi } from "@/api/license";
import LicenseBlocked from "@/features/license/LicenseBlocked";
import { useAuthStore } from "@/store/auth";
import { ProtectedRoute } from "@/routes/ProtectedRoute";
import AppLayout from "@/layouts/AppLayout";
import LoginPage from "@/features/auth/LoginPage";
import ForgotPasswordPage from "@/features/auth/ForgotPasswordPage";
import ResetPasswordPage from "@/features/auth/ResetPasswordPage";
import MyInfoPage from "@/features/me/MyInfoPage";
import DepartmentPage from "@/features/department/DepartmentPage";
import EmployeePage from "@/features/employee/EmployeePage";
import PolicyPage from "@/features/policy/PolicyPage";
import { LeavesPage } from "@/features/policy/ManagedSettingPages";
import { BLACKOUTS_PATH } from "@/lib/pageSections";
import MyLeavesPage from "@/features/leave/MyLeavesPage";
import ApprovalsPage from "@/features/leave/ApprovalsPage";
import TeamPage from "@/features/team/TeamPage";
import CalendarPage from "@/features/calendar/CalendarPage";
import DashboardPage from "@/features/dashboard/DashboardPage";
import ReportsPage from "@/features/report/ReportsPage";
import AwardsPage from "@/features/award/AwardsPage";
import AbsencesPage from "@/features/absence/AbsencesPage";
import AuditLogPage from "@/features/audit/AuditLogPage";
import MaintenanceOverlay from "@/components/MaintenanceOverlay";
import UnsavedChangesGuard from "@/components/UnsavedChangesGuard";

export default function App() {
  const loadMe = useAuthStore((s) => s.loadMe);
  const { data: license } = useQuery({ queryKey: ["license"], queryFn: licenseApi.status });

  useEffect(() => {
    void loadMe();
  }, [loadMe]);

  // 라이선스 집행 중이며 무효면 전체 차단 화면
  if (license && license.enforced && !license.valid) {
    return <LicenseBlocked status={license} />;
  }

  return (
    <>
      <MaintenanceOverlay />
      <UnsavedChangesGuard />
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/forgot-password" element={<ForgotPasswordPage />} />
        <Route path="/reset-password" element={<ResetPasswordPage />} />

        <Route element={<ProtectedRoute />}>
          <Route element={<AppLayout />}>
            <Route index element={<DashboardPage />} />
            <Route path="calendar" element={<CalendarPage />} />
            <Route path="my-leaves" element={<MyLeavesPage />} />
            <Route path="settings" element={<MyInfoPage />} />
            {/* 사원은 같은 부서 동료 현황만, 팀장 이상은 맡은 부서 현황과 설정(TeamPage 가 나눈다) */}
            <Route path="team" element={<TeamPage />} />
            {/* 예전 주소("내 정보")는 개인 설정으로 */}
            <Route path="me" element={<Navigate to="/settings" replace />} />
          </Route>
        </Route>

        <Route element={<ProtectedRoute roles={["TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"]} />}>
          <Route element={<AppLayout />}>
            <Route path="approvals" element={<ApprovalsPage />} />
            {/* 관리 › 휴가 관리(2026-11-19 사용자 요청). 팀장은 휴가 목록 탭만 본다(맡은 팀 범위, 서버가 강제한다) */}
            <Route path="admin/leaves" element={<LeavesPage />} />
            {/* 팀장은 맡은 팀 범위로(서버가 범위를 강제한다) */}
            <Route path="admin/reports" element={<ReportsPage />} />
          </Route>
        </Route>

        <Route element={<ProtectedRoute roles={["HR_ADMIN", "SYSTEM_ADMIN"]} />}>
          <Route element={<AppLayout />}>
            <Route path="admin/employees" element={<EmployeePage />} />
            <Route path="admin/departments" element={<DepartmentPage />} />
            <Route path="admin/policy" element={<PolicyPage />} />
            <Route path="admin/audit" element={<AuditLogPage />} />
            <Route path="admin/awards" element={<AwardsPage />} />
            <Route path="admin/absences" element={<AbsencesPage />} />
            {/* 블랙아웃은 2026-11-19 운영 › 관리(/admin/blackouts)로 옮겼다가 2026-11-27 다시 시스템 관리의 탭(?tab=blackout)이 됐다.
                그동안의 주소는 새 위치로 바꾼다(방문 기록에는 남기지 않는다) */}
            <Route path="admin/blackouts" element={<Navigate to={BLACKOUTS_PATH} replace />} />
            {/* 같은 날 잠깐 있던 주소: 휴가 종류·포상 · 경조사 · 공가는 휴가 관리의 탭, 휴직 종류는 휴직 관리의 탭으로 합쳤다 */}
            <Route path="admin/leave-types" element={<Navigate to="/admin/leaves" replace />} />
            <Route path="admin/leave-rules" element={<Navigate to="/admin/leaves?tab=rules" replace />} />
            <Route path="admin/absence-types" element={<Navigate to="/admin/absences?tab=types" replace />} />
          </Route>
        </Route>

        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
    </>
  );
}
