package com.company.leave.audit;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 자동 이벤트 로그({@link AuditAspect})의 "상세" 칸에 쓰는 한글 설명. 예전에는 요청 주소(/api/employees/14)를 그대로
 * 남겨 무엇을 했는지 알아보기 어려웠다(2026-10-22 사용자 테스트). 이제 "사용자 정보 수정"처럼 적고, 대상 번호는
 * 대상 칸(#14)에 그대로 둔다.
 * <p>열쇠는 "메서드 경로 패턴"이다. 경로 변수 이름({id}·{fileName})과 숫자 칸은 모두 같은 것으로 본다. 목록에 없는
 * 엔드포인트는 "대상 + 동작"(예: "부서 생성")으로 적는다. 새 엔드포인트를 만들면 여기에도 한 줄 넣는다.
 */
final class AuditDescriptions {

    private AuditDescriptions() {
    }

    private static final Map<String, String> BY_ENDPOINT = new HashMap<>();
    /** 내보내기 조회 조건의 이름(쿼리 키 → 한글). 없으면 키 그대로 */
    private static final Map<String, String> QUERY_NAMES = Map.of(
            "year", "연도",
            "departmentIds", "부서 ID",
            "employeeIds", "직원 ID",
            "keyword", "검색어",
            "status", "상태");

    private static void put(String method, String pattern, String description) {
        BY_ENDPOINT.put(key(method, pattern), description);
    }

    static {
        put("POST", "/api/backups", "지금 백업");
        put("PUT", "/api/backups/settings", "자동 백업 설정 변경");
        put("DELETE", "/api/backups/{fileName}", "백업 파일 삭제");
        put("GET", "/api/backups/{fileName}/download", "백업 파일 내려받기");
        put("PUT", "/api/policy/automation/promotion", "촉진 자동 발송 설정 변경");
        put("POST", "/api/calendar/events", "일정 추가");
        put("POST", "/api/calendar/events/batch", "일정 추가(여러 날짜)");
        put("PUT", "/api/calendar/events/{id}", "일정 수정");
        put("DELETE", "/api/calendar/events/{id}", "일정 삭제");
        put("POST", "/api/holidays/sync", "공휴일 동기화");
        put("POST", "/api/departments", "부서 추가");
        put("PUT", "/api/departments/{id}", "부서 수정");
        put("PATCH", "/api/departments/{id}/move", "부서 이동");
        put("PUT", "/api/departments/{id}/lead", "부서 팀장 지정");
        put("DELETE", "/api/departments/{id}", "부서 삭제");
        put("POST", "/api/employees", "사용자 추가");
        put("PUT", "/api/employees/{id}", "사용자 정보 수정");
        put("DELETE", "/api/employees/{id}", "사용자 퇴사 처리");
        put("PATCH", "/api/employees/{id}/reactivate", "사용자 재입사(복원)");
        put("PATCH", "/api/employees/{id}/password", "비밀번호 재설정 메일 발송");
        put("PUT", "/api/employees/me/profile", "내 정보 수정");
        put("PATCH", "/api/employees/me/password", "내 비밀번호 변경");
        // /api/auth/** 는 이 aspect 가 남기지 않고 InitialAccountService 가 같은 문구로 직접 남긴다(2026-11-12). 목록을 다 갖추려고 둔다
        put("POST", "/api/auth/initial-account", "초기 계정 설정(아이디·비밀번호 변경)");
        put("POST", "/api/employees/import", "사용자 엑셀 일괄 등록");
        // 엑셀 내보내기는 2026-10-30 POST(본문에 사유, 비밀번호를 건 파일)로 바꿨다. GET 줄은 예전 이벤트 로그를 읽으려고 남긴다
        put("POST", "/api/employees/export", "사용자 엑셀 내보내기");
        put("GET", "/api/employees/export", "사용자 엑셀 내보내기");
        put("PUT", "/api/employees/me/mail-cc", "휴가 메일 참조 저장");
        put("POST", "/api/leave/admin/grant", "전 직원 연차 부여/재계산");
        put("POST", "/api/leave/admin/grant/{employeeId}", "직원 연차 부여/재계산");
        put("POST", "/api/leave/promotion/send", "연차 촉진 안내 발송");
        put("POST", "/api/leave-requests", "휴가 신청");
        put("POST", "/api/leave-requests/batch", "휴가 신청(여러 날짜)");
        put("POST", "/api/leave-requests/register", "휴가 직접 등록");
        put("POST", "/api/leave-requests/batch/register", "휴가 직접 등록(여러 날짜)");
        put("POST", "/api/leave-requests/{id}/approve", "휴가 승인");
        put("POST", "/api/leave-requests/{id}/reject", "휴가 반려");
        put("POST", "/api/leave-requests/{id}/cancel", "휴가 취소");
        put("POST", "/api/leave-requests/{id}/cancel/approve", "휴가 취소 요청 승인");
        put("POST", "/api/leave-requests/{id}/cancel/reject", "휴가 취소 요청 반려");
        put("POST", "/api/leave-types", "휴가 종류 추가");
        put("PUT", "/api/leave-types/{id}", "휴가 종류 수정");
        put("POST", "/api/notifications/read-all", "알림 모두 읽음");
        put("PUT", "/api/policy", "연차 정책 저장");
        put("POST", "/api/policy/award-rules", "장기근속 포상 추가");
        put("PUT", "/api/policy/award-rules/{id}", "장기근속 포상 수정");
        put("DELETE", "/api/policy/award-rules/{id}", "장기근속 포상 삭제");
        put("POST", "/api/policy/special-rules", "경조사·공가 규정 추가");
        put("PUT", "/api/policy/special-rules/{id}", "경조사·공가 규정 수정");
        put("DELETE", "/api/policy/special-rules/{id}", "경조사·공가 규정 삭제");
        put("POST", "/api/policy/blackouts", "금지 기간 등록");
        put("POST", "/api/policy/blackouts/batch", "금지 기간 등록(여러 날짜)");
        put("PUT", "/api/policy/blackouts/{id}", "금지 기간 수정");
        put("DELETE", "/api/policy/blackouts/{id}", "금지 기간 삭제");
        put("PUT", "/api/team/settings", "팀 자동 승인 설정 저장");
        put("POST", "/api/reports/leave-usage/export", "연차현황표 엑셀 내보내기");
        put("GET", "/api/reports/leave-usage/export", "연차현황표 엑셀 내보내기");
        put("POST", "/api/positions", "직급 추가");
        put("PUT", "/api/positions/{id}", "직급 이름 바꾸기");
        put("PUT", "/api/positions/order", "직급 순서 바꾸기");
        put("DELETE", "/api/positions/{id}", "직급 삭제");
        put("POST", "/api/absence-types", "휴직 종류 추가");
        put("PUT", "/api/absence-types/{id}", "휴직 종류 수정");
        put("PUT", "/api/absence-types/order", "휴직 종류 순서 바꾸기");
        put("DELETE", "/api/absence-types/{id}", "휴직 종류 삭제");
        put("POST", "/api/absences", "휴직 신청");
        put("POST", "/api/absences/{id}/withdraw", "휴직 신청 철회");
        put("POST", "/api/absences/{id}/approve", "휴직 승인");
        put("POST", "/api/absences/{id}/reject", "휴직 반려");
        put("POST", "/api/absences/register", "휴직 직접 등록");
        put("POST", "/api/absences/{id}/end-date", "휴직 기간 변경(조기 복직·연장)");
        put("POST", "/api/absences/{id}/cancel", "확정된 휴직 취소");
        put("POST", "/api/awards/items", "포상 항목 추가");
        put("PUT", "/api/awards/items/{id}", "포상 항목 수정");
        put("DELETE", "/api/awards/items/{id}", "포상 항목 삭제");
        put("PUT", "/api/awards/settings", "포상 자동 승인 설정 저장");
        put("POST", "/api/awards", "포상 신청");
        put("POST", "/api/awards/{id}/withdraw", "포상 신청 철회");
        put("POST", "/api/awards/{id}/approve", "포상 승인");
        put("POST", "/api/awards/{id}/reject", "포상 반려");
        put("POST", "/api/awards/grants", "포상 지급");
        put("POST", "/api/awards/{id}/revoke", "포상 회수");
    }

    /** 경로 변수({id}·{fileName})와 숫자 칸을 같은 "{}"로 바꿔 메서드와 묶는다 */
    private static String key(String method, String pattern) {
        return method + " " + pattern.replaceAll("\\{[^/}]+}", "{}").replaceAll("/\\d+(?=/|$)", "/{}");
    }

    /**
     * 요청 하나의 설명. 목록에 없으면 "대상 동작"(예: "부서 생성").
     *
     * @param action   AuditAspect 가 정한 동작 코드(PUT·approve 등)
     * @param resource /api 다음 칸(employees 등)
     */
    static String describe(String method, String pattern, String action, String resource) {
        String known = BY_ENDPOINT.get(key(method, pattern));
        return known != null ? known : AuditLabels.resource(resource) + " " + AuditLabels.action(action);
    }

    /**
     * 내보내기 조회 조건을 읽기 쉽게: "year=2026&employeeIds=8&employeeIds=2" → "연도 2026 · 직원 ID 8, 2".
     * 누가 어떤 범위의 자료를 가져갔는지 남기는 것이 목적이라 값은 빼지 않는다.
     */
    static String conditions(String query) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = decodeOrRaw(eq < 0 ? pair : pair.substring(0, eq));
            String value = eq < 0 ? "" : decodeOrRaw(pair.substring(eq + 1));
            values.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
        }
        List<String> parts = new ArrayList<>();
        values.forEach((name, list) ->
                parts.add(QUERY_NAMES.getOrDefault(name, name) + " " + String.join(", ", list)));
        return String.join(" · ", parts);
    }

    /**
     * 쿼리 칸 하나를 푼다. 깨진 % 표기(예: "%zz")면 원문을 그대로 쓴다. 이 기록은 권한 검사보다 먼저 돌아서,
     * 예외를 던지면 403 이어야 할 요청이 500 이 되고 기록도 남지 않았다(2026-11-19 점검 L4).
     */
    private static String decodeOrRaw(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return text;
        }
    }
}
