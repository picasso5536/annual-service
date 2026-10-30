package com.company.leave.audit;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 컨트롤러가 이벤트 로그 "상세"에 덧붙일 문구를 요청 속성으로 넘긴다. {@link AuditAspect} 는 요청이 끝난 뒤(성공·실패 모두)
 * 상세 설명 뒤에 " · 문구"로 붙인다.
 * <p>엑셀 내려받기(POST)가 쓴다: 사유·비밀번호 받는 사람·조회 조건. 예전 GET 내려받기는 주소의 조회 조건을 붙였는데,
 * 사유는 개인정보일 수 있어 주소에 넣지 않고 본문으로 받으므로 이 길로 넘긴다(2026-10-30). 비밀번호는 절대 넣지 않는다.
 */
public final class AuditNotes {

    /** 요청 속성 이름 */
    static final String ATTRIBUTE = AuditNotes.class.getName() + ".note";
    private static final String SEPARATOR = " · ";

    private AuditNotes() {
    }

    /** 문구 하나를 덧붙인다(앞서 붙인 문구 뒤에 " · " 로). 빈 문구는 무시한다. */
    public static void add(HttpServletRequest request, String note) {
        if (request == null || note == null || note.isBlank()) {
            return;
        }
        Object prev = request.getAttribute(ATTRIBUTE);
        request.setAttribute(ATTRIBUTE, prev instanceof String p && !p.isEmpty() ? p + SEPARATOR + note : note);
    }

    /** 지금까지 붙인 문구. 없으면 null */
    public static String of(HttpServletRequest request) {
        Object note = request == null ? null : request.getAttribute(ATTRIBUTE);
        return note instanceof String s && !s.isEmpty() ? s : null;
    }
}
