package com.company.leave.audit;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 이벤트 로그의 동작·대상 한글 표시 이름. 화면 표시(응답의 actionLabel·entityLabel)와 검색이 같은 이름을 쓴다.
 * 동작 코드는 AuditAspect(HTTP 메서드·행위 동사)와 서비스의 직접 기록(LOGIN·self_approve 등)에서 온다.
 */
public final class AuditLabels {

    private AuditLabels() {
    }

    /** 비밀번호는 맞았지만 휴직 중이라 로그인을 거부한 기록(AuthService). 상세(암호화)는 검색하지 않으므로 이름표로 찾히게 따로 둔다 */
    public static final String LOGIN_ABSENCE_BLOCKED = "LOGIN_ABSENCE_BLOCKED";

    public static final Map<String, String> ACTIONS = new LinkedHashMap<>();
    public static final Map<String, String> RESOURCES = new LinkedHashMap<>();

    static {
        ACTIONS.put("POST", "생성");
        ACTIONS.put("PUT", "수정");
        ACTIONS.put("PATCH", "변경");
        ACTIONS.put("DELETE", "삭제");
        ACTIONS.put("LOGIN", "로그인");
        ACTIONS.put(LOGIN_ABSENCE_BLOCKED, "로그인 거부(휴직 중)");
        ACTIONS.put("LOGOUT", "로그아웃");
        ACTIONS.put("CALL", "실행");
        ACTIONS.put("approve", "승인");
        ACTIONS.put("reject", "반려");
        ACTIONS.put("cancel", "취소 요청");
        ACTIONS.put("cancel_approve", "취소 승인");
        ACTIONS.put("cancel_reject", "취소 반려");
        ACTIONS.put("self_approve", "자가 승인");
        ACTIONS.put("force_cancel", "강제 취소");
        ACTIONS.put("register", "강제 등록");
        ACTIONS.put("self_register", "본인 휴가 강제 등록");
        ACTIONS.put("move", "이동");
        ACTIONS.put("reactivate", "복원");
        ACTIONS.put("password", "비밀번호 변경");
        ACTIONS.put("grant", "연차 부여");
        ACTIONS.put("run", "촉진 발송"); // 예전 일괄 촉진(/api/leave/promotion/run, 삭제됨) 기록 표시용
        ACTIONS.put("send", "촉진 안내 발송");
        ACTIONS.put("import", "일괄 등록");
        ACTIONS.put("export", "내보내기");
        ACTIONS.put("download", "내려받기");
        ACTIONS.put("restore", "데이터 복원");
        ACTIONS.put("read-all", "알림 읽음");
        ACTIONS.put("sync", "동기화");
        ACTIONS.put("mail_send", "메일 발송");
        ACTIONS.put("job_run", "예약 작업 실행");
        ACTIONS.put("HOLIDAY_ADJUST", "공휴일 반영"); // HolidayImpactService: 새 공휴일로 휴가 일수 재계산·자동 취소
        ACTIONS.put("blackout_reject", "금지 기간 자동 반려");
        ACTIONS.put("blackout_cancel", "금지 기간 자동 취소");
        ACTIONS.put("auto_approve", "자동 승인");
        ACTIONS.put("auto_approve_cancel", "취소 자동 승인");
        ACTIONS.put("auto_approve_reset", "자동 승인 해제");
        ACTIONS.put("lead_replace", "팀장 교체");
        ACTIONS.put("lead_assign", "팀장 지정");
        ACTIONS.put("lead_vacate", "팀장 해제"); // 2026-11-05 "팀장 자리 비움"(상태)에서 동작 이름으로
        ACTIONS.put("auto_expire", "기한 경과 자동 취소");
        ACTIONS.put("withdraw", "철회");
        ACTIONS.put("revoke", "회수");
        ACTIONS.put("self_grant", "본인 지급");
        ACTIONS.put("end-date", "휴직 기간 변경"); // POST /api/absences/{id}/end-date(조기 복직·연장)
        ACTIONS.put("self_register_absence", "본인 휴직 강제 등록"); // LeaveOfAbsenceService 가 직접 기록. 동작 칸은 "강제 등록" 그대로(2026-11-19 사용자 결정: "직접 등록"은 당사자가 입력한 것처럼 보임), 상세 칸은 "직접 등록"
        // 휴직 확정·연장으로 겹치는 휴가 처리(LeaveRequestService.resolveAbsenceConflicts 가 직접 기록, 휴직 결정 7)
        ACTIONS.put("absence_reject", "휴직 확정 자동 반려");
        ACTIONS.put("absence_cancel", "휴직 확정 자동 취소");
        ACTIONS.put("PASSWORD_RESET", "비밀번호 재설정");
        ACTIONS.put("PASSWORD_RESET_REQUEST", "비밀번호 찾기 요청");
        ACTIONS.put("initial_account", "초기 계정 설정"); // InitialAccountService 가 직접 기록(2026-11-12)

        RESOURCES.put("auth", "인증");
        RESOURCES.put("employees", "사용자");
        RESOURCES.put("departments", "부서");
        RESOURCES.put("leave-requests", "휴가 신청");
        RESOURCES.put("leave_request", "휴가 신청"); // 공휴일 반영(HOLIDAY_ADJUST) 기록의 대상 코드
        RESOURCES.put("leave-types", "휴가 종류");
        RESOURCES.put("policy", "정책");
        RESOURCES.put("calendar", "캘린더");
        RESOURCES.put("leave", "연차 운영");
        RESOURCES.put("notifications", "알림");
        RESOURCES.put("reports", "리포트");
        RESOURCES.put("backups", "백업");
        RESOURCES.put("holidays", "공휴일");
        RESOURCES.put("license", "라이선스");
        RESOURCES.put("mail", "메일");
        RESOURCES.put("jobs", "예약 작업");
        RESOURCES.put("team", "팀 설정");
        RESOURCES.put("awards", "포상");
        RESOURCES.put("positions", "직급");
        RESOURCES.put("absence-types", "휴직 종류");
        RESOURCES.put("absences", "휴직");
    }

    public static String action(String code) {
        return ACTIONS.getOrDefault(code, code);
    }

    public static String resource(String code) {
        return code == null ? null : RESOURCES.getOrDefault(code, code);
    }
}
