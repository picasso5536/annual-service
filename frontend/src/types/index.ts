export type Role = "SYSTEM_ADMIN" | "HR_ADMIN" | "TEAM_LEAD" | "EMPLOYEE";

export const ROLE_LABEL: Record<Role, string> = {
  SYSTEM_ADMIN: "시스템관리자",
  HR_ADMIN: "인사관리자",
  TEAM_LEAD: "팀장",
  EMPLOYEE: "사원",
};

/**
 * 권한 높은 순: 상위 권한은 하위 권한의 기능을 모두 쓴다(서버 RoleHierarchy와 같음).
 * 권한은 직원 | 부서 | 권한 줄로 저장해 한 사람이 여러 개(예: 인사관리자 + 팀장)를 가질 수 있고, 줄이 없으면 사원이다.
 */
export const ROLE_ORDER: Role[] = ["SYSTEM_ADMIN", "HR_ADMIN", "TEAM_LEAD", "EMPLOYEE"];

/** 가진 권한 목록을 화면 글자로: ["HR_ADMIN", "TEAM_LEAD"] → "인사관리자, 팀장", 빈 목록 → "사원" */
export function rolesLabel(roles: Role[] | undefined): string {
  return roles && roles.length > 0 ? roles.map((r) => ROLE_LABEL[r]).join(", ") : ROLE_LABEL.EMPLOYEE;
}

/** have 권한으로 need 권한의 기능을 쓸 수 있는지(같거나 상위). */
export function roleIncludes(have: Role | undefined, need: Role): boolean {
  return !!have && ROLE_ORDER.indexOf(have) <= ROLE_ORDER.indexOf(need);
}

/**
 * 계정 변경을 마쳐야 다른 기능을 쓸 수 있는지(비밀번호 변경 필요, 또는 처음 관리 계정의 아이디·비밀번호 변경 필요).
 * 이 동안 서버는 변경·로그아웃 같은 몇 요청 말고 모두 403 으로 막으므로 화면도 다른 데이터를 부르지 않는다.
 */
export function mustChangeAccount(user: Pick<Me, "passwordChangeRequired" | "loginIdChangeRequired"> | null | undefined): boolean {
  return !!user && (user.passwordChangeRequired || user.loginIdChangeRequired);
}

export interface Me {
  id: number;
  email: string;
  name: string;
  position: string | null;
  phone: string | null;
  /** 대표 소속 부서 */
  departmentId: number | null;
  /** 소속 표시: 팀장이 여러 팀을 맡으면 "1팀, 2팀" */
  departmentName: string | null;
  /** 소속 부서 전부(팀장은 맡은 팀 모두) */
  departmentIds: number[];
  /** 입사일(yyyy-MM-dd) */
  hireDate: string | null;
  /** 대표 권한: 가진 권한 중 가장 높은 것(권한 검사는 이것으로 roleIncludes) */
  role: Role;
  /** 가진 권한 전부(높은 순). 비면 사원 */
  roles: Role[];
  /** true 면 비밀번호를 바꾸기 전까지 다른 기능 사용 불가(서버가 403 으로 차단) */
  passwordChangeRequired: boolean;
  /**
   * true 면 처음 설치한 관리 전용 계정(아이디가 아직 admin): 첫 로그인 때 아이디와 비밀번호를 함께 바꿔야 한다.
   * 바꾸기 전까지 다른 기능 사용 불가(서버가 403 INITIAL_ACCOUNT_CHANGE_REQUIRED 로 차단)
   */
  loginIdChangeRequired: boolean;
  /** true 면 직원이 아닌 관리 전용 계정(연차·휴가 신청 대상 아님) */
  systemAccount: boolean;
  /** 메일 주소가 있는지(관리 전용 계정은 없다). 없으면 엑셀 비밀번호를 받을 재직자를 골라야 한다 */
  hasMailAddress: boolean;
  /** 자동 로그아웃 시간(초): 이만큼 클릭·키보드·스크롤 입력이 없으면 로그아웃(서버 세션 만료와 같은 값) */
  idleTimeoutSeconds: number;
}

/**
 * 비밀번호를 건 엑셀 내려받기의 공통 본문(서버 ReportController.UsageExportRequest·EmployeeController.ExportRequest).
 * 사유는 개인정보일 수 있어 주소가 아니라 본문으로 보낸다.
 */
export interface ProtectedExportBody {
  /** 내려받는 사유(필수, 200자까지) */
  reason: string;
  /** 비밀번호 받을 재직자. 내 메일 주소가 없을 때(관리 전용 계정)만 보낸다 */
  passwordRecipientId: number | null;
}

/** 연차현황표 내려받기 본문 */
export interface UsageExportBody extends ProtectedExportBody {
  year: number;
  departmentIds: number[];
  employeeIds: number[];
}

/** 비밀번호를 건 엑셀 내려받기 결과: 비밀번호를 보낸 메일 주소(일부 가림) */
export interface ProtectedDownloadResult {
  mailTo: string | null;
}

export type EmployeeStatus = "ACTIVE" | "RESIGNED";

export interface Department {
  id: number;
  name: string;
  parentId: number | null;
  leadId: number | null;
  leadName: string | null;
  sortOrder: number;
  /** 인원: 하위 부서까지 합친 수 */
  memberCount: number;
  /** 직속 인원 */
  directMemberCount: number;
  children: Department[];
}

export interface Employee {
  id: number;
  email: string;
  name: string;
  /** 대표 소속 부서 */
  departmentId: number | null;
  /** 소속 표시: 팀장이 여러 팀을 맡으면 "1팀, 2팀" */
  departmentName: string | null;
  /** 소속 부서 전부(팀장은 맡은 팀 모두, 대표 소속이 맨 앞) */
  departmentIds: number[];
  /** 직급 id(시스템 관리 › 직급). 없으면 null */
  positionId: number | null;
  /** 직급 이름 */
  position: string | null;
  phone: string | null;
  hireDate: string;
  status: EmployeeStatus;
  /** 대표 권한: 가진 권한 중 가장 높은 것 */
  role: Role;
  /** 가진 권한 전부(높은 순). 비면 사원. 예: 인사관리자 + 팀장 */
  roles: Role[];
  /** 관리 전용 계정(아이디 admin): 아이디·권한을 바꾸거나 퇴사 처리할 수 없다 */
  systemAccount: boolean;
  /**
   * 오늘(한국 날짜) 들어 있는 확정(승인)된 휴직의 기간. 재직 중이고 오늘 휴직 중일 때만 있고, 결재 대기 휴직·퇴사자는 null.
   * 목록·단건 조회만 채우고 추가·수정 응답은 늘 null
   */
  absence: EmployeeAbsence | null;
  /** 퇴사일. 퇴사자만 있고 재직자는 null(사용자 수정 창의 상태 배지) */
  resignedDate: string | null;
}

/** 오늘 들어 있는 확정된 휴직의 기간(시작일·종료일 포함) */
export interface EmployeeAbsence {
  startDate: string;
  endDate: string;
}

/**
 * 화면에 보이는 직원 상태: 재직 · 휴직 · 퇴사. DB 상태는 재직·퇴사 둘뿐이고, 재직 중 오늘이 확정된 휴직 기간 안이면 휴직이다.
 * 퇴사자는 휴직 기록이 있어도 퇴사(서버도 absence 를 비운다). 사용자 관리 목록·리포트 직원 고르기·사용자 엑셀이 같은 판단이고,
 * 서버 사용자 검색어 "재직"·"휴직"·"퇴사"도 이 표시대로 찾는다(docs/decisions/2026-11-17-leave-of-absence.md 결정 9)
 */
export type EmployeeStatusView = EmployeeStatus | "ON_ABSENCE";

export const EMPLOYEE_STATUS_VIEW_LABEL: Record<EmployeeStatusView, string> = {
  ACTIVE: "재직",
  ON_ABSENCE: "휴직",
  RESIGNED: "퇴사",
};

/** 상태 배지 색: 재직 초록 · 휴직 주황(경고색) · 퇴사 테두리 */
export const EMPLOYEE_STATUS_VIEW_BADGE: Record<EmployeeStatusView, "success" | "warning" | "outline"> = {
  ACTIVE: "success",
  ON_ABSENCE: "warning",
  RESIGNED: "outline",
};

/** 상태 정렬·거르기 순서: 재직 → 휴직 → 퇴사 */
export const EMPLOYEE_STATUS_VIEW_ORDER: EmployeeStatusView[] = ["ACTIVE", "ON_ABSENCE", "RESIGNED"];

export function employeeStatusView(e: { status: EmployeeStatus; absence?: EmployeeAbsence | null }): EmployeeStatusView {
  if (e.status === "RESIGNED") return "RESIGNED";
  return e.absence ? "ON_ABSENCE" : "ACTIVE";
}

/** 휴직 배지에 마우스를 올리면 보이는 글: "휴직 중: 2026-10-01 ~ 2026-12-31". 휴직이 아니면 undefined */
export function employeeStatusTitle(e: { status: EmployeeStatus; absence?: EmployeeAbsence | null }): string | undefined {
  return employeeStatusView(e) === "ON_ABSENCE" && e.absence
    ? `휴직 중: ${e.absence.startDate} ~ ${e.absence.endDate}`
    : undefined;
}

/** 사용자 엑셀 일괄 등록 결과(EmployeeExcelService.ImportResult) */
export interface EmployeeImportResult {
  /** 등록한 사람 전부(퇴사자로 등록한 사람 포함) */
  created: number;
  /** 그중 상태 칸이 "퇴사"라 퇴사자로 등록한 사람(계정 안내 메일 없음) */
  resigned: number;
  /** 등록하지 못한 줄: "N행: 이유" */
  errors: string[];
  /** 등록은 됐지만 알릴 것(예: 휴직으로 적힌 줄을 재직으로 등록함) */
  notices: string[];
}

export interface Page<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

// ---- Leave domain ----
export type LeaveRequestStatus =
  | "PENDING"
  | "APPROVED"
  | "REJECTED"
  | "CANCEL_REQUESTED"
  | "CANCELLED";

export const LEAVE_STATUS_LABEL: Record<LeaveRequestStatus, string> = {
  PENDING: "대기",
  APPROVED: "승인",
  REJECTED: "반려",
  CANCEL_REQUESTED: "취소대기",
  CANCELLED: "취소",
};

/** 경조사·공가 규정의 일수 기준: 근무일(주말·공휴일 제외) / 달력일(주말·공휴일 포함). 서버 SpecialRuleDayBasis */
export type SpecialRuleDayBasis = "WORKDAYS" | "CALENDAR_DAYS";

export const DAY_BASIS_SHORT_LABEL: Record<SpecialRuleDayBasis, string> = { WORKDAYS: "근무일", CALENDAR_DAYS: "달력일" };

/** 마우스를 올렸을 때 보이는 일수 기준 안내. 서버 SpecialRuleDayBasis.label() 과 같은 문구 */
export const DAY_BASIS_LABEL: Record<SpecialRuleDayBasis, string> = {
  WORKDAYS: "근무일 기준(주말·공휴일 제외)",
  CALENDAR_DAYS: "달력일 기준(주말·공휴일 포함)",
};

export interface LeaveTypeSpecialRule {
  id: number;
  name: string;
  /** dayBasis 기준 최대 일수 */
  days: number;
  dayBasis: SpecialRuleDayBasis;
}

export type LeavePortion = "FULL" | "HALF" | "HOURLY";

/** 병가 종류 코드(서버 LeaveType.SICK_CODE). 병가는 회사 규칙상 종일로만 쓴다(2026-10-28) */
export const SICK_LEAVE_CODE = "SICK";

/** 종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사·공가 규정, 예: 생일 반차) */
export type HalfDayPart = "AM" | "PM";

export const HALF_DAY_LABEL: Record<HalfDayPart, string> = { AM: "오전", PM: "오후" };

/** 연차 차감 방식: 일반 연차 차감 / 연차 소진 완료 후 사용 / 연차와 무관 */
export type AnnualDeductionMode = "DEDUCT" | "EXHAUST_FIRST" | "NONE";

export const ANNUAL_DEDUCTION_LABEL: Record<AnnualDeductionMode, string> = {
  DEDUCT: "일반 연차 차감",
  EXHAUST_FIRST: "연차 소진 완료 후 사용",
  NONE: "연차와 무관",
};

export interface LeaveType {
  id: number;
  code: string;
  name: string;
  deductDays: number;
  paid: boolean;
  halfDay: boolean;
  portion: LeavePortion;
  requiresAnnualExhausted: boolean;
  annualDeductionMode: AnnualDeductionMode;
  /** 연차 사용 금지 기간에도 신청 가능 = 차감 방식이 연차와 무관(경조사·공가). 따로 정하지 않는다(V29) */
  allowedDuringBlackout: boolean;
  /** 동료에게 종류 숨기기(병가·경조사): 본인·결재자(맡은 팀장·인사관리자)가 아니면 "휴가"로만 보인다 */
  hiddenFromCoworkers: boolean;
  /** 현재 정책에서 사용 가능한 종류인지 */
  policyEnabled: boolean;
  /** 연결된 경조사·공가 규정(없으면 빈 배열). 있으면 신청 때 하나를 반드시 선택 */
  specialRules: LeaveTypeSpecialRule[];
  deductFromAnnual: boolean;
  colorHex: string;
  sortOrder: number;
  active: boolean;
}

/** 휴직 구분: 법에서 정한 휴직 / 회사와 약정한 휴직 */
export type AbsenceCategory = "STATUTORY" | "CONTRACTUAL";

export const ABSENCE_CATEGORY_LABEL: Record<AbsenceCategory, string> = { STATUTORY: "법정", CONTRACTUAL: "약정" };

/** 휴직 종류의 최대 기간 단위 */
export type AbsenceMaxUnit = "DAYS" | "MONTHS";

export const ABSENCE_MAX_UNIT_LABEL: Record<AbsenceMaxUnit, string> = { DAYS: "일", MONTHS: "개월" };

/** 단위마다 정할 수 있는 최대 숫자: 10년(서버 AbsenceMaxUnit 과 같다, 2026-11-20 사용자 결정(점검 L1): 모두 10년) */
export const ABSENCE_MAX_LIMIT: Record<AbsenceMaxUnit, number> = { DAYS: 3650, MONTHS: 120 };

/** 최대 기간을 비운 휴직 종류의 한 번 신청 상한(년, 서버 LeaveOfAbsenceService.DEFAULT_MAX_YEARS) */
export const ABSENCE_DEFAULT_MAX_YEARS = 10;

/**
 * 종류와 상관없는 휴직 한 건의 절대 상한(년, 서버 LeaveOfAbsenceService.MAX_SPAN_YEARS). 지워진 종류의 연장에 쓴다.
 * 2026-11-20 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안
 */
export const ABSENCE_ABSOLUTE_MAX_YEARS = 10;

/** 휴직 종류(관리 › 휴직 관리 › 휴직 종류, V38. 2026-11-19 시스템 설정에서 옮김). 휴직 기록은 신청 시점의 이름·구분·연차 계산을 따로 남긴다 */
export interface AbsenceType {
  id: number;
  name: string;
  category: AbsenceCategory;
  /** 연차 계산에서 출근 인정(true) / 휴직한 근무일 비율만큼 다음 연차를 줄임(false) */
  countsAsAttendance: boolean;
  /** 한 번 신청할 수 있는 최대 기간. maxUnit 과 함께 null 이면 정하지 않은 것이고 한 번에 10년까지 */
  maxAmount: number | null;
  maxUnit: AbsenceMaxUnit | null;
  reasonRequired: boolean;
  sortOrder: number;
}

export type AbsenceTypeInput = Omit<AbsenceType, "id" | "sortOrder">;

/** 휴직 기록의 시작 방식: 사원 신청(결재 대기에서 시작) / 인사관리자 직접 등록(처음부터 승인) */
export type AbsenceKind = "REQUEST" | "REGISTER";

export const ABSENCE_KIND_LABEL: Record<AbsenceKind, string> = { REQUEST: "신청", REGISTER: "직접 등록" };

/** 휴직 상태: 결재 대기 → 승인·반려·철회, 승인 → 취소(인사관리자) */
export type AbsenceStatus = "PENDING" | "APPROVED" | "REJECTED" | "WITHDRAWN" | "CANCELLED";

export const ABSENCE_STATUS_LABEL: Record<AbsenceStatus, string> = {
  PENDING: "결재 대기",
  APPROVED: "승인",
  REJECTED: "반려",
  WITHDRAWN: "철회",
  CANCELLED: "취소",
};

/** 휴직 기록 하나(GET /api/absences/me·/pending·목록, AbsenceDtos.Absence). 종류 이름·구분·연차 계산은 신청 시점 값 */
export interface LeaveOfAbsence {
  id: number;
  employeeId: number;
  employeeName: string;
  teamNames: string | null;
  employeeStatus: EmployeeStatus;
  /** 종류가 지워졌으면 null */
  typeId: number | null;
  typeName: string;
  category: AbsenceCategory;
  countsAsAttendance: boolean;
  startDate: string;
  /** 마지막 휴직일(다음 날 복직) */
  endDate: string;
  /** 달력일 수(시작일·종료일 포함) */
  days: number;
  /** 본인·결재할 수 있는 사람·인사관리자에게만, 그 밖은 null(반려·취소 사유도 같다) */
  reason: string | null;
  kind: AbsenceKind;
  status: AbsenceStatus;
  autoApproved: boolean;
  /** 최상위 부서 팀장 공석 설정의 자동 승인이면 null */
  decidedByName: string | null;
  decidedAt: string | null;
  rejectReason: string | null;
  cancelledByName: string | null;
  cancelledAt: string | null;
  cancelReason: string | null;
  createdByName: string | null;
  createdAt: string;
  /** 신청했는데 결재할 사람이 없을 때의 안내 */
  warning: string | null;
  /**
   * 결재 대기 목록·휴직 목록에서만: 시작일이 속한 해에 같은 직원이 같은 종류로 결재 대기·확정한 달력일 수(이 휴직 제외).
   * 종류의 최대 기간이 "일"일 때만(가족돌봄휴직 연 90일), 그 밖은 null
   */
  sameTypeDaysInYear: number | null;
}

/** 휴직 신청(POST /api/absences). 사유는 종류가 "사유 필수"일 때만 필수 */
export interface AbsenceApplyInput {
  typeId: number;
  startDate: string;
  endDate: string;
  reason?: string;
}

/** 휴직 직접 등록(POST /api/absences/register, 인사관리자) */
export interface AbsenceRegisterInput extends AbsenceApplyInput {
  employeeId: number;
}

/** 휴직이 확정되면 겹치는 휴가 한 건에 일어날 일: 반려(결재 대기) / 취소하고 연차 돌려줌(승인·취소 요청 중) / 처리 못 함 */
export type AbsenceImpactAction = "REJECT" | "CANCEL" | "NONE";

/** 휴직 확정(승인·직접 등록·연장)으로 처리될 휴가 한 건(AbsenceDtos.ImpactItem) */
export interface AbsenceImpactItem {
  requestId: number;
  leaveTypeName: string;
  startDate: string;
  endDate: string;
  days: number;
  /** 차감한 연차(취소하면 돌려받는 몫) */
  deductedDays: number;
  portion: LeavePortion;
  hours: number | null;
  halfDayPart: HalfDayPart | null;
  timeRange: string | null;
  status: LeaveRequestStatus;
  action: AbsenceImpactAction;
}

/**
 * 휴직이 확정되면 겹치는 휴가 처리 미리보기(휴직 결정 7, GET /api/absences/impact·/{id}/impact·/impact/me). 실제 처리와 같은 계산.
 * kept: 그대로 두는 휴가(이미 지난 휴가). 오늘 전에 시작한 승인·취소 요청 중 휴가(아직 이어지는 것 포함)라 처리하지 않는다
 */
export interface AbsenceImpact {
  affected: AbsenceImpactItem[];
  kept: AbsenceImpactItem[];
  /** 연차 계산 영향(휴직 결정 8). 종류를 아직 고르지 않았으면 null */
  accrual: AbsenceAccrualImpact | null;
}

/** 휴직 때문에 달라지는 지급: 연차(기산일 부여) / 월차(입사 1년 미만, 한 달 몫) */
export type AbsenceAccrualKind = "ANNUAL" | "MONTHLY";

/** 휴직 때문에 달라지는 연차 지급 하나(AbsenceDtos.AccrualItem). 예: 2027-03-01 연차 15 → 11.935 */
export interface AbsenceAccrualItem {
  /** 지급일(연차는 기산일, 월차는 그 달 몫이 생기는 날) */
  date: string;
  kind: AbsenceAccrualKind;
  /** 그 지급이 들어가는 연차 기간 */
  periodYear: number;
  /** 휴직 반영 전 지급 일수(연차는 장기근속 포상 포함, 월차는 0 또는 1) */
  before: number;
  after: number;
  /** after − before(줄면 음수) */
  change: number;
}

/**
 * 휴직의 연차 계산 영향(미리보기). reduces 가 false 면 출근 인정 종류라 영향 없음.
 * 비율 차감이어도 휴직한 근무일이 없으면(주말만 등) items 가 비어 있다
 */
export interface AbsenceAccrualImpact {
  reduces: boolean;
  items: AbsenceAccrualItem[];
}

export interface LeaveBalance {
  /** 그 해에 시작한 연차 기간(입사일 기준이면 입사 기념일부터 1년) */
  year: number;
  periodStart: string;
  /** 사용 기한(기간 마지막 날) */
  periodEnd: string;
  granted: number;
  /** 일반 포상으로 더한 일수(승인·지급 − 회수) */
  awarded: number;
  used: number;
  pending: number;
  carriedOver: number;
  expired: number;
  remaining: number;
  /** 다음 기간에서 뺄 예약분(승인 + 결재 대기). 지금 기간에만 채워짐 */
  nextPeriodReserved: number;
}

export interface LeaveRequest {
  id: number;
  employeeId: number;
  employeeName: string;
  departmentName: string | null;
  leaveTypeId: number;
  leaveTypeName: string;
  leaveTypeColor: string;
  startDate: string;
  endDate: string;
  days: number;
  portion: LeavePortion;
  /** 시간차만 숫자, 그 외 null */
  hours: number | null;
  /** 시간차 시각 "10:00~12:00"(시각이 없는 예전 시간차·다른 단위는 null) */
  timeRange?: string | null;
  /** 종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사·공가 규정), 그 외 null */
  halfDayPart: HalfDayPart | null;
  /** 승인으로 소멸되는 연차(예전 규칙의 병가 등) */
  forfeitedDays: number;
  /** 기산일을 걸친 휴가의 차감 몫: 시작일 기간(이번 기간)·다음 기간. 걸치지 않으면 다음 기간 0 */
  currentPeriodDays: number;
  nextPeriodDays: number;
  /** 경조사·공가 규정으로 신청한 경우의 규정 이름·일수 */
  specialRuleName: string | null;
  specialRuleDays: number | null;
  /** 신청 당시 규정의 일수 기준(달력일 기준이면 days 가 주말·공휴일 포함). 규정이 없으면 null */
  specialRuleDayBasis: SpecialRuleDayBasis | null;
  /** 결재함에서만 채워지는 결재자용 경고(예: 팀 최소 보류 인원 부족) */
  approvalWarning?: string | null;
  /** 신청 응답: 결재할 인사관리자가 없는 경우의 안내 */
  requestWarning?: string | null;
  /** 결재함 응답에서만 채워짐: 결재자 본인의 신청인지(자가 승인 건) */
  ownRequest?: boolean | null;
  status: LeaveRequestStatus;
  reason: string | null;
  /** 처리자. 자동 승인의 팀장 없는 부서 설정이면 null(사람이 승인하지 않았다) */
  approverName: string | null;
  approvedAt: string | null;
  /** 결재자의 마지막 처리가 자동 승인 설정에 따라 됐는지: 승인·취소대기면 승인이, 취소면 취소가 자동이었다 */
  autoApproved: boolean;
  rejectReason: string | null;
  cancelReason: string | null;
  createdAt: string;
  /** 결재가 들어온 때: 취소 요청 중이면 취소를 요청한 때, 아니면 신청한 때 */
  requestedAt: string;
}
