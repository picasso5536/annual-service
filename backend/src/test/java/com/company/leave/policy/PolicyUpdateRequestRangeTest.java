package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.dto.PolicyDtos;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연차 정책 저장 요청(PUT /api/policy)의 숫자 칸 범위. 기본 연차·가산량은 0~99.5일, 상한은 15~99.5일(근로기준법 제60조의 15일,
 * 2026-11-17 사용자 결정), 사전 신청·연속 사용 한도는
 * 0~365일, 가산 주기는 1~50년, 팀 최소 보류 인원은 0~999명, 1년 미만 월차 상한(화면에서 숨긴 칸)은 0~11일이다.
 * 범위를 벗어나면 저장 전에 400 으로 막고 칸마다 한국어 안내를 준다. 화면(PolicyPage POLICY_RANGES)과 같은 범위다.
 *
 * <p>규칙 출처: docs/decisions/2026-10-28-security-review.md L2(음수·아주 큰 값이 저장되고, 1000 이상은 DB NUMERIC(4,1)에
 * 걸려 409 "데이터 제약 조건과 충돌"이 났다). 경계값(딱 한도, 한도+0.5 또는 +1, 음수)을 함께 본다.
 */
@DisplayName("연차 정책 저장: 숫자 칸 범위")
class PolicyUpdateRequestRangeTest {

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

    // 화면에서 숨긴 칸(월차 켜짐·상한 11, 반차·예약 켜짐)은 저장된 값을 그대로 보낸다. 기본값이 막히면 정책 저장이 아예 안 된다.
    @Test
    @DisplayName("기본 정책 값은 그대로 통과한다")
    void defaultPolicyValuesPass() {
        // given: 근로기준법 기본값(기본 15 · 주기 2년 · 가산 1 · 상한 25, 월차 11, 반차·예약 켜짐)
        Fields baseFields = new Fields();

        // when & then: 위반 없음
        assertThat(validator.validate(baseFields.build())).isEmpty();
    }

    // 기본 연차·가산량은 0~99.5 범위다. 딱 0 과 99.5 는 통과해야 한다(0 = 가산 없음 등 실제로 쓰는 값).
    @Test
    @DisplayName("기본 연차와 가산량은 0과 99점5까지 받는다")
    void dayFieldsAccept0To99Point5() {
        // when & then: 두 칸 모두 0, 99.5 통과(상한은 15·99.5)
        assertThat(validator.validate(new Fields().base("0").increment("0").max("15").build())).isEmpty();
        assertThat(validator.validate(new Fields().base("99.5").increment("99.5").max("99.5").build())).isEmpty();
    }

    // 상한을 15일 아래로 두면 1년 이상 근속자에게 법정 15일(근로기준법 제60조)보다 적게 준다. 딱 15 는 통과, 14.5 부터 막는다.
    @Test
    @DisplayName("상한은 15일부터 받고 그 아래는 막는다")
    void maxAnnualDaysStartsAt15() {
        // when & then: 15 는 통과
        assertThat(validator.validate(new Fields().max("15").build())).isEmpty();
        // when & then: 14.5·0 은 안내
        assertThat(messages(new Fields().max("14.5"))).containsExactly("상한(최대 연차)은 15~99.5일 사이로 정해 주세요.");
        assertThat(messages(new Fields().max("0"))).containsExactly("상한(최대 연차)은 15~99.5일 사이로 정해 주세요.");
    }

    // L2: 음수·99.5 초과가 저장되던 칸. 한도 바로 위(100)와 음수(-0.5)를 칸마다 본다.
    @Test
    @DisplayName("일수 칸은 음수와 99점5 초과를 막고 칸마다 안내한다")
    void dayFieldsRejectNegativeAndOver99Point5PerField() {
        // when & then: 기본 연차
        assertThat(messages(new Fields().base("100"))).containsExactly("기본 연차는 0~99.5일 사이로 정해 주세요.");
        assertThat(messages(new Fields().base("-0.5"))).containsExactly("기본 연차는 0~99.5일 사이로 정해 주세요.");
        // when & then: 가산량
        assertThat(messages(new Fields().increment("100"))).containsExactly("가산량은 0~99.5일 사이로 정해 주세요.");
        assertThat(messages(new Fields().increment("-1"))).containsExactly("가산량은 0~99.5일 사이로 정해 주세요.");
        // when & then: 상한
        assertThat(messages(new Fields().max("1000"))).containsExactly("상한(최대 연차)은 15~99.5일 사이로 정해 주세요.");
        assertThat(messages(new Fields().max("-0.5"))).containsExactly("상한(최대 연차)은 15~99.5일 사이로 정해 주세요.");
    }

    // 사전 신청·연속 사용 한도는 "며칠"이라 1년(365)이 상한이다. 0 은 "제한 없음"이라 꼭 통과해야 한다.
    @Test
    @DisplayName("사전 신청과 연속 사용 한도는 0부터 365일까지다")
    void advanceNoticeAndConsecutiveLimitRange0To365() {
        // when & then: 0·365 통과
        assertThat(validator.validate(new Fields().advance(0).consecutive(0).build())).isEmpty();
        assertThat(validator.validate(new Fields().advance(365).consecutive(365).build())).isEmpty();
        // when & then: 366·음수는 칸마다 안내
        assertThat(messages(new Fields().advance(366))).containsExactly("최소 며칠 전까지 신청은 0~365일 사이로 정해 주세요.");
        assertThat(messages(new Fields().advance(-1))).containsExactly("최소 며칠 전까지 신청은 0~365일 사이로 정해 주세요.");
        assertThat(messages(new Fields().consecutive(366))).containsExactly("연속 사용 한도는 0~365일 사이로 정해 주세요.");
        assertThat(messages(new Fields().consecutive(-1))).containsExactly("연속 사용 한도는 0~365일 사이로 정해 주세요.");
    }

    // 가산 주기 0 년은 나눗셈 주기가 없어지므로 1 이 하한(예전부터), 상한 50년을 새로 둔다.
    @Test
    @DisplayName("가산 주기는 1년부터 50년까지다")
    void incrementCycleRange1To50Years() {
        // when & then: 1·50 통과, 0·51 은 안내
        assertThat(validator.validate(new Fields().step(1).build())).isEmpty();
        assertThat(validator.validate(new Fields().step(50).build())).isEmpty();
        assertThat(messages(new Fields().step(0))).containsExactly("가산 주기는 1~50년 사이로 정해 주세요.");
        assertThat(messages(new Fields().step(51))).containsExactly("가산 주기는 1~50년 사이로 정해 주세요.");
    }

    // 팀 최소 보류 인원은 사람 수라 0(제한 없음)~999명. 음수는 의미가 없다.
    @Test
    @DisplayName("팀 최소 보류 인원은 0명부터 999명까지다")
    void teamMinimumStaffRange0To999() {
        // when & then: 0·999 통과, 1000·음수는 안내
        assertThat(validator.validate(new Fields().staff(0).build())).isEmpty();
        assertThat(validator.validate(new Fields().staff(999).build())).isEmpty();
        assertThat(messages(new Fields().staff(1000))).containsExactly("팀 최소 보류 인원은 0~999명 사이로 정해 주세요.");
        assertThat(messages(new Fields().staff(-1))).containsExactly("팀 최소 보류 인원은 0~999명 사이로 정해 주세요.");
    }

    // 1년 미만 월차 상한은 화면에서 숨겼지만 요청으로는 보낼 수 있다. 법정 최대 11일(기본값)이 상한이다.
    @Test
    @DisplayName("숨긴 월차 상한도 0일부터 11일까지만 받는다")
    void hiddenMonthlyLeaveCapRange0To11() {
        // when & then: 0·11 통과, 12·음수는 안내
        assertThat(validator.validate(new Fields().monthly(0).build())).isEmpty();
        assertThat(validator.validate(new Fields().monthly(11).build())).isEmpty();
        assertThat(messages(new Fields().monthly(12))).containsExactly("1년 미만 월차 상한은 0~11일 사이로 정해 주세요.");
        assertThat(messages(new Fields().monthly(-1))).containsExactly("1년 미만 월차 상한은 0~11일 사이로 정해 주세요.");
    }

    // 일수 칸은 비울 수 없다(예전부터 @NotNull). 비우면 무엇을 채워야 하는지 알려 준다.
    @Test
    @DisplayName("일수 칸을 비우면 입력하라고 안내한다")
    void blankDayFieldAsksForInput() {
        // when & then: 기본 연차 없음
        assertThat(messages(new Fields().base(null))).containsExactly("기본 연차를 입력해 주세요.");
    }

    // --- helpers ---

    private static Set<String> messages(Fields f) {
        Set<ConstraintViolation<PolicyDtos.UpdateRequest>> v = validator.validate(f.build());
        return v.stream().map(ConstraintViolation::getMessage).collect(java.util.stream.Collectors.toSet());
    }

    /** 정책 저장 요청 값(기본은 근로기준법 기본값). 바꿀 칸만 고친다 */
    private static final class Fields {
        private String base = "15";
        private int step = 2;
        private String increment = "1";
        private String max = "25";
        private int monthly = 11;
        private int staff = 0;
        private int advance = 0;
        private int consecutive = 0;

        Fields base(String v) { base = v; return this; }
        Fields step(int v) { step = v; return this; }
        Fields increment(String v) { increment = v; return this; }
        Fields max(String v) { max = v; return this; }
        Fields monthly(int v) { monthly = v; return this; }
        Fields staff(int v) { staff = v; return this; }
        Fields advance(int v) { advance = v; return this; }
        Fields consecutive(int v) { consecutive = v; return this; }

        PolicyDtos.UpdateRequest build() {
            return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, decimal(base), step, decimal(increment),
                    decimal(max), true, monthly, false, true, false, staff, advance, consecutive, true,
                    BlackoutConflictMode.KEEP_APPROVED, "01:00", new BigDecimal("5"));
        }

        private static BigDecimal decimal(String v) {
            return v == null ? null : new BigDecimal(v);
        }
    }
}
