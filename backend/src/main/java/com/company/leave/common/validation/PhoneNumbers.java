package com.company.leave.common.validation;

/**
 * 전화번호를 저장할 때 쓰는 표준 모양으로 정리한다.
 * <p>{@link PhoneNumber} 검사는 칸마다 하이픈을 따로 생략할 수 있어 "010-11111111", "0101111-1111" 같은 반쯤 하이픈도
 * 통과한다. 검사를 통과한 값을 숫자만 뽑아 아래 모양으로 다시 쓴다.
 * <ul>
 *   <li>02 로 시작: 02-XXX-XXXX(9자리), 02-XXXX-XXXX(10자리)</li>
 *   <li>그 밖의 0 으로 시작: 0XX-XXX-XXXX(10자리), 0XX-XXXX-XXXX(11자리)</li>
 *   <li>1 로 시작하는 대표 번호: 1XXX-XXXX(8자리)</li>
 * </ul>
 * 이 모양에 맞지 않는 자리 수(예: 검사는 통과하는 "05-123-4567")와 검사에 맞지 않는 값은 받은 값을 그대로 둔다.
 * 빈 값은 null(전화번호 없음).
 * 화면 입력 칸의 자동 하이픈(frontend/src/lib/phone.ts {@code formatPhoneInput}·{@code normalizePhone})과 같은 규칙이다.
 */
public final class PhoneNumbers {

    private PhoneNumbers() {
    }

    /** 표준 모양으로 정리한 전화번호. null·빈 값은 null, 모양을 정할 수 없는 자리 수는 받은 값 그대로 */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!PhoneNumberValidator.PATTERN.matcher(value).matches()) {
            return value; // 검사를 거치지 않은 값은 손대지 않는다(정리는 형식이 맞는 번호의 하이픈만 다룬다)
        }
        String digits = value.replaceAll("\\D", "");
        int length = digits.length();
        if (digits.startsWith("02")) {
            if (length == 9) {
                return join(digits, 2, 5);
            }
            if (length == 10) {
                return join(digits, 2, 6);
            }
        } else if (digits.startsWith("0")) {
            if (length == 10) {
                return join(digits, 3, 6);
            }
            if (length == 11) {
                return join(digits, 3, 7);
            }
        } else if (digits.startsWith("1") && length == 8) {
            return digits.substring(0, 4) + "-" + digits.substring(4);
        }
        return value;
    }

    /**
     * 비교용으로 숫자만 뽑은 번호("010-1234-5678" → "01012345678"). 하이픈·공백처럼 숫자가 아닌 글자는 모두 뺀다.
     * null·빈 값이나 숫자가 하나도 없으면 빈 문자열. 전화번호 중복 검사가 이 값으로 같은 번호인지 본다.
     */
    public static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    private static String join(String digits, int first, int second) {
        return digits.substring(0, first) + "-" + digits.substring(first, second) + "-" + digits.substring(second);
    }
}
