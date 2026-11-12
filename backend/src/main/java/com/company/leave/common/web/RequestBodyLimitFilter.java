package com.company.leave.common.web;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * 직원 엑셀 가져오기({@link #UPLOAD_PATH}) 말고는 요청 본문을 1MB 까지만 받는다. 넘으면 413 {@link ErrorCode#REQUEST_TOO_LARGE}.
 * <ul>
 *   <li>Content-Length 가 1MB 를 넘으면 본문을 읽기 전에 거절한다</li>
 *   <li>길이를 미리 알리지 않는 요청(chunked)은 읽으면서 세다가 1MB 를 넘는 순간 {@link TooLargeException} 으로 끊는다.
 *       읽는 쪽(JSON 변환 등)에서 난 오류는 GlobalExceptionHandler 가 같은 413 으로 바꾼다</li>
 *   <li>직원 엑셀 가져오기(multipart)만 spring.servlet.multipart 의 5MB/8MB 제한을 따른다. 다른 경로로 보낸 multipart 는
 *       같은 1MB 제한이고, 길이를 알리지 않으면 셀 수 없어 바로 413(2026-10-28 보안 점검 L3)</li>
 *   <li>엑셀 가져오기라도 CSRF 헤더({@link #CSRF_HEADER})가 없으면 다른 경로와 같은 1MB 제한이다(2026-11-12 점검 M2).
 *       헤더가 없으면 CSRF 검사가 {@code _csrf} 파라미터를 찾느라 Tomcat 이 multipart 본문 전체(최대 8MB, 5MB 까지 메모리)를
 *       읽은 뒤에야 403 을 주므로, 로그인하지 않은 사람도 큰 업로드로 서버 메모리를 채울 수 있었다. 화면(axios)은 늘 이 헤더를 보낸다</li>
 * </ul>
 * 로그인 전 요청(로그인·비밀번호 찾기)에도 걸리도록 {@code EncodedPathRejectFilter} 바로 다음, 세션·보안 필터보다 앞에 둔다.
 * 화면이 보내는 JSON 은 길어야 수십 KB 라 1MB 는 넉넉하다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@Component
@RequiredArgsConstructor
public class RequestBodyLimitFilter extends OncePerRequestFilter {

    /** multipart 가 아닌 요청 본문 최대 크기 */
    public static final long MAX_BODY_BYTES = 1024 * 1024;

    /** 1MB 대신 spring.servlet.multipart 제한(5MB/8MB)을 따르는 파일 업로드 경로(직원 엑셀 가져오기) */
    public static final String UPLOAD_PATH = "/api/employees/import";

    /**
     * 화면이 데이터를 바꾸는 요청마다 싣는 CSRF 헤더(XSRF-TOKEN 쿠키 값, {@code api/client.ts}). 값이 맞는지는 Spring Security 가
     * 본다. 여기서는 있는지만 본다: 헤더가 있으면 CSRF 검사는 헤더만 보고 본문을 읽지 않는다.
     */
    public static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        boolean multipart = isMultipart(request);
        if (multipart && isUploadPath(request) && hasCsrfHeader(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        long length = request.getContentLengthLong();
        // multipart 는 서블릿 컨테이너가 원래 요청에서 직접 읽어(getParts) 아래 감싼 요청으로 셀 수 없다.
        // 그래서 업로드 경로가 아닌 multipart 는 길이를 알리지 않으면(chunked) 바로 거절한다(2026-10-28 보안 점검 L3)
        if (length > MAX_BODY_BYTES || (multipart && length < 0)) {
            writeTooLarge(response);
            return;
        }
        filterChain.doFilter(new LimitedRequest(request), response);
    }

    private static boolean isMultipart(HttpServletRequest request) {
        String type = request.getContentType();
        return type != null && type.toLowerCase(Locale.ROOT).startsWith("multipart/");
    }

    /**
     * multipart 를 받는 유일한 곳: 직원 엑셀 가져오기({@code POST /api/employees/import}, EmployeeController).
     * 경로는 {@link RequestPaths#of} 로 본다(인코딩·{@code ;} 우회 방지). 다른 경로의 multipart 는 다른 요청과 같은 1MB 제한
     * (2026-10-28 보안 점검 L3: 전에는 로그인 전 {@code POST /api/auth/login} 등에도 multipart 로 8MB 까지 보낼 수 있었다).
     */
    private static boolean isUploadPath(HttpServletRequest request) {
        return "POST".equalsIgnoreCase(request.getMethod()) && UPLOAD_PATH.equals(RequestPaths.of(request));
    }

    /** CSRF 헤더가 비지 않은 값으로 있는지. 없으면 업로드 경로라도 1MB 제한(2026-11-12 점검 M2) */
    private static boolean hasCsrfHeader(HttpServletRequest request) {
        String token = request.getHeader(CSRF_HEADER);
        return token != null && !token.isBlank();
    }

    private void writeTooLarge(HttpServletResponse response) throws IOException {
        ErrorCode code = ErrorCode.REQUEST_TOO_LARGE;
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(code.name(), code.defaultMessage()));
    }

    /** 원인 사슬에 본문 크기 초과가 있는지(JSON 변환 등이 감싼 경우 포함) */
    public static boolean isTooLarge(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof TooLargeException) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /** 읽은 본문이 {@link #MAX_BODY_BYTES} 를 넘음 */
    public static class TooLargeException extends IOException {
        TooLargeException() {
            super("요청 본문이 " + MAX_BODY_BYTES + "바이트를 넘었습니다.");
        }
    }

    /** 본문을 읽을 때 크기를 세는 요청 */
    private static class LimitedRequest extends HttpServletRequestWrapper {

        private LimitedInputStream stream;

        LimitedRequest(HttpServletRequest request) {
            super(request);
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                stream = new LimitedInputStream(super.getInputStream());
            }
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            Charset charset = encoding != null ? Charset.forName(encoding) : StandardCharsets.UTF_8;
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }

    private static class LimitedInputStream extends ServletInputStream {

        private final ServletInputStream delegate;
        private long count;

        LimitedInputStream(ServletInputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0) {
                add(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = delegate.read(buf, off, len);
            if (n > 0) {
                add(n);
            }
            return n;
        }

        private void add(long n) throws TooLargeException {
            count += n;
            if (count > MAX_BODY_BYTES) {
                throw new TooLargeException();
            }
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            delegate.setReadListener(listener);
        }
    }
}
