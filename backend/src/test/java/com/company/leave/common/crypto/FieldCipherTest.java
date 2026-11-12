package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 개인정보 칸 암호화(AES-256-GCM): 저장 모양("v1:" + Base64), 매번 다른 암호문, 위변조·다른 키·평문 거부, NULL 유지.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md, 개발자 문서 auth-security.md 5-1장.
 */
@DisplayName("개인정보 칸 암호화")
class FieldCipherTest {

    private static final String OTHER_KEY = "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100";

    private final FieldCipher cipher = cipherWith(DataKeysTest.KEY);

    // 기본: 화면에 다시 보여 줘야 하므로 한글·특수문자·빈 문자열까지 그대로 돌아와야 한다
    @Test
    @DisplayName("암호화한 값을 풀면 원래 값이 된다")
    void decryptReturnsOriginalValue() {
        // given: 한글·이모지·줄바꿈이 섞인 사유, 빈 문자열
        String reason = "병원 진료 (내과) 😷\n오후 반차";

        // when & then: 그대로 돌아온다
        assertThat(cipher.decrypt(cipher.encrypt(reason))).isEqualTo(reason);
        assertThat(cipher.decrypt(cipher.encrypt(""))).isEmpty();
    }

    // 비어 있는 전화번호 같은 칸은 NULL 그대로 둔다(빈 값을 암호문으로 바꾸면 "있음"처럼 보인다)
    @Test
    @DisplayName("NULL 은 NULL 그대로 둔다")
    void keepsNullAsNull() {
        // when & then: 양쪽 모두 NULL
        assertThat(cipher.encrypt(null)).isNull();
        assertThat(cipher.decrypt(null)).isNull();
    }

    // DB 에는 키 버전이 붙은 암호문만 있어야 하고 원문 글자가 보이면 안 된다
    @Test
    @DisplayName("저장 모양은 키 버전 v1 과 Base64 이고 원문이 보이지 않는다")
    void storedFormIsV1PrefixAndBase64WithoutPlaintext() {
        // given: 이름
        String name = "홍길동";

        // when: 암호화
        String stored = cipher.encrypt(name);

        // then: "v1:" 로 시작, 나머지는 Base64(nonce 12 + 암호문 9바이트 + 태그 16), 원문 없음
        assertThat(stored).startsWith("v1:").doesNotContain(name);
        byte[] body = Base64.getDecoder().decode(stored.substring(3));
        assertThat(body).hasSize(12 + name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 16);
        assertThat(FieldCipher.isEncrypted(stored)).isTrue();
        assertThat(FieldCipher.isEncrypted(name)).isFalse();
    }

    // nonce 를 매번 새로 뽑는지: 같으면 암호문만 보고 "두 사람 사유가 같다"는 것이 드러난다
    @Test
    @DisplayName("같은 값도 암호화할 때마다 다른 암호문이 된다")
    void sameValueEncryptsToDifferentCiphertextEachTime() {
        // when: 같은 이메일을 두 번 암호화
        String first = cipher.encrypt("hong@example.com");
        String second = cipher.encrypt("hong@example.com");

        // then: 암호문은 다르지만 둘 다 같은 값으로 풀린다
        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.decrypt(first)).isEqualTo(cipher.decrypt(second)).isEqualTo("hong@example.com");
    }

    // GCM 태그: DB 에서 암호문을 한 글자라도 고치면 엉뚱한 값을 보여 주지 않고 멈춰야 한다
    @Test
    @DisplayName("암호문이 바뀌면 풀지 않고 오류를 낸다")
    void tamperedCiphertextFailsToDecrypt() {
        // given: 암호문 본문의 한 바이트를 바꾼다
        String stored = cipher.encrypt("연차 사유");
        byte[] body = Base64.getDecoder().decode(stored.substring(3));
        body[body.length / 2] ^= 0x01;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(body);

        // when & then: 위변조 오류
        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("풀지 못했습니다");
    }

    // 환경마다 키가 다르다(로컬·testenv·운영). 다른 환경의 백업을 그대로 가져오면 풀리지 않아야 한다
    @Test
    @DisplayName("다른 키로 만든 암호문은 풀지 못한다")
    void cannotDecryptWithDifferentKey() {
        // given: 다른 키로 암호화
        String stored = cipherWith(OTHER_KEY).encrypt("홍길동");

        // when & then: 지금 키로는 실패
        assertThatThrownBy(() -> cipher.decrypt(stored)).isInstanceOf(IllegalStateException.class);
    }

    // 마이그레이션이 빠져 평문이 남았을 때 평문을 그대로 보여 주면 빠진 것을 모른다. 값은 오류 문장에 넣지 않는다
    @Test
    @DisplayName("암호화되지 않은 값은 풀지 않고 오류 문장에 값을 넣지 않는다")
    void rejectsPlaintextWithoutEchoingValueInError() {
        // when & then: 평문, Base64 가 아닌 본문, 너무 짧은 본문
        assertThatThrownBy(() -> cipher.decrypt("hong@example.com"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("암호화되지 않았")
                .hasMessageNotContaining("hong@example.com");
        assertThatThrownBy(() -> cipher.decrypt("v1:!!!not-base64"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("형식");
        assertThatThrownBy(() -> cipher.decrypt("v1:" + Base64.getEncoder().encodeToString(new byte[10])))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("형식");
    }

    // 칸 크기(TEXT로 넓히는 이유): 한글 500자 사유가 암호문으로 몇 자가 되는지 확인해 둔다
    @Test
    @DisplayName("한글 500자 사유의 암호문은 2100자 안팎이라 VARCHAR(500)에 들어가지 않는다")
    void ciphertextOf500KoreanCharsIsAbout2100CharsAndExceedsVarchar500() {
        // given: 한글 500자(UTF-8 1500바이트)
        String reason = "가".repeat(500);

        // when: 암호화
        String stored = cipher.encrypt(reason);

        // then: "v1:" + Base64(12 + 1500 + 16 = 1528바이트) = 3 + 2040자
        assertThat(stored).hasSize(3 + 2040);
    }

    // 로그인 세션 내용은 바이트라 Base64 없이 키 버전 3바이트만 붙인다. 원문 바이트(이메일)가 보이면 안 된다
    @Test
    @DisplayName("바이트도 암호화했다가 풀면 그대로이고 앞에 키 버전이 붙는다")
    void bytesRoundTripWithKeyVersionPrefix() {
        // given: 이메일이 들어 있는 바이트
        byte[] plain = "hong@company.com".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // when: 암호화
        byte[] stored = cipher.encryptBytes(plain);

        // then: "v1:" 3바이트 + nonce 12 + 원문 + 태그 16, 원문 글자가 없고, 풀면 그대로
        assertThat(new String(stored, 0, 3, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("v1:");
        assertThat(stored).hasSize(3 + 12 + plain.length + 16);
        assertThat(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("hong@company.com");
        assertThat(cipher.decryptBytes(stored)).isEqualTo(plain);
        assertThat(cipher.encryptBytes(null)).isNull();
        assertThat(cipher.decryptBytes(null)).isNull();
    }

    // 암호화 전에 저장된 세션(자바 직렬화 바이트)을 잘못 풀어 엉뚱한 객체가 되지 않게 형식부터 거부한다
    @Test
    @DisplayName("키 버전이 없는 바이트는 풀지 않는다")
    void rejectsBytesWithoutKeyVersion() {
        // given: 자바 직렬화 바이트처럼 생긴 평문
        byte[] plain = {(byte) 0xAC, (byte) 0xED, 0x00, 0x05, 0x74};

        // when & then: 형식 오류
        assertThatThrownBy(() -> cipher.decryptBytes(plain))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("키 버전 v1:");
    }

    // 암호문은 2026-11-12 설정값 암호화를 넣기 전 코드로 만든 값이다. 키 뽑는 코드를 옮긴 뒤에도 DB 에 이미 저장된
    // 개인정보 칸을 그대로 풀어야 한다(풀리지 않으면 이름·이메일을 읽지 못해 로그인부터 막힌다)
    @Test
    @DisplayName("예전 코드가 저장한 암호문을 지금 코드가 그대로 푼다")
    void decryptsCiphertextStoredBeforeConfigEncryption() {
        // given: 같은 테스트 키로 예전에 암호화한 "홍길동"
        String stored = "v1:E8BpNjCxfjK+1iqZ1IsKtH0AJqAz0aTDg4Z5TFMhBOr5+iig2g==";

        // when & then: 원래 값이 나온다
        assertThat(cipher.decrypt(stored)).isEqualTo("홍길동");
    }

    static FieldCipher cipherWith(String hexKey) {
        return new FieldCipher(new DataKeys(new CryptoProperties(hexKey)));
    }
}
