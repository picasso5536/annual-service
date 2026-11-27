package com.company.leave.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 애플리케이션 전역 오류 코드.
 */
public enum ErrorCode {

    // 공통
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    CONFLICT(HttpStatus.CONFLICT, "요청이 현재 상태와 충돌합니다."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),
    /** 파일 업로드가 아닌 요청 본문이 1MB 를 넘음({@link com.company.leave.common.web.RequestBodyLimitFilter}) */
    REQUEST_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "요청이 너무 큽니다. 입력한 내용을 줄여 다시 시도해 주세요."),

    // 인증/인가
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    ACCOUNT_INACTIVE(HttpStatus.FORBIDDEN, "비활성화된 계정입니다."),
    TOO_MANY_LOGIN_ATTEMPTS(HttpStatus.TOO_MANY_REQUESTS,
            "로그인 시도가 너무 많습니다. 잠시 후 다시 시도하세요."),
    PASSWORD_CHANGE_REQUIRED(HttpStatus.FORBIDDEN, "비밀번호를 변경한 뒤 이용할 수 있습니다."),
    /** 처음 설치한 관리 전용 계정(아이디 admin)이 첫 로그인 변경을 마치기 전(2026-11-12). AccountStateFilter 가 쓴다 */
    INITIAL_ACCOUNT_CHANGE_REQUIRED(HttpStatus.FORBIDDEN, "처음 관리 계정의 아이디와 비밀번호를 바꾼 뒤 이용할 수 있습니다."),
    /** 로그인된 사용자의 입력 오류라 401(세션 없음)이 아닌 400. */
    CURRENT_PASSWORD_MISMATCH(HttpStatus.BAD_REQUEST, "현재 비밀번호가 올바르지 않습니다."),
    HOLIDAY_SYNC_FAILED(HttpStatus.BAD_GATEWAY, "공휴일 동기화에 실패했습니다. 잠시 후 다시 시도하세요."),
    // 400: 로그인 없이 쓰는 재설정 화면에서 401(→ 로그인 화면 이동)과 구분
    PASSWORD_RESET_TOKEN_INVALID(HttpStatus.BAD_REQUEST,
            "링크가 만료되었거나 이미 사용되었습니다. 비밀번호 찾기를 다시 요청하세요."),

    // 사용자
    EMPLOYEE_NOT_FOUND(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."),
    EMAIL_DUPLICATED(HttpStatus.CONFLICT, "이미 사용 중인 이메일입니다."),
    PHONE_DUPLICATED(HttpStatus.CONFLICT, "이미 다른 사용자가 쓰고 있는 전화번호입니다."),
    SYSTEM_ADMIN_ROLE_RESTRICTED(HttpStatus.BAD_REQUEST,
            "시스템 관리자 권한은 관리 전용 계정에만 부여할 수 있습니다."),
    SYSTEM_ACCOUNT_ROLE_IMMUTABLE(HttpStatus.BAD_REQUEST,
            "관리 전용 계정의 권한은 변경할 수 없습니다."),
    SYSTEM_ACCOUNT_CANNOT_RESIGN(HttpStatus.BAD_REQUEST,
            "관리 전용 계정은 퇴사 처리할 수 없습니다."),
    SELF_RESIGN_NOT_ALLOWED(HttpStatus.BAD_REQUEST,
            "본인은 퇴사 처리할 수 없습니다. 다른 관리자에게 요청하세요."),
    SELF_ROLE_CHANGE_NOT_ALLOWED(HttpStatus.BAD_REQUEST,
            "인사관리자 권한을 스스로 박탈할 순 없습니다. 인사관리자에 대한 권한 수정이 필요하다면 시스템관리자에게 문의하세요."),
    SYSTEM_ACCOUNT_EDIT_FORBIDDEN(HttpStatus.FORBIDDEN,
            "시스템 관리자 계정은 시스템 관리자만 수정할 수 있습니다."),

    // 부서
    DEPARTMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "부서를 찾을 수 없습니다."),
    DEPARTMENT_HAS_CHILDREN(HttpStatus.CONFLICT, "하위 부서가 있어 삭제할 수 없습니다."),
    DEPARTMENT_HAS_MEMBERS(HttpStatus.CONFLICT, "퇴사자를 포함한 소속 사용자가 있어 부서를 삭제할 수 없습니다. 사용자 관리에서 사용자를 다른 부서로 옮긴 뒤 다시 시도해 주세요."),
    DEPARTMENT_CYCLE(HttpStatus.BAD_REQUEST, "부서를 자신의 하위로 이동할 수 없습니다."),
    DEPARTMENT_PARENT_REQUIRED(HttpStatus.BAD_REQUEST, "최상위 부서는 하나만 둘 수 있습니다. 상위 부서를 골라 주세요."),
    DEPARTMENT_LEAD_EXISTS(HttpStatus.CONFLICT, "이 부서에는 이미 팀장이 있습니다. 한 부서에는 팀장을 한 명만 둘 수 있습니다."),

    // 정책
    POLICY_NOT_FOUND(HttpStatus.NOT_FOUND, "연차 정책을 찾을 수 없습니다."),

    // 휴가
    LEAVE_TYPE_NOT_FOUND(HttpStatus.NOT_FOUND, "휴가 종류를 찾을 수 없습니다."),
    LEAVE_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "휴가 신청을 찾을 수 없습니다."),
    LEAVE_BALANCE_NOT_FOUND(HttpStatus.NOT_FOUND, "연차 잔액 정보를 찾을 수 없습니다."),
    INSUFFICIENT_LEAVE_BALANCE(HttpStatus.CONFLICT, "잔여 연차가 부족합니다."),
    LEAVE_DATE_OVERLAP(HttpStatus.CONFLICT, "이미 신청된 기간과 겹칩니다."),
    LEAVE_INVALID_PERIOD(HttpStatus.BAD_REQUEST, "휴가 기간이 올바르지 않습니다."),
    LEAVE_DATE_TOO_FAR(HttpStatus.BAD_REQUEST, "신청할 수 있는 연차 기간을 넘었습니다."),
    LEAVE_NOT_PENDING(HttpStatus.CONFLICT, "대기 상태의 신청만 처리할 수 있습니다."),
    LEAVE_ALREADY_STARTED(HttpStatus.CONFLICT, "이미 시작된 휴가는 취소할 수 없습니다."),
    LEAVE_NO_APPROVAL_PERMISSION(HttpStatus.FORBIDDEN, "해당 신청을 결재할 권한이 없습니다."),
    LEAVE_MIN_ADVANCE(HttpStatus.BAD_REQUEST, "사전 신청 기한을 지켜야 합니다."),
    LEAVE_MAX_CONSECUTIVE(HttpStatus.BAD_REQUEST, "최대 연속 사용일을 초과했습니다."),
    LEAVE_BLACKOUT(HttpStatus.CONFLICT, "연차 사용이 제한된 기간입니다."),
    LEAVE_ANNUAL_NOT_EXHAUSTED(HttpStatus.CONFLICT, "잔여 연차를 먼저 사용해야 신청할 수 있습니다."),
    LEAVE_PENDING_ANNUAL_EXISTS(HttpStatus.CONFLICT, "결재 대기 중인 연차 신청이 있어 신청할 수 없습니다."),
    LEAVE_TYPE_DISABLED(HttpStatus.BAD_REQUEST, "현재 정책에서 사용할 수 없는 휴가 종류입니다."),
    LEAVE_SPECIAL_RULE_INVALID(HttpStatus.BAD_REQUEST, "규정(사유)을 올바르게 선택해 주세요."),
    LEAVE_SPECIAL_RULE_EXCEEDED(HttpStatus.BAD_REQUEST, "규정 일수를 넘겨 신청할 수 없습니다."),
    LEAVE_SPECIAL_RULE_LIMIT(HttpStatus.BAD_REQUEST, "규정의 연간 사용 횟수를 넘겨 신청할 수 없습니다."),
    LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED(HttpStatus.BAD_REQUEST,
            "연간 사용 횟수나 당겨쓰기 한도를 넘는 등록입니다. 확인한 뒤 다시 등록해 주세요."),

    // 휴직(2026-11-17, docs/decisions/2026-11-17-leave-of-absence.md)
    ABSENCE_NOT_FOUND(HttpStatus.NOT_FOUND, "휴직 기록을 찾을 수 없습니다."),
    ABSENCE_TYPE_NOT_FOUND(HttpStatus.NOT_FOUND, "휴직 종류를 찾을 수 없습니다."),
    ABSENCE_INVALID_PERIOD(HttpStatus.BAD_REQUEST, "휴직 기간이 올바르지 않습니다."),
    ABSENCE_MAX_PERIOD_EXCEEDED(HttpStatus.BAD_REQUEST, "휴직 종류의 최대 기간을 넘었습니다."),
    ABSENCE_REASON_REQUIRED(HttpStatus.BAD_REQUEST, "사유를 입력해 주세요."),
    ABSENCE_OVERLAP(HttpStatus.CONFLICT, "이미 신청했거나 확정된 휴직 기간과 겹칩니다."),
    ABSENCE_INVALID_STATE(HttpStatus.CONFLICT, "이미 처리된 휴직입니다. 화면을 새로고침해 주세요."),
    ABSENCE_NO_APPROVAL_PERMISSION(HttpStatus.FORBIDDEN, "해당 휴직 신청을 결재할 권한이 없습니다."),
    /**
     * 휴직 중(확정된 휴직 기간 안) 로그인·화면 사용 거부(결정 7). 실제 안내는 휴직 기간을 넣은 문장
     * ({@code AbsenceStatusLookup.blockedMessage}). 로그인은 비밀번호가 맞을 때만 이 코드가 나간다(틀리면 평소 로그인 실패)
     */
    ABSENCE_LOGIN_BLOCKED(HttpStatus.FORBIDDEN, "휴직 기간에는 이용할 수 없습니다. 인사관리자에게 문의하세요."),

    // 캘린더
    CALENDAR_EVENT_NOT_FOUND(HttpStatus.NOT_FOUND, "캘린더 일정을 찾을 수 없습니다."),

    // 백업
    BACKUP_IN_PROGRESS(HttpStatus.CONFLICT, "백업이 진행 중입니다. 끝난 뒤 다시 시도하세요."),
    BACKUP_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "백업에 실패했습니다."),
    BACKUP_NOT_FOUND(HttpStatus.NOT_FOUND, "백업 파일을 찾을 수 없습니다."),
    BACKUP_INVALID_NAME(HttpStatus.BAD_REQUEST, "백업 파일 이름이 올바르지 않습니다."),
    BACKUP_INVALID_FILE(HttpStatus.BAD_REQUEST, "백업 파일이 손상되었거나 올바른 백업 파일이 아닙니다."),
    BACKUP_CHECKSUM_MISMATCH(HttpStatus.BAD_REQUEST,
            "백업 파일이 손상되었거나 바뀌었습니다(체크섬이 백업 정보 파일과 다릅니다)."),
    BACKUP_NEWER_VERSION(HttpStatus.CONFLICT, "이 백업은 더 새 버전의 앱에서 만들어졌습니다. 앱을 먼저 업데이트하세요."),
    BACKUP_RESTORE_CONFIRM_REQUIRED(HttpStatus.BAD_REQUEST, "확인 문구 \"복원\"을 입력해야 복원할 수 있습니다."),
    BACKUP_RESTORE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "복원에 실패했습니다."),
    MAINTENANCE(HttpStatus.SERVICE_UNAVAILABLE, "시스템 점검 중입니다. 잠시 후 다시 접속해 주세요."),

    // 엑셀 내려받기(비밀번호를 건 파일, 2026-10-30)
    /** 비밀번호 메일을 보내지 못함: 파일도 내려보내지 않는다(비밀번호를 알 길이 없는 파일이 된다) */
    EXPORT_MAIL_FAILED(HttpStatus.BAD_GATEWAY,
            "비밀번호 메일을 보내지 못해 파일을 내려보내지 않았습니다. 메일 서버 상태를 확인한 뒤 다시 시도해 주세요."),

    // 라이선스
    LICENSE_INVALID(HttpStatus.FORBIDDEN, "유효한 라이선스가 없습니다. 관리자에게 문의하세요."),
    LICENSE_USER_LIMIT(HttpStatus.CONFLICT, "라이선스 최대 사용자 수에 도달했습니다.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultMessage() {
        return message;
    }
}
