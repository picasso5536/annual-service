package com.company.leave.common.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.award.dto.AwardDtos;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.department.dto.DepartmentRequests;
import com.company.leave.employee.EmployeeController;
import com.company.leave.employee.EmployeeExcelService;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.dto.LeaveTypeDtos;
import com.company.leave.policy.dto.PolicyRuleDtos;
import com.company.leave.position.PositionDtos;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 한 줄 칸의 제어 문자 막기({@link SingleLine}): 이름·전화번호·부서명·직급명·휴가 종류 이름·코드·포상 항목 이름·설명·규정 이름·
 * 금지 기간 명칭·장기근속 포상 명칭·일정 제목·일정 안내 메일 제목에는 줄바꿈·탭·NULL 같은 제어 문자({@link Character#isISOControl})를 받지 않는다.
 * 보이는 글자(역슬래시 "\t" 두 글자, 한글, 띄어쓰기)는 그대로 받고, 비어 있는지는 @NotBlank 가 맡는다.
 * 요청이 막히면 400 이고, 화면에 보이는 message 가 칸 이름이 든 문장이다.
 * <p>근거: 2026-11-03 ZAP Active Scan Z1(이름에 "\r\n" 저장 → 리포트 엑셀 시트 이름이 깨져 계속 500),
 * docs/decisions/2026-11-03-zap-active-scan.md, docs/policy/policy-overview.md 14장(계정과 보안).
 */
@DisplayName("한 줄 칸 제어 문자 검사")
class SingleLineTest {

    private static final String NAME_MESSAGE = "이름에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 3);

    private static ValidatorFactory factory;
    private static Validator validator;

    /** 컨트롤러의 @Valid 와 같은 Bean Validation 검사기를 한 번 만든다. */
    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    /** 검사기를 닫는다. */
    @AfterAll
    static void tearDown() {
        factory.close();
    }

    // ZAP 이 넣은 값이 CR·LF 였고, 탭·NULL 도 시트 이름·XML 을 깨뜨린다. 하나라도 있으면 거절해야 한다.
    @Test
    @DisplayName("탭 CR LF NULL DEL C1 제어 문자가 있으면 거절한다")
    void rejectsTabCrLfNulDelAndC1Controls() {
        // given: 이름 가운데·끝에 제어 문자가 든 값들
        List<String> bad = List.of("홍\t길동", "홍길동\r", "홍\n길동", "홍\r\n길동", "홍\u0000길동", "홍\u007F길동",
                "홍\u0085길동");

        // when & then: 모두 거절
        for (String name : bad) {
            assertThat(violations(new EmployeeRequests.UpdateMyProfile(name, null)))
                    .as("이름 %s", name.codePoints().mapToObj(Integer::toHexString).toList())
                    .containsExactly(NAME_MESSAGE);
        }
    }

    // 역슬래시와 t 두 글자("\\t")는 눈에 보이는 글자라 이름에 써도 된다. 한글·띄어쓰기·영문·기호도 그대로 받는다.
    @Test
    @DisplayName("보이는 역슬래시 한글 띄어쓰기는 허용한다")
    void allowsVisibleBackslashKoreanAndSpaces() {
        // when & then: 위반 없음
        for (String name : List.of("홍\\t길동", "홍 길동", "Kim Min-su", "김(인턴)", "ㄱ ㅏ")) {
            assertThat(violations(new EmployeeRequests.UpdateMyProfile(name, "010-1234-5678"))).as(name).isEmpty();
        }
    }

    // 필수인지는 @NotBlank 가 맡는다. 선택 칸(전화번호)이 비어 있을 때 이 검사가 따로 오류를 내면 안 된다.
    @Test
    @DisplayName("null 은 통과시킨다")
    void passesNull() {
        // when & then: 검사기 자체도, 선택 칸 전화번호 null 도 통과
        assertThat(new SingleLineValidator().isValid(null, null)).isTrue();
        assertThat(violations(new EmployeeRequests.UpdateMyProfile("홍길동", null))).isEmpty();
    }

    // 직원 이름은 관리자 등록·수정, 본인 프로필 세 곳에서 들어온다. 사원이 본인 이름으로 HR 리포트를 망가뜨릴 수 있었다.
    @Test
    @DisplayName("직원 등록 수정 본인 프로필의 이름과 전화번호 모두 막는다")
    void blocksNameAndPhoneInEmployeeCreateUpdateAndProfile() {
        // given: 이름에 줄바꿈, 전화번호에 탭
        String name = "홍\r\n길동";
        String phone = "010\t1234";

        // when & then: 세 요청 모두 이름·전화번호 두 칸이 걸린다(탭이 든 전화번호는 형식 검사(PhoneNumber)에도 걸린다)
        String phoneMessage = "전화번호에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.";
        String phoneFormat = "전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.";
        assertThat(violations(new EmployeeRequests.Create("a@company.com", name, null, null, phone, DAY, null)))
                .containsExactlyInAnyOrder(NAME_MESSAGE, phoneMessage, phoneFormat);
        assertThat(violations(new EmployeeRequests.Update("a@company.com", name, null, null, phone, DAY, null)))
                .containsExactlyInAnyOrder(NAME_MESSAGE, phoneMessage, phoneFormat);
        assertThat(violations(new EmployeeRequests.UpdateMyProfile(name, phone)))
                .containsExactlyInAnyOrder(NAME_MESSAGE, phoneMessage, phoneFormat);
    }

    // 부서명·직급명·휴가 종류 이름·포상 항목·규정 이름·일정 제목은 모두 화면에서 한 줄 입력이고, 엑셀·메일 제목·목록에 그대로 쓰인다.
    @Test
    @DisplayName("부서 직급 휴가 종류 포상 항목 규정 일정 제목도 한 줄만 받는다")
    void departmentPositionTypeAwardRuleEventTitlesAreSingleLine() {
        // given: 줄바꿈이 든 이름
        String bad = "개발\n팀";
        BigDecimal one = BigDecimal.ONE;

        // when & then: 칸마다 그 칸 이름이 든 문구
        assertThat(violations(new DepartmentRequests.Create(bad, 1L, null))).containsExactly(message("부서명"));
        assertThat(violations(new DepartmentRequests.Update(bad, null))).containsExactly(message("부서명"));
        assertThat(violations(new PositionDtos.Request(bad))).containsExactly(message("직급명"));
        assertThat(violations(new LeaveTypeDtos.Create("CODE", bad, one, true, DayPortion.FULL,
                AnnualDeductionMode.NONE, null, "#000000", null))).containsExactly(message("휴가 종류 이름"));
        assertThat(violations(new LeaveTypeDtos.Update(bad, one, true, DayPortion.FULL,
                AnnualDeductionMode.NONE, null, "#000000", null, true))).containsExactly(message("휴가 종류 이름"));
        assertThat(violations(new AwardDtos.ItemRequest(bad, "설명", one, null))).containsExactly(message("포상 항목 이름"));
        assertThat(violations(new PolicyRuleDtos.SpecialRuleRequest(bad, one, null, null)))
                .containsExactly(message("규정 이름"));
        assertThat(violations(new CalendarDtos.CreateEvent(bad, DAY, DAY, true, CalendarEventScope.COMPANY, null, null)))
                .containsExactly(message("일정 제목"));
    }

    // 2026-11-03 사용자 결정(Z1 열린 항목): 금지 기간 명칭·장기근속 포상 명칭·휴가 종류 코드·포상 항목 설명도 화면에서 한 줄 입력이라
    // 같이 막는다. 설명은 글이지만 화면이 한 줄 입력이고, 목록·신청 화면에 한 줄로 보인다.
    @Test
    @DisplayName("금지 기간 명칭 장기근속 포상 명칭 휴가 종류 코드 포상 항목 설명도 한 줄만 받는다")
    void blackoutServiceAwardTypeCodeAndItemDescAreSingleLine() {
        // given: 탭이 든 값
        String bad = "연말\t결산";
        BigDecimal one = BigDecimal.ONE;
        List<DateSpan> spans = List.of(new DateSpan(DAY, DAY));

        // when & then: 칸마다 그 칸 이름이 든 문구
        assertThat(violations(new PolicyRuleDtos.BlackoutRequest(DAY, DAY, bad))).containsExactly(message("금지 기간 명칭"));
        assertThat(violations(new PolicyRuleDtos.BlackoutsRequest(spans, bad))).containsExactly(message("금지 기간 명칭"));
        assertThat(violations(new PolicyRuleDtos.AwardRuleRequest(5, one, bad)))
                .containsExactly(message("장기근속 포상 명칭"));
        assertThat(violations(new LeaveTypeDtos.Create("CO\nDE", "경조사", one, true, DayPortion.FULL,
                AnnualDeductionMode.NONE, null, "#000000", null))).containsExactly(message("휴가 종류 코드"));
        assertThat(violations(new AwardDtos.ItemRequest("프로젝트 완성", "첫 줄\n둘째 줄", one, null)))
                .containsExactly(message("포상 항목 설명"));
        // then: 선택 칸(장기근속 포상 명칭·포상 항목 설명)은 비워도 된다
        assertThat(violations(new PolicyRuleDtos.AwardRuleRequest(5, one, null))).isEmpty();
        assertThat(violations(new AwardDtos.ItemRequest("프로젝트 완성", null, one, null))).isEmpty();
    }

    // 일정 안내 메일 제목은 사용자가 쓴 그대로 메일 머리글(Subject)에 들어간다. 메일 본문·일정 내용은 여러 줄이 정상이다.
    @Test
    @DisplayName("일정 안내 메일은 제목만 한 줄이고 내용은 여러 줄을 받는다")
    void eventNoticeMailSubjectSingleLineBodyMultiLine() {
        // given: 제목에 줄바꿈이 든 안내, 내용만 여러 줄인 안내
        CalendarDtos.EventNotice badSubject = new CalendarDtos.EventNotice(true, null, "회의\r\nBcc: x@y.z", "본문");
        CalendarDtos.EventNotice multiLineBody = new CalendarDtos.EventNotice(true, null, "회의 안내", "첫 줄\n둘째 줄\t끝");

        // when & then: 제목만 걸린다
        assertThat(violations(badSubject)).containsExactly(message("메일 제목"));
        assertThat(violations(multiLineBody)).isEmpty();
    }

    // 화면은 응답의 error.message 만 띄운다. 기본 "입력값이 올바르지 않습니다."로는 무엇이 틀렸는지 알 수 없으므로
    // 이 검사에 걸리면 칸 이름이 든 문장이 message 로 나와야 하고, 서비스까지 가면 안 된다(본인 프로필 포함).
    @Test
    @DisplayName("직원 이름에 제어 문자를 넣은 요청은 400이고 칸 이름이 든 문장을 보인다")
    void controlCharInNameReturns400WithFieldName() throws Exception {
        // given: 실제 직원 API 컨트롤러와 오류 처리기, 서비스는 가짜
        EmployeeService employeeService = mock(EmployeeService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new EmployeeController(employeeService,
                        mock(EmployeeExcelService.class), mock(SessionTerminator.class), mock(ProtectedExportService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String body = "{\"email\":\"a@company.com\",\"name\":\"홍\\r\\n길동\",\"hireDate\":\"2024-01-02\"}";

        // when & then: 관리자 수정(PUT /api/employees/{id}) 400, INVALID_INPUT, 칸 이름이 든 문장, 칸별 상세
        mvc.perform(put("/api/employees/1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value(NAME_MESSAGE))
                .andExpect(jsonPath("$.error.details.name").value(NAME_MESSAGE));
        // when & then: 본인 프로필(PUT /api/employees/me/profile)도 같다
        mvc.perform(put("/api/employees/me/profile").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"홍\\t길동\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(NAME_MESSAGE));
        // then: 서비스는 불리지 않았다
        verify(employeeService, never()).update(anyLong(), anyLong(), any());
        verify(employeeService, never()).updateMyProfile(anyLong(), any());
    }

    // 다른 검사(빈 이름 등)만 걸리면 예전처럼 일반 문구다. 이번 변경이 모든 검사 오류 문구를 바꾸면 안 된다.
    @Test
    @DisplayName("다른 검사만 걸리면 예전처럼 일반 문구다")
    void otherValidationFailuresKeepGenericMessage() throws Exception {
        // given: 실제 직원 API 컨트롤러와 오류 처리기
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new EmployeeController(mock(EmployeeService.class),
                        mock(EmployeeExcelService.class), mock(SessionTerminator.class), mock(ProtectedExportService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        // when & then: 빈 이름은 400, 일반 문구
        mvc.perform(put("/api/employees/me/profile").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("입력값이 올바르지 않습니다."));
    }

    /** 검사 위반 문구들 */
    private static <T> List<String> violations(T request) {
        Set<ConstraintViolation<T>> found = validator.validate(request);
        return found.stream().map(ConstraintViolation::getMessage).toList();
    }

    /** 칸 이름이 든 오류 문구 */
    private static String message(String label) {
        return label + "에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.";
    }
}
