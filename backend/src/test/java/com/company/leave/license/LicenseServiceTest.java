package com.company.leave.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * 라이선스 검증과 사용자 정원 검사.
 * 앱에는 벤더 공개 키만 내장되어 있어 테스트에서 "유효한" 라이선스를 발급할 수 없다. 그래서 검증 실패 경로(키 없음·형식 오류·
 * 서명 불일치)는 실제 문자열로, 유효·만료·정원·내용 형식 오류는 테스트가 만든 키 쌍과 고정 시계를 넣은 서비스로 확인한다.
 * 상태 조회({@code GET /api/license})는 로그인 없이 열려 있어 사유에 예외 문장이나 발급 host 를 넣지 않는다(2026-11-17 사용자 결정).
 * 설치처: 라이선스에 host 가 있으면 서버 LICENSE_HOST 가 같아야 하고 비어 있어도 불일치, host 가 없는 라이선스는 어디서나 유효
 * (2026-11-17 사용자 결정, 전에는 어느 한쪽이 비면 검사하지 않았다).
 * 근거: docs/operations/LICENSING.md. 정원(maxUsers)은 재직자 수로 세며 관리 계정(admin)은 세지 않는다.
 * 만료는 기동 때 한 번이 아니라 물을 때마다 오늘(서울 날짜)과 비교한다(2026-11-16 사용자 결정).
 */
@DisplayName("라이선스 검증")
class LicenseServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 테스트가 서명하는 벤더 키 쌍(앱 내장 키 대신 서비스에 공개 키를 넣는다) */
    private final KeyPair vendor = newKeyPair();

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

    // Base64 로 읽을 수 없는 키에서 예외가 기동을 멈추게 하면 안 된다. 또 상태 조회는 로그인 없이 열려 있으므로
    // 예외 문장(키 조각·내부 정보)을 사유에 붙이지 않고 "라이선스 형식 오류"만 보여야 한다(2026-11-17 사용자 결정).
    @Test
    @DisplayName("Base64가 깨진 키는 예외 문장 없이 형식 오류로만 알린다")
    void brokenBase64KeyIsFormatErrorWithoutExceptionText() {
        // given: Base64 가 아닌 글자로 된 키
        LicenseService service = service("@@@.###");

        // when & then: 유효하지 않고 사유는 정확히 "라이선스 형식 오류"(Base64 예외 문장이 붙지 않음)
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스 형식 오류");
    }

    // 서명은 맞아도 내용이 JSON 이 아니면 JSON 읽기 예외가 난다. 그 문장에는 내용 일부가 들어갈 수 있어 공개 사유에 넣지 않는다.
    @Test
    @DisplayName("서명은 맞지만 내용을 읽을 수 없는 키도 형식 오류로만 알린다")
    void unreadablePayloadIsFormatErrorWithoutExceptionText() {
        // given: 테스트 벤더 키로 서명한, JSON 이 아닌 내용
        LicenseService service = signedService("not-json secret-fragment", "", Clock.system(SEOUL));

        // when & then: 유효하지 않고 사유는 "라이선스 형식 오류"뿐, 내용 조각은 보이지 않는다
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스 형식 오류");
        assertThat(service.status().reason()).doesNotContain("secret-fragment");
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

    // 서버가 몇 달씩 켜져 있어도 만료일이 지나면 바로 막혀야 한다. 예전에는 기동 때 계산한 상태를 재시작까지 써서 만료가 무시됐다.
    @Test
    @DisplayName("켜져 있는 동안 만료일이 지나면 다음 확인부터 유효하지 않다")
    void expiresWhileRunningWithoutRestart() {
        // given: 2026-12-31 까지 유효한 라이선스, 서버는 만료 전날 서울 23:59 에 켜져 있다
        MutableClock clock = new MutableClock(seoul(2026, 12, 31, 23, 59));
        LicenseService service = signedService(LocalDate.of(2026, 12, 31), 0, clock);
        assertThat(service.valid()).isTrue();

        // when: 재시작 없이 서울 날짜가 2027-01-01 로 넘어간다
        clock.set(seoul(2027, 1, 1, 0, 0));

        // then: 같은 서비스가 이제 유효하지 않고, 사유는 만료다(필터는 valid() 로 막고 status() 로 사유를 보인다)
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스가 만료되었습니다.");
        assertThat(service.status().expiresAt()).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    // 만료일은 "이 날짜까지 유효"다. 만료일 당일에 막으면 하루를 덜 쓰게 된다(경계).
    @Test
    @DisplayName("만료일 당일까지는 유효하고 남은 날은 0이다")
    void validOnExpiryDayWithZeroDaysLeft() {
        // given: 2026-12-31 만료, 지금은 서울 2026-12-31 오후
        LicenseService service = signedService(LocalDate.of(2026, 12, 31), 0,
                new MutableClock(seoul(2026, 12, 31, 15, 0)));

        // when & then: 아직 유효하고 남은 날 0
        assertThat(service.valid()).isTrue();
        assertThat(service.status().daysLeft()).isZero();
    }

    // 만료 임박 배너가 남은 날을 보여 준다. 기동 때 값이 그대로 남으면 배너 숫자가 줄지 않는다.
    @Test
    @DisplayName("남은 날은 물을 때마다 오늘 기준으로 줄어든다")
    void daysLeftCountsDownWhileRunning() {
        // given: 2026-12-31 만료, 지금은 서울 2026-12-01
        MutableClock clock = new MutableClock(seoul(2026, 12, 1, 9, 0));
        LicenseService service = signedService(LocalDate.of(2026, 12, 31), 0, clock);
        assertThat(service.status().daysLeft()).isEqualTo(30);

        // when: 재시작 없이 열흘이 지난다
        clock.set(seoul(2026, 12, 11, 9, 0));

        // then: 남은 날 20일
        assertThat(service.status().daysLeft()).isEqualTo(20);
    }

    // 날짜 판단은 서울 날짜다. 서버 시계가 UTC 라도 서울에서 새날이 되면(UTC 전날 15:00) 만료로 본다.
    @Test
    @DisplayName("만료는 서울 날짜로 판단한다")
    void expiryUsesSeoulDate() {
        // given: 2026-12-31 만료, 지금은 UTC 2026-12-31 15:30 = 서울 2027-01-01 00:30
        LicenseService service = signedService(LocalDate.of(2026, 12, 31), 0,
                new MutableClock(Instant.parse("2026-12-31T15:30:00Z")));

        // when & then: 서울 기준 다음 날이라 만료
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스가 만료되었습니다.");
    }

    // 만료된 라이선스로 정원 오류를 내면 화면에 엉뚱한 이유가 보인다. 만료 뒤에는 정원 검사를 하지 않는다(필터가 이미 막는다).
    @Test
    @DisplayName("켜져 있는 동안 만료되면 정원 검사도 하지 않는다")
    void skipsSeatCheckAfterExpiryWhileRunning() {
        // given: 정원 10명, 2026-12-31 만료 라이선스가 만료 뒤 날짜에 있다
        MutableClock clock = new MutableClock(seoul(2026, 12, 31, 12, 0));
        LicenseService service = signedService(LocalDate.of(2026, 12, 31), 10, clock);
        clock.set(seoul(2027, 1, 2, 12, 0));

        // when & then: 재직 10명이어도 정원 오류를 내지 않는다
        assertThatCode(() -> service.checkUserQuota(10)).doesNotThrowAnyException();
    }

    // 발급 때 정한 설치처와 서버 설정이 같으면 유효하다. .env 에 대문자나 앞뒤 공백이 섞여도 같은 곳으로 본다.
    @Test
    @DisplayName("라이선스 설치처와 서버 LICENSE_HOST 가 같으면 대소문자·앞뒤 공백과 상관없이 유효하다")
    void validWhenServerHostMatchesLicenseHostIgnoringCaseAndSpaces() {
        // given: 설치처 leave.example.com 으로 발급한 라이선스
        String payload = payloadJson(LocalDate.now(SEOUL).plusYears(1), 0, "leave.example.com");

        // when & then: 서버 값이 같거나 대소문자·공백만 다르면 유효
        assertThat(signedService(payload, "leave.example.com", Clock.system(SEOUL)).valid()).isTrue();
        assertThat(signedService(payload, "  LEAVE.Example.COM ", Clock.system(SEOUL)).valid()).isTrue();
    }

    // 예전에는 서버 LICENSE_HOST 를 비우면 설치처 검사를 건너뛰어, 다른 회사 서버에 키만 옮겨 넣어도 쓸 수 있었다(2026-11-17 사용자 결정으로 막음).
    @Test
    @DisplayName("라이선스에 설치처가 있는데 서버 LICENSE_HOST 가 비어 있으면 불일치다")
    void emptyServerHostIsMismatchWhenLicenseHasHost() {
        // given: 설치처 leave.example.com 으로 발급한 라이선스, 서버 LICENSE_HOST 는 비어 있음(공백만인 경우 포함)
        String payload = payloadJson(LocalDate.now(SEOUL).plusYears(1), 0, "leave.example.com");

        // when: 서버 값 없이 기동한다
        LicenseService empty = signedService(payload, "", Clock.system(SEOUL));
        LicenseService blank = signedService(payload, "   ", Clock.system(SEOUL));

        // then: 둘 다 유효하지 않고 사유는 설치처 불일치
        assertThat(empty.valid()).isFalse();
        assertThat(empty.status().reason()).isEqualTo(LicenseService.HOST_MISMATCH_REASON);
        assertThat(blank.valid()).isFalse();
    }

    // 상태 조회는 로그인 없이 열려 있다. 사유에 발급 host 를 넣으면 아무나 그 값을 알아내 LICENSE_HOST 에 적을 수 있다.
    @Test
    @DisplayName("설치처가 다르면 유효하지 않고 공개 사유에는 할 일만 있고 발급 host 값은 없다")
    void hostMismatchReasonTellsWhatToDoWithoutLicenseHost() {
        // given: 설치처 leave.example.com 으로 발급한 라이선스를 다른 서버(other.example.com)에 넣었다
        String payload = payloadJson(LocalDate.now(SEOUL).plusYears(1), 0, "leave.example.com");
        LicenseService service = signedService(payload, "other.example.com", Clock.system(SEOUL));

        // when: 상태를 묻는다
        LicenseService.LicenseStatus status = service.status();

        // then: 유효하지 않고, 사유는 LICENSE_HOST 를 고치라는 안내뿐이며 발급 host 값은 들어 있지 않다
        assertThat(status.valid()).isFalse();
        assertThat(status.reason())
                .isEqualTo("설치처(host) 불일치: 서버 .env 의 LICENSE_HOST 를 라이선스 발급 때 받은 설치처 값으로 적으세요")
                .doesNotContain("leave.example.com");
    }

    // 발급처가 설치처를 정하지 않은 키는 어느 서버에서나 쓰라는 뜻이다. 서버 값이 있든 없든 유효해야 한다.
    @Test
    @DisplayName("라이선스에 설치처가 없으면 서버 LICENSE_HOST 와 상관없이 유효하다")
    void licenseWithoutHostIsValidOnAnyServer() {
        // given: 설치처 없이 발급한 라이선스
        String payload = payloadJson(LocalDate.now(SEOUL).plusYears(1), 0, null);

        // when & then: 서버 값이 비어 있어도, 아무 값이어도 유효
        assertThat(signedService(payload, "", Clock.system(SEOUL)).valid()).isTrue();
        assertThat(signedService(payload, "anything.example.com", Clock.system(SEOUL)).valid()).isTrue();
    }

    // 만료와 설치처 불일치가 겹치면 만료를 먼저 보인다(재발급이 먼저라서). 설치처 규칙을 바꾸면서 이 순서가 바뀌지 않게 한다.
    @Test
    @DisplayName("만료와 설치처 불일치가 겹치면 사유는 만료다")
    void expiryReasonWinsOverHostMismatch() {
        // given: 2026-12-31 만료, 설치처 leave.example.com, 서버 LICENSE_HOST 는 비어 있고 오늘은 2027-01-02
        String payload = payloadJson(LocalDate.of(2026, 12, 31), 0, "leave.example.com");
        LicenseService service = signedService(payload, "", new MutableClock(seoul(2027, 1, 2, 9, 0)));

        // when & then: 유효하지 않고 사유는 만료
        assertThat(service.valid()).isFalse();
        assertThat(service.status().reason()).isEqualTo("라이선스가 만료되었습니다.");
    }

    // 주어진 키로 서비스를 만들고 기동 때처럼 초기화(검증)한다
    private LicenseService service(String key) {
        LicenseService service = new LicenseService(objectMapper, key, "");
        service.init();
        return service;
    }

    /** 정원 maxUsers, 1년 뒤 만료인 유효한 라이선스(테스트 벤더 키로 서명). */
    private LicenseService validService(int maxUsers) {
        return signedService(LocalDate.now(SEOUL).plusYears(1), maxUsers, Clock.system(SEOUL));
    }

    /** 테스트 벤더 키로 서명한 라이선스 키(설치처 없음)를 넣고, 그 공개 키와 시계로 초기화한 서비스. */
    private LicenseService signedService(LocalDate expiresAt, int maxUsers, Clock clock) {
        return signedService(payloadJson(expiresAt, maxUsers, null), "", clock);
    }

    /** 라이선스 내용 JSON. host 가 null 이면 설치처 칸을 넣지 않는다. */
    private static String payloadJson(LocalDate expiresAt, int maxUsers, String host) {
        return "{\"id\":\"L-1\",\"licensee\":\"테스트 회사\",\"issuedAt\":\"2026-01-01\","
                + "\"expiresAt\":\"" + expiresAt + "\",\"maxUsers\":" + maxUsers
                + (host != null ? ",\"host\":\"" + host + "\"" : "") + "}";
    }

    /** 주어진 내용을 테스트 벤더 키로 서명해 넣고, 서버 설치처 설정(serverHost)·공개 키·시계로 초기화한 서비스. */
    private LicenseService signedService(String payloadJson, String serverHost, Clock clock) {
        byte[] payload = LicenseCrypto.utf8(payloadJson);
        String token = LicenseCrypto.b64url(payload) + "."
                + LicenseCrypto.b64url(LicenseCrypto.sign(vendor.getPrivate(), payload));
        String publicKey = Base64.getEncoder().encodeToString(vendor.getPublic().getEncoded());
        LicenseService service = new LicenseService(objectMapper, token, serverHost, publicKey, clock);
        service.init();
        return service;
    }

    private static Instant seoul(int year, int month, int day, int hour, int minute) {
        return ZonedDateTime.of(year, month, day, hour, minute, 0, 0, SEOUL).toInstant();
    }

    private static KeyPair newKeyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 테스트 중에 시각을 옮길 수 있는 시계(서버가 켜진 채 날짜가 바뀌는 상황). */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return SEOUL;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
