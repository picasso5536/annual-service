package com.company.leave.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 서비스가 요청의 결과를 자기 이벤트 로그 줄로 이미 남겼음을 요청 속성으로 표시한다.
 * 표시가 있으면 {@link AuditAspect} 는 그 요청이 성공했을 때 일반 요청 줄(예: "취소 요청 · 휴가 취소")을 쓰지 않는다.
 * 요청이 실패하면 표시와 상관없이 실패 줄을 남긴다.
 * <p>강제 취소(휴가, 확정 휴직)와 자가 승인(휴가, 휴직, 포상)이 쓴다: 예를 들어 서비스 줄 "강제 취소: 요약 / 사유" 와
 * 요청 줄 "휴가 취소", 서비스 줄 "자가 승인: 요약" 과 요청 줄 "휴가 승인" 이 같은 일을 두 번 적었다.
 * 서비스 줄이 실제로 저장된 뒤(커밋 뒤, {@link AuditService#record} 가 true 를 돌려준 때만)에 표시해야, 롤백되거나
 * 저장이 실패한 처리에서 요청 줄까지 빠지는 일이 없다.
 */
public final class AuditRequestLine {

    /** 요청 속성 이름 */
    static final String ATTRIBUTE = AuditRequestLine.class.getName() + ".replaced";

    private AuditRequestLine() {
    }

    /** 지금 요청의 성공 줄을 서비스 줄로 대신한다고 표시한다. 요청 밖(예약 작업 등)이면 아무것도 하지 않는다. */
    public static void replacedByService() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            attrs.setAttribute(ATTRIBUTE, Boolean.TRUE, RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** 서비스가 이 요청의 결과 줄을 이미 남겼는지 */
    public static boolean isReplaced(HttpServletRequest request) {
        return request != null && Boolean.TRUE.equals(request.getAttribute(ATTRIBUTE));
    }
}
