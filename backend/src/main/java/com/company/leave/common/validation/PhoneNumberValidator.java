package com.company.leave.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.regex.Pattern;

/**
 * {@link PhoneNumber} 검사: 빈 칸이 아니면 국내 번호 모양(0 으로 시작하는 9~11자리, 또는 1588-1234 같은 대표 번호)이어야 한다.
 * 통과한 값은 저장할 때 {@link PhoneNumbers#normalize} 로 하이픈 위치를 표준 모양으로 정리한다.
 */
public class PhoneNumberValidator implements ConstraintValidator<PhoneNumber, String> {

    /** 0XX-XXX(X)-XXXX(하이픈 생략 가능) 또는 1XXX-XXXX. frontend/src/lib/phone.ts 의 PHONE_PATTERN 과 같다 */
    static final Pattern PATTERN = Pattern.compile("^(0\\d{1,2}-?\\d{3,4}-?\\d{4}|1\\d{3}-?\\d{4})$");

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || value.isBlank() || PATTERN.matcher(value).matches();
    }
}
