package com.company.leave.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.PropertyResolver;

/**
 * 마스터 키 = 개인정보 칸과 운영 설정값(ENC)을 모두 여는 열쇠 하나다(16진수 64자리, 32바이트).
 * <ul>
 *   <li>읽는 곳은 설정 {@value #PROPERTY} 하나다. 운영 이름(secret 파일 {@code master_key}, 환경변수 {@code MASTER_KEY})과
 *       예전 이름({@code data_key}/{@code DATA_KEY})은 application.yml 의 자리표시자가 이 설정으로 모은다.
 *       사내 키 관리(sdpKeyStore)로 바꿀 때는 {@link #read} 만 고친다.</li>
 *   <li>마스터 키를 그대로 쓰지 않고 용도 이름(라벨)마다 HMAC-SHA256 으로 키를 따로 뽑는다. 라벨을 바꾸면 그 용도의
 *       기존 암호문을 풀 수 없으므로, 이미 쓰는 라벨은 절대 바꾸지 않는다.</li>
 *   <li>오류 문장에는 키 값을 넣지 않는다(로그에 남지 않게).</li>
 * </ul>
 * 결정: docs/decisions/2026-10-29-personal-data-encryption.md, docs/decisions/2026-11-12-config-encryption.md
 */
public final class MasterKey {

    /** 마스터 키 설정 이름 */
    public static final String PROPERTY = "app.crypto.key";

    private static final Pattern HEX_64 = Pattern.compile("[0-9a-fA-F]{64}");

    private MasterKey() {
    }

    /** 설정에서 마스터 키 글자를 읽는다. 없으면 null */
    public static String read(PropertyResolver env) {
        return env.getProperty(PROPERTY);
    }

    /** 16진수 64자리 → 32바이트. 앞뒤 공백·대소문자는 가리지 않는다 */
    static byte[] parse(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("개인정보 암호화 키(" + PROPERTY + ")가 없습니다. "
                    + "16진수 64자리 키를 넣어 주세요(만드는 명령: openssl rand -hex 32)");
        }
        String trimmed = key.trim();
        if (!HEX_64.matcher(trimmed).matches()) {
            // 키 값은 오류 문장에 넣지 않는다(로그에 남지 않게)
            throw new IllegalStateException("개인정보 암호화 키(" + PROPERTY + ")는 16진수(0~9, a~f) 64자리여야 합니다. "
                    + "지금 값은 " + trimmed.length() + "자입니다");
        }
        return HexFormat.of().parseHex(trimmed);
    }

    /** HMAC-SHA256(마스터 키, 용도 이름): 같은 마스터 키면 늘 같은 키, 용도가 다르면 서로 다른 키 */
    static byte[] derive(byte[] master, String label) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(master, "HmacSHA256"));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("암호화 키를 준비하지 못했습니다", e);
        }
    }
}
