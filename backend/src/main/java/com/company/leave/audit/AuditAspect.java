package com.company.leave.audit;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.web.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigInteger;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 모든 상태 변경 요청(POST/PUT/PATCH/DELETE)과 파일 내려받기(GET .../download)를 자동으로 감사 로그에 기록한다.
 * 엑셀 내보내기는 2026-10-30부터 POST(.../export, 본문에 사유)라 변경 요청과 함께 남는다.
 * 인증 관련(/api/auth/*)은 AuthService 에서 별도로 남긴다.
 * 컨트롤러가 {@link AuditNotes} 로 넘긴 문구(엑셀 사유·비밀번호 받는 사람·조회 조건)는 상세 설명 뒤에 붙인다.
 * 권한 검사(@PreAuthorize)보다 바깥에서 돈다(가장 먼저): 권한이 없어 거부된 변경 시도도 실패로 남는다.
 * 동작·대상은 요청이 실제로 맞은 경로 패턴(예: /api/leave-requests/{id}/approve)으로, 대상 번호는 경로 변수 값을
 * 숫자로 풀어(0002 → 2) 정한다. 주소 글자를 그대로 쓰면 앞에 0 을 잔뜩 붙인 번호가 칸 길이를 넘겨 기록이 사라졌다.
 * 상세 칸은 주소 대신 한글 설명({@link AuditDescriptions}, 예: "사용자 정보 수정")이고, 실패면 이유를 붙인다.
 * 칸 길이에 맞춰 자르는 일은 {@link AuditService} 가 한다.
 * 서비스가 결과를 자기 줄로 이미 남긴 요청({@link AuditRequestLine}, 강제 취소·자가 승인)은 성공했을 때 요청 줄을 쓰지 않는다.
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    private final AuditService auditService;

    @Pointcut("@annotation(org.springframework.web.bind.annotation.PostMapping)")
    void postMapping() {
    }

    @Pointcut("@annotation(org.springframework.web.bind.annotation.PutMapping)")
    void putMapping() {
    }

    @Pointcut("@annotation(org.springframework.web.bind.annotation.PatchMapping)")
    void patchMapping() {
    }

    @Pointcut("@annotation(org.springframework.web.bind.annotation.DeleteMapping)")
    void deleteMapping() {
    }

    @Pointcut("@annotation(org.springframework.web.bind.annotation.GetMapping)")
    void getMapping() {
    }

    @Around("postMapping() || putMapping() || patchMapping() || deleteMapping()")
    public Object around(ProceedingJoinPoint pjp) throws Throwable {
        HttpServletRequest request = currentRequest();
        // 디코딩한 경로로 동작·대상을 정한다(/%65xport 처럼 인코딩해 기록 방식을 바꾸지 못하게)
        String uri = request != null ? RequestPaths.of(request) : pjp.getSignature().toShortString();
        String pattern = patternOf(request, uri);
        String httpMethod = request != null ? request.getMethod() : "CALL";
        boolean auth = pattern.startsWith("/api/auth/");
        // 복원은 감사 로그 표도 되돌리므로 RestoreService 가 복원이 끝난 뒤 직접 기록한다
        boolean restore = pattern.startsWith("/api/backups/") && pattern.endsWith("/restore");
        String action = actionOf(pattern, httpMethod);
        String resource = resourceOf(pattern);
        // 요청 밖(CALL)이면 무엇이 불렸는지 알 수 있게 메서드 이름을 그대로 둔다
        String detail = request == null ? uri : AuditDescriptions.describe(httpMethod, pattern, action, resource);
        return proceedAndRecord(pjp, request, action, resource, entityIdOf(request, uri), detail, !auth && !restore);
    }

    /**
     * 조회 중에는 파일로 나가는 요청만 남긴다: 백업 파일 내려받기(/download)와, /export 로 끝나는 GET(지금은 없다.
     * 엑셀 내보내기는 2026-10-30 POST 로 바꿨다. 새 GET 내보내기가 생겨도 기록에서 빠지지 않게 남겨 둔다).
     * 직원 정보가 파일로 나가므로 누가 언제 어떤 조건(요청 주소의 조회 조건·파일 이름)으로 내려받았는지 기록한다.
     */
    @Around("getMapping()")
    public Object aroundGet(ProceedingJoinPoint pjp) throws Throwable {
        HttpServletRequest request = currentRequest();
        if (request == null) {
            return pjp.proceed();
        }
        String uri = RequestPaths.of(request);
        String pattern = patternOf(request, uri);
        String action = fileActionOf(pattern);
        if (action == null) {
            return pjp.proceed();
        }
        String resource = resourceOf(pattern);
        String detail = AuditDescriptions.describe("GET", pattern, action, resource);
        // 백업 내려받기는 어떤 파일인지(경로의 파일 이름), 내보내기는 어떤 조건으로 가져갔는지 붙인다
        if ("download".equals(action)) {
            String[] parts = uri.split("/");
            detail += " · " + parts[parts.length - 2];
        }
        String query = request.getQueryString();
        if (query != null && !query.isBlank()) {
            detail += " · " + AuditDescriptions.conditions(query);
        }
        return proceedAndRecord(pjp, request, action, resource, entityIdOf(request, uri), detail, true);
    }

    private static String fileActionOf(String uri) {
        if (uri.endsWith("/export")) {
            return "export";
        }
        return uri.endsWith("/download") ? "download" : null;
    }

    private Object proceedAndRecord(ProceedingJoinPoint pjp, HttpServletRequest request, String action,
                                    String entityType, String entityId, String detail, boolean record)
            throws Throwable {
        try {
            Object result = pjp.proceed();
            // 서비스가 결과를 자기 줄로 남긴 요청(강제 취소·자가 승인)은 같은 일을 두 번 적지 않게 요청 줄을 쓰지 않는다
            if (record && !AuditRequestLine.isReplaced(request)) {
                safeRecord(action, entityType, entityId, withNote(detail, request), true);
            }
            return result;
        } catch (Throwable ex) {
            if (record) {
                // 화면에 보인 안내(BusinessException)는 그 문장만, 그 밖의 예외는 종류 이름만 남긴다.
                // 원문(SQL·테이블·제약 이름 등)은 이벤트 로그를 보는 관리자에게 보이지 않게 서버 로그에만 둔다(2026-11-20 점검 L4)
                String reason = ex instanceof BusinessException ? safeMessage(ex) : exceptionType(ex);
                safeRecord(action, entityType, entityId, withNote(detail, request) + " · " + reason, false);
            }
            throw ex;
        }
    }

    /** 컨트롤러가 처리 중에 넘긴 문구({@link AuditNotes})를 붙인다. 처리가 끝난 뒤에 읽어야 해서 기록할 때 붙인다 */
    private static String withNote(String detail, HttpServletRequest request) {
        String note = AuditNotes.of(request);
        return note == null ? detail : detail + " · " + note;
    }

    /** 요청이 맞은 컨트롤러 경로 패턴(예: /api/employees/{id}/password). 없으면(요청 밖·매핑 전) 디코딩한 주소 */
    private static String patternOf(HttpServletRequest request, String uri) {
        Object pattern = request == null ? null : request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern instanceof String p && p.startsWith("/api/") ? p : uri;
    }

    /**
     * 대상 번호: 경로 변수 중 마지막 숫자 값을 숫자로 풀어 쓴다(0000…02 → "2", 서버가 실제로 처리한 대상과 같다).
     * 숫자 경로 변수가 없으면 예전처럼 주소의 마지막 숫자 칸(길이는 AuditService 가 맞춘다).
     */
    private static String entityIdOf(HttpServletRequest request, String uri) {
        Object vars = request == null ? null : request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String found = null;
        if (vars instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                if (value instanceof String s && !s.isEmpty() && s.chars().allMatch(c -> c >= '0' && c <= '9')) {
                    found = new BigInteger(s).toString();
                }
            }
        }
        return found != null ? found : idOf(uri);
    }

    private static final java.util.Set<String> ACTION_VERBS = java.util.Set.of(
            "approve", "reject", "cancel", "move", "reactivate", "password",
            "grant", "run", "send", "import", "export", "read-all", "register", "sync", "withdraw", "revoke",
            "end-date");

    /**
     * 경로 끝의 행위 동사를 인식해 의미 있는 동작명을 만든다.
     * 예) .../4/cancel → cancel, .../4/cancel/reject → cancel_reject, 없으면 HTTP 메서드.
     */
    private String actionOf(String uri, String httpMethod) {
        String[] parts = uri.split("/");
        if (parts.length == 0) {
            return httpMethod;
        }
        String last = parts[parts.length - 1];
        if (last.isEmpty() || last.matches("\\d+")) {
            return httpMethod;
        }
        if (ACTION_VERBS.contains(last)) {
            String prev = parts.length >= 2 ? parts[parts.length - 2] : "";
            if ("cancel".equals(prev)) {
                return "cancel_" + last; // cancel_approve / cancel_reject
            }
            return last;
        }
        return httpMethod;
    }

    private void safeRecord(String action, String entityType, String entityId,
                            String detail, boolean success) {
        try {
            auditService.record(action, entityType, entityId, detail, success);
        } catch (RuntimeException e) {
            log.error("감사 로그 기록 실패({} {} {}): {}", action, entityType, entityId, e.getMessage());
        }
    }

    private HttpServletRequest currentRequest() {
        var attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes sra) {
            return sra.getRequest();
        }
        return null;
    }

    /** /api/{resource}/... 에서 resource 세그먼트 추출. */
    private static String resourceOf(String uri) {
        String[] parts = uri.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].equals("api")) {
                return parts[i + 1];
            }
        }
        return uri;
    }

    /** 경로에 포함된 숫자 id 추출(마지막 숫자 세그먼트). */
    private static String idOf(String uri) {
        String[] parts = uri.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].matches("\\d+")) {
                return parts[i];
            }
        }
        return null;
    }

    /** 예외 종류 이름(예: DataIntegrityViolationException). 이름 없는 클래스면 전체 이름 */
    private static String exceptionType(Throwable ex) {
        String name = ex.getClass().getSimpleName();
        return name.isEmpty() ? ex.getClass().getName() : name;
    }

    private String safeMessage(Throwable ex) {
        String m = ex.getMessage();
        if (m == null) {
            return "";
        }
        return m.length() > 300 ? m.substring(0, 300) : m;
    }
}
