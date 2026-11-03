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
import org.junit.jupiter.api.Test;

/**
 * 보안 점검 L1·L2: 요청 값의 길이·null 검사가 빠져 DB 컬럼 길이에 걸리면 "데이터 제약 조건과 충돌"(409),
 * 목록 안 null 은 500 이 났다. 요청을 받을 때(400) 거르는지 확인한다. 길이는 DB 컬럼 길이와 같다.
 *
 * <p>점검 번호: SEC-L1(길이 검사 누락)·SEC-L2(null·범위로 500), 휴가 사유 200자는 BUG-M1(긴 사유로 알림 문구가 500자를 넘어
 * 처리 전체가 실패). 경계값(딱 한도, 한도+1)을 함께 본다. 근거: docs/decisions/2026-10-14-security-review.md L1·L2, docs/policy/policy-overview.md(사유 200자).
 */
@DisplayName("요청 값 길이·null 검사(DB 컬럼 길이와 같게)")
class RequestLengthValidationTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 2);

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

    // SEC-L1: 금지 기간 이름(단건·여러 기간 묶음)이 길면 409 가 났다. 묶음 요청에도 같은 한도가 걸려야 한다.
    @Test
    @DisplayName("금지 기간 이름은 100자까지다")
    void blackoutNameMax100() {
        // when & then: 단건·묶음 모두 100자는 통과, 101자는 위반
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutRequest(DAY, DAY, "가".repeat(100)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutRequest(DAY, DAY, "가".repeat(101)))).isNotEmpty();
        List<DateSpan> spans = List.of(new DateSpan(DAY, DAY));
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutsRequest(spans, "가".repeat(100)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.BlackoutsRequest(spans, "가".repeat(101)))).isNotEmpty();
    }

    // SEC-L1: 이메일 형식 검사는 통과하면서 255자를 넘는 주소가 있어 409 가 났다. 형식이 맞는 아주 긴 주소로 경계를 본다.
    @Test
    @DisplayName("직원 이메일은 255자까지다")
    void employeeEmailMax255() {
        // given: 형식이 맞는 255자, 256자 이메일
        String ok = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(58) + ".com";
        String tooLong = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(59) + ".com";
        assertThat(ok).hasSize(255);

        // when & then: 직원 등록·수정 모두 255자는 통과, 256자는 위반
        assertThat(validator.validate(create(ok))).isEmpty();
        assertThat(validator.validate(create(tooLong))).isNotEmpty();
        assertThat(validator.validate(update(ok))).isEmpty();
        assertThat(validator.validate(update(tooLong))).isNotEmpty();
    }

    // SEC-L1 함께 맞춤: 규정 이름·휴가 종류 코드도 DB 칸 길이와 같은 한도가 있어야 한다.
    @Test
    @DisplayName("경조사 규정 이름은 60자 휴가 종류 코드는 40자까지다")
    void specialRuleNameMax60AndLeaveTypeCodeMax40() {
        BigDecimal days = new BigDecimal("1");
        // when & then: 이름 60자·코드 40자는 통과, 이름 61자·코드 41자는 위반
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("가".repeat(60), days, "A".repeat(40), 1)))
                .isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("가".repeat(61), days, "ANNUAL", 1)))
                .isNotEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.SpecialRuleRequest("결혼", days, "A".repeat(41), 1)))
                .isNotEmpty();
    }

    // SEC-L1 함께 맞춤: 장기근속 포상 이름도 DB 칸 길이와 같은 60자.
    @Test
    @DisplayName("장기근속 포상 이름은 60자까지다")
    void longServiceAwardNameMax60() {
        BigDecimal days = new BigDecimal("1");
        // when & then: 60자는 통과, 61자는 위반
        assertThat(validator.validate(new PolicyRuleDtos.AwardRuleRequest(5, days, "가".repeat(60)))).isEmpty();
        assertThat(validator.validate(new PolicyRuleDtos.AwardRuleRequest(5, days, "가".repeat(61)))).isNotEmpty();
    }

    // BUG-M1: 사유가 길면 알림 문구(사유+날짜+이름)가 알림 칸 500자를 넘어 반려·취소 처리 전체가 실패했다.
    // 사유를 200자로 줄였고(사용자 결정), 화면에 보일 문구도 함께 확인한다.
    @Test
    @DisplayName("휴가 신청 등록 반려 취소 사유는 200자까지다")
    void leaveReasonsMax200() {
        // given: 200자, 201자 사유
        String ok = "가".repeat(200);
        String tooLong = "가".repeat(201);
        LocalDate day = DAY;

        // when & then: 취소·반려·신청은 200자 통과·201자 위반(반려는 안내 문구까지), HR 등록도 201자 위반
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

    // SEC-L2: 촉진 월 목록에 null 이 있으면 500 이 났다. 요청 검사에서 먼저 400 으로 거른다.
    @Test
    @DisplayName("촉진 발송 시기에 null이 섞이면 요청에서 거른다")
    void promotionTimingsWithNullFailValidation() {
        // when & then: [6, 2] 는 통과, [null, 1] 은 위반
        assertThat(validator.validate(new AutomationController.PromotionRequest(true, List.of(6, 2)))).isEmpty();
        assertThat(validator.validate(new AutomationController.PromotionRequest(true, Arrays.asList(null, 1))))
                .isNotEmpty();
    }

    // SEC-L2: 요청 검사를 거치지 않는 길로 들어와도 정책 객체가 NullPointerException(500) 대신 입력 오류를 낸다.
    @Test
    @DisplayName("촉진 발송 시기에 null이 섞여도 500이 아니라 입력 오류로 알린다")
    void promotionTimingsWithNullGiveInputErrorNot500() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();

        // when & then: null 이 섞인 월 목록은 "1~6개월" 안내가 든 IllegalArgumentException
        assertThatThrownBy(() -> policy.applyAutomation(false, Arrays.asList(null, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1~6개월");
    }

    /** 이메일만 바꾼 직원 등록 요청(나머지는 유효한 값). */
    private static EmployeeRequests.Create create(String email) {
        return new EmployeeRequests.Create(email, "홍길동", null, null, null, DAY, List.of());
    }

    /** 이메일만 바꾼 직원 수정 요청(나머지는 유효한 값). */
    private static EmployeeRequests.Update update(String email) {
        return new EmployeeRequests.Update(email, "홍길동", null, null, null, DAY, List.of());
    }
}
