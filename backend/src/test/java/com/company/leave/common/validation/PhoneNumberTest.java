package com.company.leave.common.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.EmployeeController;
import com.company.leave.employee.EmployeeExcelService;
import com.company.leave.employee.EmployeeService;
import com.company.leave.excel.ProtectedExportService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 전화번호 형식 검사({@link PhoneNumber}): 직원 등록·수정·본인 프로필·엑셀 일괄 등록의 전화번호는 국내 번호 모양
 * (0 으로 시작, 하이픈 생략 가능, 또는 1588-1234 같은 대표 번호)만 받고, 비워 두는 것은 괜찮다.
 * 걸리면 400 이고 화면에 보이는 message 가 고칠 방법이 든 문장이다.
 * <p>근거: 2026-11-05 기능 테스트(아무 글자나 전화번호로 저장됨). 화면 규칙은 frontend/src/lib/phone.ts.
 */
@DisplayName("전화번호 형식 검사")
class PhoneNumberTest {

    // 안내 문장은 하이픈 있는 모양과 없는 모양을 함께 보인다. 하이픈 있는 예만 보이면 하이픈 없이는 안 되는 줄 안다(UI 테스트 S03-04)
    private static final String MESSAGE ="전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.";

    private final PhoneNumberValidator validator = new PhoneNumberValidator();

    // 휴대폰·서울·지역·인터넷 전화·대표 번호를 모두 쓴다. 하이픈을 빼고 적는 사람도 많다.
    @Test
    @DisplayName("휴대폰 지역 번호 대표 번호와 하이픈 없는 번호와 빈 칸은 받는다")
    void acceptsMobileAreaRepresentativeNumbersAndBlank() {
        // when & then: 흔히 쓰는 모양과 빈 값은 모두 통과
        for (String ok : new String[] {"010-1234-5678", "01012345678", "02-123-4567", "031-1234-5678",
                "070-1234-5678", "1588-1234", "", " ", null}) {
            assertThat(validator.isValid(ok, null)).as(ok).isTrue();
        }
    }

    // 2026-11-05 테스트에서 "abc" 가 저장되었다. 글자·자리 수가 모자란 번호·국제 표기는 막는다.
    @Test
    @DisplayName("글자나 자리 수가 맞지 않는 번호는 거절한다")
    void rejectsLettersAndWrongDigitCounts() {
        // when & then: 글자, 짧은 번호, 0 으로 시작하지 않는 번호, 괄호·공백 표기는 거절
        for (String bad : new String[] {"abc", "010-12-345", "12345", "010 1234 5678", "(02)123-4567",
                "+82-10-1234-5678", "010-1234-56789"}) {
            assertThat(validator.isValid(bad, null)).as(bad).isFalse();
        }
    }

    // 화면은 error.message 만 띄운다. 일반 문구로는 무엇을 고쳐야 할지 알 수 없어 형식 안내 문장이 나와야 한다.
    @Test
    @DisplayName("형식이 틀린 전화번호로 저장하면 400이고 형식 안내 문장을 보인다")
    void wrongPhoneReturns400WithFormatSentence() throws Exception {
        // given: 실제 직원 API 컨트롤러와 오류 처리기, 서비스는 가짜
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new EmployeeController(mock(EmployeeService.class),
                        mock(EmployeeExcelService.class), mock(SessionTerminator.class), mock(ProtectedExportService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        // when & then: 본인 프로필 전화번호 "abc" 는 400, 형식 안내 문장
        mvc.perform(put("/api/employees/me/profile").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"홍길동\",\"phone\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value(MESSAGE));
    }
}
