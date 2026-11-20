package com.company.leave.common.exception;

import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.validation.PhoneNumber;
import com.company.leave.common.validation.SingleLine;
import com.company.leave.common.web.RequestBodyLimitFilter;
import com.company.leave.leave.domain.LeaveRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.DateTimeException;
import java.util.LinkedHashMap;
import org.apache.tomcat.util.http.InvalidParameterException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 오류 문구가 사용자에게 보여 줄 문장인 검사: 이 검사에 걸리면 기본 문구 대신 그 문장을 message 로 보낸다 */
    private static final java.util.Set<String> USER_SENTENCE_CONSTRAINTS =
            java.util.Set.of(SingleLine.class.getSimpleName(), PhoneNumber.class.getSimpleName());

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException ex) {
        ErrorCode code = ex.getErrorCode();
        return ResponseEntity.status(code.status())
                .body(ApiResponse.error(code.name(), ex.getMessage()));
    }

    /**
     * 요청 본문 검사 실패. 화면은 message 만 보이므로 기본은 "입력값이 올바르지 않습니다."이고, 칸별 문구는 details 에 둔다.
     * 단 한 줄 칸의 줄바꿈·탭({@link SingleLine})은 화면 입력으로는 잘 생기지 않아(붙여넣기·직접 호출) 무엇이 틀렸는지 알기
     * 어렵다. 그 문구는 칸 이름이 든 문장이라 message 로 그대로 보인다(2026-11-03 ZAP Z1).
     * 전화번호 형식({@link PhoneNumber})도 어떻게 고치면 되는지 알려 주는 문장이라 그대로 보인다(2026-11-05).
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        String message = ErrorCode.INVALID_INPUT.defaultMessage();
        boolean sentenceFound = false;
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.putIfAbsent(fe.getField(), fe.getDefaultMessage());
            if (!sentenceFound && USER_SENTENCE_CONSTRAINTS.contains(fe.getCode())
                    && fe.getDefaultMessage() != null) {
                message = fe.getDefaultMessage();
                sentenceFound = true;
            }
        }
        return ResponseEntity.status(ErrorCode.INVALID_INPUT.status())
                .body(ApiResponse.error(
                        ErrorCode.INVALID_INPUT.name(),
                        message,
                        fieldErrors));
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadCredentials(BadCredentialsException ex) {
        ErrorCode code = ErrorCode.INVALID_CREDENTIALS;
        return ResponseEntity.status(code.status())
                .body(ApiResponse.error(code.name(), code.defaultMessage()));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleOptimisticLock(OptimisticLockingFailureException ex) {
        // 같은 휴가 신청을 두 결재자가 동시에 처리하면 늦게 온 쪽(@Version 충돌) → 이미 처리됨(409)
        if (ex instanceof ObjectOptimisticLockingFailureException o
                && LeaveRequest.class.getName().equals(o.getPersistentClassName())) {
            return ResponseEntity.status(ErrorCode.CONFLICT.status())
                    .body(ApiResponse.error(ErrorCode.CONFLICT.name(), "이미 처리된 신청입니다. 목록을 새로고침해 주세요."));
        }
        // 같은 휴직을 두 사람이 동시에 처리(결재·조기 복직·취소)하면 늦게 온 쪽 → 이미 처리됨(409)
        if (ex instanceof ObjectOptimisticLockingFailureException o
                && LeaveOfAbsence.class.getName().equals(o.getPersistentClassName())) {
            return ResponseEntity.status(ErrorCode.CONFLICT.status())
                    .body(ApiResponse.error(ErrorCode.CONFLICT.name(), LeaveOfAbsence.ALREADY_HANDLED));
        }
        // 그 밖의 동시 차감 충돌(잔액 등) → 사용자에게 재시도 유도(409)
        return ResponseEntity.status(ErrorCode.CONFLICT.status())
                .body(ApiResponse.error(ErrorCode.CONFLICT.name(),
                        "다른 요청과 동시에 처리되어 충돌했습니다. 잠시 후 다시 시도하세요."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrity(DataIntegrityViolationException ex) {
        // DB 제약 위반(동시성 레이스 등) → 500 대신 재시도 가능한 409. 원인은 서버 로그로.
        log.warn("Data integrity violation", ex);
        return ResponseEntity.status(ErrorCode.CONFLICT.status())
                .body(ApiResponse.error(ErrorCode.CONFLICT.name(),
                        "데이터 제약 조건과 충돌했습니다. 잠시 후 다시 시도하거나 입력을 확인하세요."));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        ErrorCode code = ErrorCode.FORBIDDEN;
        return ResponseEntity.status(code.status())
                .body(ApiResponse.error(code.name(), code.defaultMessage()));
    }

    /**
     * 브라우저가 먼저 연결을 끊음(실시간 갱신 연결이 열린 탭을 닫거나 숨김 등). 정상적인 끝이고
     * 응답을 받을 곳도 없으므로 오류로 남기지 않는다.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientDisconnected(AsyncRequestNotUsableException ex) {
        log.debug("클라이언트 연결 끊김: {}", ex.getMessage());
    }

    /** 업로드 파일이 너무 큼(엑셀 5MB, 요청 8MB). */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        return error(HttpStatus.CONTENT_TOO_LARGE, ErrorCode.INVALID_INPUT, "파일이 너무 큽니다(최대 5MB). 나눠서 올려 주세요.");
    }

    /** 파일 업로드가 아닌 요청 본문이 1MB 를 넘음(길이를 미리 알리지 않고 보낸 요청을 읽다가 끊음). */
    @ExceptionHandler(RequestBodyLimitFilter.TooLargeException.class)
    public ResponseEntity<ApiResponse<Void>> handleBodyTooLarge() {
        ErrorCode code = ErrorCode.REQUEST_TOO_LARGE;
        return error(code.status(), code, code.defaultMessage());
    }

    /**
     * 요청 형식 오류: 본문 JSON·값 형식·필수 값·범위(@Min 등), 깨진 파일 업로드(boundary 없는 multipart 등),
     * 필수 헤더·쿠키 누락. 사용자 입력 실수이므로 400. 업로드·바인딩 오류는 전에 전체 처리기로 가 500 이었다(오류 분석 M7).
     * 파일 크기 초과(MaxUploadSizeExceededException)는 아래 413 처리기가 먼저 받는다.
     * <p>주소 뒤 조건을 못 읽는 경우(이름 없는 "?=abc" 등)도 같다: Tomcat 11 은 request.getParameter* 를 처음 부를 때
     * {@link InvalidParameterException} 을 감싸지 않고 그대로 던지고, Spring 의 인자 처리도 그대로 넘긴다. 전에는 500 이었다
     * (2026-11-03 ZAP Z2). 다른 예외 안에 들어 오면 {@link #handleUnexpected} 가 원인을 보고 여기로 보낸다.
     */
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, MissingServletRequestPartException.class,
            ConstraintViolationException.class, HandlerMethodValidationException.class,
            MultipartException.class, ServletRequestBindingException.class, InvalidParameterException.class})
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex) {
        // 본문을 읽다가 1MB 를 넘어 끊긴 경우(JSON 변환이 감싸 보낸다)
        if (RequestBodyLimitFilter.isTooLarge(ex)) {
            return handleBodyTooLarge();
        }
        log.debug("잘못된 요청: {}", ex.getMessage());
        return error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_INPUT, "요청 값이 올바르지 않습니다. 입력을 확인해 주세요.");
    }

    /**
     * 날짜 계산 넘침(2026-11-20 점검 L1): 사용자가 보낸 아주 먼 날짜(+999999995-01-01 등)에 서비스가 plusYears·plusMonths 를
     * 하면 {@link DateTimeException} 이 난다. 주소 조건·본문 형식은 맞아 위의 400 목록에 걸리지 않고 500 과 스택 로그가 남았다.
     * 휴직은 서비스가 날짜를 9999년까지로 먼저 막지만, 다른 날짜 입력에도 같은 길이 남지 않게 400 으로 바꾼다.
     * <p>맞바꾼 것: 코드 버그(예: 2월 30일을 만드는 계산)로 난 같은 예외도 400 이 되어 화면은 "입력 오류"를 띄운다. 그래서
     * {@link #handleBadRequest} 의 debug 로그가 아니라 warn 으로 예외 종류와 문구를 한 줄 남겨 운영자가 볼 수 있게 한다
     * (스택은 남기지 않는다: 누구나 반복해 보낼 수 있는 요청이라 로그가 쉽게 불어난다).
     */
    @ExceptionHandler(DateTimeException.class)
    public ResponseEntity<ApiResponse<Void>> handleDateOverflow(DateTimeException ex) {
        // 문구에 사용자가 보낸 글자가 들어갈 수 있어(DateTimeParseException) 줄바꿈 등 제어 문자는 바꿔 한 줄로 남긴다
        String message = String.valueOf(ex.getMessage()).replaceAll("\\p{Cntrl}", "?");
        log.warn("날짜 계산 실패(400 으로 응답): {}: {}", ex.getClass().getSimpleName(), message);
        return error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_INPUT, "요청 값이 올바르지 않습니다. 입력을 확인해 주세요.");
    }

    /** 없는 주소(404)·지원하지 않는 방식(405)·형식(406·415). */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception ex) {
        return error(HttpStatus.NOT_FOUND, ErrorCode.INVALID_INPUT, "요청한 주소를 찾을 수 없습니다.");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethod(HttpRequestMethodNotSupportedException ex) {
        return error(HttpStatus.METHOD_NOT_ALLOWED, ErrorCode.INVALID_INPUT, "지원하지 않는 요청 방식입니다.");
    }

    @ExceptionHandler({HttpMediaTypeNotAcceptableException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<Void> handleMediaType(Exception ex) {
        // 응답 형식을 맞출 수 없는 경우라 본문 없이 상태만
        return ResponseEntity.status(ex instanceof HttpMediaTypeNotAcceptableException
                ? HttpStatus.NOT_ACCEPTABLE : HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
    }

    private static ResponseEntity<ApiResponse<Void>> error(HttpStatus status, ErrorCode code, String message) {
        return ResponseEntity.status(status).body(ApiResponse.error(code.name(), message));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        if (causedByInvalidParameter(ex)) {
            return handleBadRequest(ex);
        }
        log.error("Unhandled exception", ex);
        ErrorCode code = ErrorCode.INTERNAL_ERROR;
        return ResponseEntity.status(code.status())
                .body(ApiResponse.error(code.name(), code.defaultMessage()));
    }

    /** 원인을 따라가다 주소 조건 읽기 실패(Tomcat InvalidParameterException)가 있는지. 원인이 돌고 돌아도 20단계에서 멈춘다. */
    private static boolean causedByInvalidParameter(Throwable ex) {
        Throwable t = ex.getCause();
        for (int depth = 0; t != null && depth < 20; depth++, t = t.getCause()) {
            if (t instanceof InvalidParameterException) {
                return true;
            }
        }
        return false;
    }
}
