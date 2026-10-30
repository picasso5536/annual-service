package com.company.leave.employee.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.crypto.BlindIndex;
import com.company.leave.common.crypto.CryptoProperties;
import com.company.leave.common.crypto.DataKeys;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 이메일 지문(email_hash) 채우기: 직원을 저장·수정하기 직전에 이메일로 지문을 다시 만든다.
 * 로그인·중복 검사가 이 칸으로 찾으므로 이메일과 어긋나면 로그인하지 못한다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md "암호화하는 칸"의 employees.email.
 */
@DisplayName("이메일 지문 채우기")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeEmailHashListenerTest {

    private static final String KEY = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final BlindIndex blindIndex = new BlindIndex(new DataKeys(new CryptoProperties(KEY)));
    private final EmployeeEmailHashListener listener = new EmployeeEmailHashListener(blindIndex);

    // 새 직원: 만드는 쪽(사용자 관리·엑셀 가져오기·초기 관리자)이 지문을 따로 챙기지 않아도 저장 전에 채워진다
    @Test
    void 처음_저장할_때_이메일로_지문을_만든다() {
        // given: 지문이 없는 새 직원
        Employee employee = Employee.builder().email("Hong@Company.com").passwordHash("h").name("홍길동")
                .hireDate(LocalDate.of(2024, 1, 2)).build();

        // when: 저장 직전
        listener.fill(employee);

        // then: 소문자 이메일의 지문
        assertThat(employee.getEmailHash()).isEqualTo(blindIndex.email("hong@company.com"));
    }

    // 이메일을 바꾸면 지문도 바뀌어야 새 이메일로 로그인된다(옛 이메일로는 안 된다)
    @Test
    void 이메일을_바꾸면_수정_저장_직전에_지문도_바뀐다() {
        // given: 저장된 직원의 이메일을 바꾼다
        Employee employee = Employee.builder().email("old@company.com").passwordHash("h").name("홍길동")
                .hireDate(LocalDate.of(2024, 1, 2)).build();
        listener.fill(employee);
        employee.changeEmail("new@company.com");

        // when: 수정 저장 직전
        listener.fill(employee);

        // then: 새 이메일의 지문
        assertThat(employee.getEmailHash()).isEqualTo(blindIndex.email("new@company.com"))
                .isNotEqualTo(blindIndex.email("old@company.com"));
    }
}
