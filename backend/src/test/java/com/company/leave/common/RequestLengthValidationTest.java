package com.company.leave.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.batch.AutomationController;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.dto.PolicyRuleDtos;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 보안 점검 L1·L2: 요청 값의 길이·null 검사가 빠져 DB 컬럼 길이에 걸리면 "데이터 제약 조건과 충돌"(409),
 * 목록 안 null 은 500 이 났다. 요청을 받을 때(400) 거르는지 확인한다. 길이는 DB 컬럼 길이와 같다.
 */
@DisplayName("요청 값 길이·null 검사(DB 컬럼 길이와 같게)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestLengthValidationTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 2);

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    void 금지_기간_이름은_100자까지다() {
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutRequest(DAY, DAY, "가".repeat(100)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutRequest(DAY, DAY, "가".repeat(101)))).isNotEmpty();
        List<DateSpan> spans = List.of(new DateSpan(DAY, DAY));
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutsRequest(spans, "가".repeat(100)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutsRequest(spans, "가".repeat(101)))).isNotEmpty();
    }

    @Test
    void 직원_이메일은_255자까지다() {
        String ok = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(58) + ".com";
        String tooLong = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(59) + ".com";
        assertThat(ok).hasSize(255);

        assertThat(validator.validate(create(ok))).isEmpty();
        assertThat(validator.validate(create(tooLong))).isNotEmpty();
        assertThat(validator.validate(update(ok))).isEmpty();
        assertThat(validator.validate(update(tooLong))).isNotEmpty();
    }

    @Test
    void 경조사_규정_이름은_60자_휴가_종류_코드는_40자까지다() {
        BigDecimal days = new BigDecimal("1");
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("가".repeat(60), days, "A".repeat(40), 1)))
                .isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("가".repeat(61), days, "ANNUAL", 1)))
                .isNotEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("결혼", days, "A".repeat(41), 1)))
                .isNotEmpty();
    }

    @Test
    void 장기근속_포상_이름은_60자까지다() {
        BigDecimal days = new BigDecimal("1");
        assertThat(validator.validate(new PolicyRuleDtos.AwardRuleRequest(5, days, "가".repeat(60)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.AwardRuleRequest(5, days, "가".repeat(61)))).isNotEmpty();
    }

    @Test
    void 휴가_신청_등록_반려_취소_사유는_200자까지다() {
        String ok = "가".repeat(200);
        String tooLong = "가".repeat(201);
        LocalDate day = DAY;

        assertThat(validator.validate(new LeaveRequestDtos.CancelRequest(ok))).isEmpty();
        assertThat(validator.validate(new LeaveRequestDtos.CancelRequest(tooLong))).isNotEmpty();
        assertThat(validator.validate(new LeaveRequestDtos.Reject(ok))).isEmpty();
        assertThat(validator.validate(new LeaveRequestDtos.Reject(tooLong)))
                .extracting(v -> v.getMessage()).containsExactly("사유는 200자까지 쓸 수 있습니다.");
        assertThat(validator.validate(new LeaveRequestDtos.Create(1L, day, day, ok))).isEmpty();
        assertThat(validator.validate(new LeaveRequestDtos.Create(1L, day, day, tooLong))).isNotEmpty();
        assertThat(validator.validate(new LeaveRequestDtos.Register(1L, 1L, day, day, tooLong, null, null)))
                .isNotEmpty();
    }

    @Test
    void 촉진_발송_시기에_null이_섞이면_요청에서_거른다() {
        assertThat(validator.validate(new AutomationController.PromotionRequest(true, List.of(6, 2)))).isEmpty();
        assertThat(validator.validate(new AutomationController.PromotionRequest(true, Arrays.asList(null, 1))))
                .isNotEmpty();
    }

    @Test
    void 촉진_발송_시기에_null이_섞여도_500이_아니라_입력_오류로_알린다() {
        LeavePolicy policy = LeavePolicy.createDefault();

        assertThatThrownBy(() -> policy.applyAutomation(false, Arrays.asList(null, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1~6개월");
    }

    private static EmployeeRequests.Create create(String email) {
        return new EmployeeRequests.Create(email, "홍길동", null, null, null, DAY, Role.EMPLOYEE);
    }

    private static EmployeeRequests.Update update(String email) {
        return new EmployeeRequests.Update(email, "홍길동", null, null, null, DAY, Role.EMPLOYEE);
    }
}
