package com.company.leave.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Ed25519 서명·검증과 키·Base64URL 변환. 키는 테스트 안에서 새로 만든다(실제 발급 키를 쓰지 않음).
 * 라이선스 키는 "내용.서명" 모양이며, 앱은 벤더 공개 키로 서명만 검증한다. 내용(사용처·만료일·정원)을 고치거나 다른 키로
 * 서명하면 통과하지 못해야 한다. 근거: docs/operations/LICENSING.md.
 */
@DisplayName("라이선스 서명 유틸")
class LicenseCryptoTest {

    private KeyPair keys;

    // 공통 준비: 테스트마다 새 Ed25519 키 쌍
    @BeforeEach
    void setUp() throws Exception {
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    // 정상 경로: 서명과 검증이 짝을 이루지 않으면 진짜 라이선스도 거부된다. 한글 내용(UTF-8)도 확인한다.
    @Test
    @DisplayName("비공개 키로 서명한 내용은 짝인 공개 키로 검증된다")
    void privateKeySignatureVerifiesWithMatchingPublicKey() {
        // given: 한글이 든 라이선스 내용
        byte[] data = LicenseCrypto.utf8("{\"licensee\":\"테스트 회사\"}");

        // when: 비공개 키로 서명한다
        byte[] sig = LicenseCrypto.sign(keys.getPrivate(), data);

        // then: 짝인 공개 키로 검증된다
        assertThat(LicenseCrypto.verify(keys.getPublic(), data, sig)).isTrue();
    }

    // 정원(maxUsers) 숫자만 바꿔 쓰는 위조를 막는다.
    @Test
    @DisplayName("내용을 한 글자라도 바꾸면 검증에 실패한다")
    void verificationFailsIfContentChangesByOneChar() {
        // given: 정원 10명 내용에 서명한다
        byte[] sig = LicenseCrypto.sign(keys.getPrivate(), LicenseCrypto.utf8("{\"maxUsers\":10}"));

        // when & then: 정원을 99로 바꾼 내용은 같은 서명으로 검증되지 않는다
        assertThat(LicenseCrypto.verify(keys.getPublic(), LicenseCrypto.utf8("{\"maxUsers\":99}"), sig)).isFalse();
    }

    // 누군가 자기 키 쌍으로 라이선스를 만들어도 내장 공개 키로는 통과하지 못해야 한다.
    @Test
    @DisplayName("다른 키로 서명한 내용은 검증에 실패한다")
    void verificationFailsForSignatureFromOtherKey() throws Exception {
        // given: 다른 키 쌍과 내용
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] data = LicenseCrypto.utf8("payload");

        // when: 다른 비공개 키로 서명한다
        byte[] sig = LicenseCrypto.sign(other.getPrivate(), data);

        // then: 우리 공개 키로는 검증되지 않는다
        assertThat(LicenseCrypto.verify(keys.getPublic(), data, sig)).isFalse();
    }

    // 깨진 서명에서 예외가 나면 기동이나 모든 API 가 500 이 된다. "유효하지 않음"으로만 끝나야 한다.
    @Test
    @DisplayName("서명 형식이 깨져 있으면 예외 없이 실패로 본다")
    void malformedSignatureFailsWithoutException() {
        // when & then: 3바이트짜리 엉터리 서명은 예외 없이 false
        assertThat(LicenseCrypto.verify(keys.getPublic(), LicenseCrypto.utf8("payload"), new byte[] {1, 2, 3}))
                .isFalse();
    }

    // 공개 키는 앱에, 비공개 키는 발급 도구에 Base64 문자열로 둔다. 문자열로 내보냈다 읽어도 그대로 쓸 수 있어야 한다.
    @Test
    @DisplayName("Base64로 내보낸 키를 다시 읽어 서명과 검증에 쓸 수 있다")
    void base64ExportedKeysCanBeReadBackForSignAndVerify() {
        // given: 두 키를 Base64 문자열로 내보낸다
        String pub = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        String priv = Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded());
        byte[] data = LicenseCrypto.utf8("payload");

        // when: 문자열에서 읽은 비공개 키로 서명한다
        byte[] sig = LicenseCrypto.sign(LicenseCrypto.privateKeyFromBase64(priv), data);

        // then: 문자열에서 읽은 공개 키로 검증된다
        assertThat(LicenseCrypto.verify(LicenseCrypto.publicKeyFromBase64(pub), data, sig)).isTrue();
    }

    // 키 설정이 잘못됐을 때 원인을 알 수 있는 문구로 실패해야 운영자가 고칠 수 있다.
    @Test
    @DisplayName("잘못된 키 문자열은 읽을 수 없다는 예외를 던진다")
    void invalidKeyStringThrowsUnreadableException() {
        // when & then: 키가 아닌 Base64("not-a-key")는 공개 키·비공개 키 모두 "로드 실패" 예외
        assertThatThrownBy(() -> LicenseCrypto.publicKeyFromBase64("bm90LWEta2V5"))
                .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("공개키 로드 실패");
        assertThatThrownBy(() -> LicenseCrypto.privateKeyFromBase64("bm90LWEta2V5"))
                .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("비공개키 로드 실패");
    }

    // 라이선스 키는 설정 파일·환경 변수에 한 줄로 넣으므로 =, +, / 가 없어야 한다. 0xfb·0xff 는 일반 Base64 라면 + / 가 나오는 값이다.
    @Test
    @DisplayName("Base64URL은 패딩 없이 만들고 되돌리면 원래 값이 된다")
    void base64UrlEncodesWithoutPaddingAndRoundTrips() {
        // given: 일반 Base64 에서 + 와 / 가 나오는 바이트
        byte[] data = {(byte) 0xfb, (byte) 0xff, 0x01};

        // when: Base64URL 로 만든다
        String encoded = LicenseCrypto.b64url(data);

        // then: =, +, / 가 없고, 되돌리면 원래 바이트다
        assertThat(encoded).doesNotContain("=", "+", "/");
        assertThat(LicenseCrypto.b64urlDecode(encoded)).isEqualTo(data);
    }
}
