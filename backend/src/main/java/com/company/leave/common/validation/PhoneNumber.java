package com.company.leave.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 전화번호 칸 형식 검사. 숫자와 하이픈(-)으로 된 국내 번호만 받는다: 휴대폰·지역 번호(010-1234-5678, 02-123-4567,
 * 031-123-4567, 070-1234-5678, 하이픈 없이 01012345678 도 됨)와 대표 번호(1588-1234).
 * <p>null·빈 칸은 통과시킨다(전화번호는 넣지 않아도 된다).
 * <p>왜: 2026-11-05 기능 테스트에서 "abc" 같은 글자도 전화번호로 저장되었다. 그때까지는 30자 이하·한 줄인지만 봤다.
 * <p>오류 문구는 {@code GlobalExceptionHandler} 가 응답 메시지로 그대로 보이고, 사용자 엑셀 일괄 등록의 행 오류에도 같은
 * 문구가 쓰인다. 화면(내 정보) 검사는 frontend/src/lib/phone.ts 에 같은 규칙이 있다. 바꾸면 함께 바꾼다.
 */
@Documented
@Constraint(validatedBy = PhoneNumberValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.TYPE_USE,
        ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface PhoneNumber {

    String message() default "전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
