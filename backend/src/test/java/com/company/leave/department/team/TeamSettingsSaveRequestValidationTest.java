package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 팀 자동 승인 저장 요청(PUT /api/team/settings)의 입력 검사. 부서 목록 안의 빈 칸({@code {"departments":[null]}})과
 * 부서 ID 가 빠진 칸은 저장 전에 400 으로 막는다.
 *
 * <p>근거: docs/decisions/2026-11-19-fable-review.md L3(목록에 붙은 @Valid 는 null 칸을 거르지 않아 TeamService 에서
 * NullPointerException 으로 500 이 났다).
 */
@DisplayName("팀 자동 승인 저장 요청 입력 검사")
class TeamSettingsSaveRequestValidationTest {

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

    // 화면이 보내는 정상 요청까지 막으면 자동 승인을 저장할 수 없다.
    @Test
    @DisplayName("부서 ID가 있는 칸만 보내면 통과한다")
    void acceptsFilledEntries() {
        // given: 부서 하나의 신청·취소 스위치
        TeamDtos.SaveRequest request = new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(10L, true, false)));

        // when & then: 위반 없음
        assertThat(validator.validate(request)).isEmpty();
    }

    // 직접 요청으로 [null] 을 보내면 서비스에서 NullPointerException 이 나 500 과 서버 오류 기록이 남았다(L3).
    @Test
    @DisplayName("부서 목록에 빈 칸이 있으면 막는다")
    void rejectsNullEntry() {
        // given: {"departments":[null]} 와 같은 요청
        TeamDtos.SaveRequest request = new TeamDtos.SaveRequest(Arrays.asList((TeamDtos.DepartmentSwitches) null));

        // when & then: 빈 칸 위반이 나와 컨트롤러가 400 으로 돌려준다
        assertThat(validator.validate(request)).isNotEmpty();
    }

    // 칸 안의 부서 ID 검사(@NotNull)는 목록 칸에 @Valid 를 옮긴 뒤에도 그대로 돌아야 한다.
    @Test
    @DisplayName("부서 ID가 빠진 칸도 막는다")
    void rejectsEntryWithoutDepartmentId() {
        // given: 부서 ID 없이 스위치만 있는 칸
        TeamDtos.SaveRequest request = new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(null, true, true)));

        // when & then: 부서 ID 위반이 나온다
        assertThat(validator.validate(request))
                .extracting(v -> v.getPropertyPath().toString())
                .anyMatch(path -> path.endsWith("departmentId"));
    }
}
