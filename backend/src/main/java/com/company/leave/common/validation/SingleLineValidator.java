package com.company.leave.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** {@link SingleLine} 검사: 제어 문자({@link Character#isISOControl})가 하나라도 있으면 거절, null 은 통과. */
public class SingleLineValidator implements ConstraintValidator<SingleLine, CharSequence> {

    @Override
    public boolean isValid(CharSequence value, ConstraintValidatorContext context) {
        return value == null || value.chars().noneMatch(Character::isISOControl);
    }

    /**
     * 제어 문자(0x00–0x1F, 0x7F–0x9F)를 지운 값. 검사가 생기기 전에 저장된 옛 값을 엑셀 시트 이름 등에 쓸 때 쓴다
     * (DB 값은 그대로 둔다). null 은 null.
     */
    public static String withoutControlChars(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(value.length());
        value.codePoints().filter(c -> !Character.isISOControl(c)).forEach(sb::appendCodePoint);
        return sb.toString();
    }
}
