package com.company.leave.auth.password;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.Locale;

/**
 * 직원이 직접 정하는 새 비밀번호의 규칙(내 비밀번호 변경·재설정 링크). 이미 쓰고 있는 비밀번호는 다시 검사하지 않는다.
 * KISA 패스워드 기준(개인정보 안전성 확보조치 해설서)을 따른다.
 * <ul>
 *   <li>영문 대문자·영문 소문자·숫자·특수문자(키보드의 ASCII 기호)만 쓸 수 있다. 한글·공백 등은 막는다</li>
 *   <li>네 종류 중 3종류 이상이면 8자 이상, 2종류면 10자 이상. 1종류(같은 문자 반복 포함)는 막는다</li>
 *   <li>72자 이하(BCrypt 가 72바이트까지만 받는다. 허용 문자가 모두 1바이트라 72자 = 72바이트)</li>
 *   <li>아이디(이메일 앞부분, 3자 이상일 때) 포함 금지(대소문자 무시)</li>
 * </ul>
 * 화면(passwordSchema.ts)도 같은 규칙으로 먼저 막는다.
 */
public final class PasswordPolicy {

    static final int MIN_LENGTH = 8;
    /** 2종류만 섞었을 때의 최소 길이(3종류 이상이면 {@link #MIN_LENGTH}) */
    static final int MIN_LENGTH_TWO_KINDS = 10;
    static final int MAX_LENGTH = 72;
    /** 아이디가 이보다 짧으면 포함 검사를 하지 않는다(한두 글자 아이디가 흔한 글자를 막지 않게) */
    static final int MIN_ID_LENGTH_TO_CHECK = 3;

    private PasswordPolicy() {
    }

    /** 규칙에 맞지 않으면 이유를 담은 BusinessException(INVALID_INPUT). loginId: 그 직원의 이메일(관리 계정은 아이디) */
    public static void check(String password, String loginId) {
        String problem = problem(password, loginId);
        if (problem != null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, problem);
        }
    }

    /** 규칙에 맞지 않는 이유(사용자에게 보여 줄 문장), 맞으면 null */
    static String problem(String password, String loginId) {
        if (password == null || password.isEmpty()) {
            return "비밀번호는 " + MIN_LENGTH + "자 이상이어야 합니다.";
        }
        boolean upper = false;
        boolean lower = false;
        boolean digit = false;
        boolean special = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                upper = true;
            } else if (c >= 'a' && c <= 'z') {
                lower = true;
            } else if (c >= '0' && c <= '9') {
                digit = true;
            } else if (c >= '!' && c <= '~') {
                special = true;
            } else {
                return "비밀번호에는 영문·숫자·특수문자만 쓸 수 있습니다(한글·공백은 쓸 수 없습니다).";
            }
        }
        int length = password.length();
        if (length < MIN_LENGTH) {
            return "비밀번호는 " + MIN_LENGTH + "자 이상이어야 합니다.";
        }
        if (length > MAX_LENGTH) {
            return "비밀번호가 너무 깁니다. " + MAX_LENGTH + "자까지 쓸 수 있습니다.";
        }
        int kinds = (upper ? 1 : 0) + (lower ? 1 : 0) + (digit ? 1 : 0) + (special ? 1 : 0);
        if (kinds < 2) {
            return "영문 대문자, 영문 소문자, 숫자, 특수문자 중 2종류 이상을 섞어 주세요.";
        }
        if (kinds == 2 && length < MIN_LENGTH_TWO_KINDS) {
            return "2종류만 섞으면 " + MIN_LENGTH_TWO_KINDS + "자 이상이어야 합니다. 3종류 이상 섞으면 "
                    + MIN_LENGTH + "자부터 쓸 수 있습니다.";
        }
        String id = localPart(loginId);
        if (id.length() >= MIN_ID_LENGTH_TO_CHECK && password.toLowerCase(Locale.ROOT).contains(id)) {
            return "비밀번호에 아이디(이메일 @ 앞부분)를 넣을 수 없습니다.";
        }
        return null;
    }

    private static String localPart(String loginId) {
        if (loginId == null) {
            return "";
        }
        int at = loginId.indexOf('@');
        return (at >= 0 ? loginId.substring(0, at) : loginId).trim().toLowerCase(Locale.ROOT);
    }
}
