package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 운영 설정값 암호화(ENC): 공휴일 키·메일 계정·DB 이름/사용자/비밀번호를 마스터 키에서 따로 뽑은 키로 암호화한다.
 * 모양은 ENC(v1:…), ENC 가 아니면 평문, 다른 키·깨진 값은 거부, 개인정보 칸 키와 섞이지 않는다.
 * 근거: docs/decisions/2026-11-12-config-encryption.md
 */
@DisplayName("운영 설정값 암호화")
class ConfigCipherTest {

    private static final String OTHER_KEY = "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100";

    private final ConfigCipher cipher = ConfigCipher.fromMasterKey(DataKeysTest.KEY);

    // 기본: 메일 비밀번호처럼 특수문자가 섞인 값도 그대로 돌아와야 SMTP 로그인이 된다
    @Test
    @DisplayName("ENC 로 바꾼 값을 풀면 원래 값이 되고 모양은 ENC(v1:…) 이다")
    void encryptedValueHasEncShapeAndDecryptsBack() {
        // given: 특수문자가 섞인 메일 비밀번호
        String password = "p@ss w0rd!$#(한글)";

        // when: 암호화한다
        String enc = cipher.encrypt(password);

        // then: ENC(v1:…) 모양이고, 끝 줄바꿈이 붙어도(secret 파일) 원래 값으로 풀린다
        assertThat(enc).startsWith("ENC(v1:").endsWith(")").doesNotContain(password);
        assertThat(cipher.decrypt(enc)).isEqualTo(password);
        assertThat(cipher.decrypt(enc + "\n")).isEqualTo(password);
    }

    // 로컬 application-secret.yml·예전 .env 의 평문이 그대로 돌아야 한다. ENC( 로 시작하는 것만 암호화한 값이다
    @Test
    @DisplayName("ENC( 로 시작하지 않는 값은 평문으로 본다")
    void valuesWithoutEncPrefixArePlain() {
        // when & then: 평문, 빈 값, 중간에 ENC 가 든 값은 암호화한 값이 아니다
        assertThat(ConfigCipher.isEncrypted("leave")).isFalse();
        assertThat(ConfigCipher.isEncrypted("")).isFalse();
        assertThat(ConfigCipher.isEncrypted(null)).isFalse();
        assertThat(ConfigCipher.isEncrypted("myENC(abc)")).isFalse();
        assertThat(ConfigCipher.isEncrypted("  ENC(v1:abc)\n")).isTrue();
    }

    // 키 하나로 두 용도를 열되, 설정 키가 새어도 DB 개인정보 칸을 풀 수 없어야 한다(반대도 같다)
    @Test
    @DisplayName("설정용 키와 개인정보 칸 키는 달라서 같은 평문도 서로의 암호문을 풀지 못한다")
    void configKeyDiffersFromFieldKey() {
        // given: 같은 마스터 키로 만든 개인정보 칸 암호기와 설정 암호기, 같은 평문
        FieldCipher field = FieldCipherTest.cipherWith(DataKeysTest.KEY);
        String plain = "leave";

        // when: 각자 암호화한다
        String configEnc = cipher.encrypt(plain);
        String fieldEnc = field.encrypt(plain);

        // then: 칸 암호기는 설정 암호문 안쪽을, 설정 암호기는 칸 암호문을 풀지 못한다
        String inner = configEnc.substring("ENC(".length(), configEnc.length() - 1);
        assertThat(inner).isNotEqualTo(fieldEnc);
        assertThatThrownBy(() -> field.decrypt(inner)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("ENC(" + fieldEnc + ")"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("키가 다르거나");
    }

    // 다른 서버의 .env 를 복사해 오면 키가 달라 풀리지 않는다. 엉뚱한 값으로 켜지지 않고 멈춰야 한다
    @Test
    @DisplayName("다른 마스터 키로 만든 ENC 는 풀지 못한다")
    void rejectsValueMadeWithOtherKey() {
        // given: 다른 키로 만든 값
        String enc = ConfigCipher.fromMasterKey(OTHER_KEY).encrypt("annual_leave");

        // when & then: 키가 다르다는 오류, 평문은 문장에 없다
        assertThatThrownBy(() -> cipher.decrypt(enc))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("키가 다르거나")
                .hasMessageNotContaining("annual_leave");
    }

    // .env 에 붙여 넣다 끝이 잘리거나 글자가 바뀐 값을 평문으로 써 버리면 DB 이름이 "ENC(v1:…" 이 된다
    @Test
    @DisplayName("끝이 잘리거나 바뀐 ENC 는 평문으로 넘기지 않고 거부한다")
    void rejectsTruncatedOrTamperedValue() {
        // given: 정상 값, 끝 ) 가 잘린 값, 한 글자 바꾼 값, 버전 표시가 없는 값
        String enc = cipher.encrypt("leave");
        String truncated = enc.substring(0, enc.length() - 1);
        char last = enc.charAt(enc.length() - 3);
        String tampered = enc.substring(0, enc.length() - 3) + (last == 'A' ? 'B' : 'A') + enc.substring(enc.length() - 2);

        // when & then: 모두 실패
        assertThat(ConfigCipher.isEncrypted(truncated)).isTrue();
        assertThatThrownBy(() -> cipher.decrypt(truncated)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("잘렸는지");
        assertThatThrownBy(() -> cipher.decrypt(tampered)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("ENC(abc)")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("v1:");
    }

    // 키가 틀리면 설정을 하나도 풀 수 없다. 길이만 알려 주고 키 값은 문장에 넣지 않는다
    @Test
    @DisplayName("마스터 키가 없거나 형식이 틀리면 키 값 없이 실패한다")
    void failsWithoutKeyValueWhenMasterKeyInvalid() {
        // given: 63자 키
        String tooShort = DataKeysTest.KEY.substring(1);

        // when & then: 길이만 나온다
        assertThatThrownBy(() -> ConfigCipher.fromMasterKey(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("app.crypto.key");
        assertThatThrownBy(() -> ConfigCipher.fromMasterKey(tooShort))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("63자")
                .hasMessageNotContaining(tooShort);
    }
}
