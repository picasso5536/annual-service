package com.company.leave.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 한 줄짜리 칸(이름·전화번호·부서명·제목 등)에 줄바꿈·탭 같은 제어 문자가 들어오지 못하게 한다.
 * <p>제어 문자는 {@link Character#isISOControl}(0x00–0x1F, 0x7F–0x9F)다. 보이는 글자(역슬래시 "\t" 두 글자, 한글,
 * 띄어쓰기 등)는 막지 않는다. null 은 통과시킨다(꼭 넣어야 하는지는 {@code @NotBlank} 가 맡는다).
 * <p>왜: 2026-11-03 ZAP 점검에서 직원 이름에 "\r\n" 이 그대로 저장되어, 그 이름으로 만드는 리포트 엑셀 시트 이름이
 * 깨져 내려받기가 계속 500 이었다(docs/decisions/2026-11-03-zap-active-scan.md Z1).
 * <p>오류 문구는 "{label}에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다."이고, {@code GlobalExceptionHandler} 가
 * 이 문구를 응답 메시지로 그대로 보인다(사용자 엑셀 일괄 등록의 행 오류에도 같은 문구).
 */
@Documented
@Constraint(validatedBy = SingleLineValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.TYPE_USE,
        ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface SingleLine {

    /** 오류 문구에 들어갈 칸 이름(예: "이름", "부서명") */
    String label();

    String message() default "{label}에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
