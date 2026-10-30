package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HexFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 개인정보 암호화 마스터 키 읽기: 16진수 64자리 키 하나에서 암호화용·지문용 키를 따로 뽑고, 키가 없거나 틀리면 앱이 켜지지 않는다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md (임시 키 16진수 64자리, 키 버전).
 */
@DisplayName("개인정보 암호화 키")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DataKeysTest {

    static final String KEY = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    // 키 없이 켜지면 암호화 칸을 저장하는 순간 실패하거나, 실수로 평문이 들어갈 수 있다. 기동 때 바로 막는다
    @Test
    @DisplayName("키가 없으면 만드는 방법을 알려 주며 실패한다")
    void 키가_없으면_만드는_방법을_알려_주며_실패한다() {
        // when & then: 빈 키, 공백 키
        assertThatThrownBy(() -> new DataKeys(new CryptoProperties(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.crypto.key")
                .hasMessageContaining("openssl rand -hex 32");
        assertThatThrownBy(() -> new DataKeys(new CryptoProperties("   ")))
                .isInstanceOf(IllegalStateException.class);
    }

    // 64자가 아니면 AES-256 키 길이(32바이트)가 안 된다. 오류 문장에 키 값이 남으면 로그로 키가 샌다
    @Test
    @DisplayName("16진수 64자리가 아니면 실패하고 오류 문장에 키 값을 넣지 않는다")
    void 십육진수_64자리가_아니면_실패하고_오류_문장에_키_값을_넣지_않는다() {
        // given: 63자, 16진수가 아닌 글자가 섞인 64자
        String tooShort = KEY.substring(1);
        String notHex = "zz" + KEY.substring(2);

        // when & then: 길이만 알려 주고 값은 보이지 않는다
        assertThatThrownBy(() -> new DataKeys(new CryptoProperties(tooShort)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("64자리")
                .hasMessageContaining("63자")
                .hasMessageNotContaining(tooShort);
        assertThatThrownBy(() -> new DataKeys(new CryptoProperties(notHex)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(notHex);
    }

    // 설정 파일에 붙여 넣을 때 앞뒤 공백·대문자가 섞여도 같은 키로 읽어야 기존 암호문을 풀 수 있다
    @Test
    @DisplayName("앞뒤 공백과 대문자는 같은 키로 읽는다")
    void 앞뒤_공백과_대문자는_같은_키로_읽는다() {
        // given: 같은 키를 소문자로, 대문자·공백으로
        DataKeys plain = new DataKeys(new CryptoProperties(KEY));
        DataKeys messy = new DataKeys(new CryptoProperties("  " + KEY.toUpperCase() + "\n"));

        // then: 뽑은 키가 같다
        assertThat(messy.encryption()).isEqualTo(plain.encryption());
        assertThat(messy.blindIndex()).isEqualTo(plain.blindIndex());
    }

    // 지문 키가 새어도 암호화 키를 짐작할 수 없어야 하고, 마스터 키를 그대로 쓰지도 않아야 한다
    @Test
    @DisplayName("암호화용과 지문용 키는 서로 다르고 마스터 키와도 다른 32바이트다")
    void 암호화용과_지문용_키는_서로_다르고_마스터_키와도_다른_32바이트다() {
        // given: 마스터 키
        byte[] master = HexFormat.of().parseHex(KEY);

        // when: 용도별 키를 뽑는다
        DataKeys keys = new DataKeys(new CryptoProperties(KEY));

        // then: 둘 다 32바이트(AES-256·HMAC-SHA256)이고 서로, 그리고 마스터 키와 다르다
        assertThat(keys.encryption()).hasSize(32).isNotEqualTo(master).isNotEqualTo(keys.blindIndex());
        assertThat(keys.blindIndex()).hasSize(32).isNotEqualTo(master);
    }

    // 앱을 다시 켜도 같은 키가 나와야 어제 저장한 값을 오늘 풀 수 있다
    @Test
    @DisplayName("같은 마스터 키면 늘 같은 키가 나온다")
    void 같은_마스터_키면_늘_같은_키가_나온다() {
        // when: 같은 마스터 키로 두 번 만든다
        DataKeys first = new DataKeys(new CryptoProperties(KEY));
        DataKeys second = new DataKeys(new CryptoProperties(KEY));

        // then: 같은 키
        assertThat(second.encryption()).isEqualTo(first.encryption());
        assertThat(second.blindIndex()).isEqualTo(first.blindIndex());
    }
}
