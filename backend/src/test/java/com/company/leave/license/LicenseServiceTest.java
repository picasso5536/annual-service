package com.company.leave.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

/**
 * 라이선스 검증과 사용자 정원 검사.
 * 앱에는 벤더 공개 키만 내장되어 있어 테스트에서 "유효한" 라이선스를 발급할 수 없다. 그래서 검증 실패 경로(키 없음·형식 오류·
 * 서명 불일치·파싱 오류)는 실제 문자열로, 정원 검사는 유효 상태를 직접 넣어 확인한다.
 * 근거: docs/operations/LICENSING.md. 정원(maxUsers)은 재직자 수로 세며 관리 계정(admin)은 세지 않는다.
 */
@DisplayName("라이선스 검증")
class LicenseServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    // 키를 넣지 않은 설치는 유효하지 않다고 분명히 알려야 화면이 이유를 보여 줄 수 있다.
    @Test
    @DisplayName("키가 없으면 유효하지 않다")
    void invalidWithoutKey() {
        // given: 키 없이 초기화한 서비스
        LicenseService service = service("");

        // when & then: 유효하지 않고, 이유는 "키가 설정되지 않음", 집행은 켜져 있다
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스 키가 설정되지 않았습니다.");
        assertThat(service.status().enforced()).isTrue();
    }

    // 키는 "내용.서명" 두 부분이다. 조각이 하나거나 셋이면 서명 검사 전에 형식 오류로 끝내야 한다.
    @Test
    @DisplayName("점으로 나뉜 두 부분이 아니면 형식 오류다")
    void formatErrorUnlessTwoDotSeparatedParts() {
        // when & then: 점이 없거나 두 개면 "라이선스 형식 오류"
        assertThat(service("abc").status().reason()).isEqualTo("라이선스 형식 오류");
        assertThat(service("a.b.c").status().reason()).isEqualTo("라이선스 형식 오류");
    }

    // 형식이 맞고 만료일·정원이 그럴듯해도, 내장 공개 키와 짝인 키로 서명하지 않았으면 위조다.
    @Test
    @DisplayName("내장 공개 키와 짝이 아닌 키로 서명하면 위조로 본다")
    void signatureFromNonMatchingKeyIsForged() throws Exception {
        // given: 다른 사람의 키로 서명한 2099년 만료·정원 무제한 라이선스
        KeyPair attacker = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] payload = LicenseCrypto.utf8(
                "{\"id\":\"L-1\",\"licensee\":\"테스트 회사\",\"expiresAt\":\"2099-12-31\",\"maxUsers\":0}");
        String token = LicenseCrypto.b64url(payload) + "."
                + LicenseCrypto.b64url(LicenseCrypto.sign(attacker.getPrivate(), payload));

        // when: 그 키로 초기화한다
        LicenseService service = service(token);

        // then: 유효하지 않고, 이유는 서명 검증 실패다
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("서명 검증 실패(위조 또는 손상)");
    }

    // Base64 로 읽을 수 없는 키에서 예외가 기동을 멈추게 하면 안 된다. 이유를 담은 "유효하지 않음"으로 끝나야 한다.
    @Test
    @DisplayName("Base64가 깨진 키는 파싱 오류로 본다")
    void brokenBase64KeyIsParseError() {
        // given: Base64 가 아닌 글자로 된 키
        LicenseService service = service("@@@.###");

        // when & then: 유효하지 않고 이유는 "라이선스 파싱 오류…"
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).startsWith("라이선스 파싱 오류");
    }

    // 다른 빈이 기동 중 init 보다 먼저 상태를 물어도 NullPointerException 없이 답해야 한다.
    @Test
    @DisplayName("초기화 전에도 상태를 물으면 그때 검사한다")
    void statusQueryBeforeInitChecksThen() {
        // given: init 을 부르지 않은 서비스
        LicenseService service = new LicenseService(objectMapper, "", "");

        // when & then: 그 자리에서 검사해 "키가 설정되지 않음"으로 답한다
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스 키가 설정되지 않았습니다.");
    }

    // 유효하지 않은 상태는 필터가 이미 API 를 막는다. 여기서 정원 오류까지 내면 상태가 꼬인다.
    @Test
    @DisplayName("라이선스가 유효하지 않으면 정원 검사는 하지 않는다")
    void skipsSeatCheckWhenLicenseInvalid() {
        // given: 키 없는(유효하지 않은) 서비스
        LicenseService service = service("");

        // when & then: 재직자가 아주 많아도 정원 오류를 내지 않는다
        assertThatCode(() -> service.checkUserQuota(10_000)).doesNotThrowAnyException();
    }

    // 지금 재직자 수를 받아 한 명 더 만들 수 있는지 본다. 정원 10명이면 9명일 때까지는 추가, 10명이 되면 막는다(경계).
    @Test
    @DisplayName("정원이 있으면 재직자가 정원에 닿는 순간부터 막는다")
    void blocksOnceActiveEmployeesReachSeatLimit() {
        // given: 정원 10명인 유효한 라이선스
        LicenseService service = validService(10);

        // when & then: 재직 9명이면 통과, 10명이면 LICENSE_USER_LIMIT("10명")
        assertThatCode(() -> service.checkUserQuota(9)).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.checkUserQuota(10))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LICENSE_USER_LIMIT);
                    assertThat(ex.getMessage()).contains("10명");
                });
    }

    // 0 을 "0명까지"로 읽으면 무제한 라이선스에서 직원을 한 명도 만들 수 없다. 0 은 제한 없음이다.
    @Test
    @DisplayName("정원이 0이면 제한이 없다")
    void zeroSeatLimitMeansUnlimited() {
        // given: 정원 0(무제한)인 유효한 라이선스
        LicenseService service = validService(0);

        // when & then: 재직자가 아주 많아도 통과하고 라이선스는 유효하다
        assertThatCode(() -> service.checkUserQuota(100_000)).doesNotThrowAnyException();
        assertThat(service.valid()).isTrue();
    }

    // 만료 임박 배너가 이 값(사용처·만료일·남은 날·정원)을 그대로 보여 준다. 만료 상태는 유효하지 않아야 한다.
    @Test
    @DisplayName("유효 상태에는 사용처와 만료일과 남은 날이 담긴다")
    void validStatusIncludesLicenseeExpiryAndDaysLeft() {
        // given: 2027-01-01 만료, 정원 50명 라이선스 내용
        LicensePayload p = new LicensePayload("L-1", "테스트 회사", LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 1, 1), 50, null);

        // when: 남은 날 91일로 유효 상태를 만든다
        LicenseService.LicenseStatus s = LicenseService.LicenseStatus.valid(p, 91);

        // then: 유효·"OK"·사용처·만료일·남은 날·정원이 담기고, 같은 내용의 만료 상태는 유효하지 않다
        assertThat(s.valid()).isTrue();
        assertThat(s.reason()).isEqualTo("OK");
        assertThat(s.licensee()).isEqualTo("테스트 회사");
        assertThat(s.expiresAt()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(s.daysLeft()).isEqualTo(91);
        assertThat(s.maxUsers()).isEqualTo(50);
        assertThat(LicenseService.LicenseStatus.expiredOf(p).reason()).isEqualTo("라이선스가 만료되었습니다.");
        assertThat(LicenseService.LicenseStatus.expiredOf(p).valid()).isFalse();
    }

    // 주어진 키로 서비스를 만들고 기동 때처럼 초기화(검증)한다
    private LicenseService service(String key) {
        LicenseService service = new LicenseService(objectMapper, key, "");
        service.init();
        return service;
    }

    /** 벤더 비공개 키 없이는 유효 라이선스를 만들 수 없어 유효 상태를 직접 넣는다. */
    private LicenseService validService(int maxUsers) {
        LicenseService service = service("");
        LicensePayload p = new LicensePayload("L-1", "테스트 회사", LocalDate.now(), LocalDate.now().plusYears(1),
                maxUsers, null);
        ReflectionTestUtils.setField(service, "status", LicenseService.LicenseStatus.valid(p, 365));
        return service;
    }
}
