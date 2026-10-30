package com.company.leave.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 마스터 키 하나에서 용도별 키 두 개를 뽑는다: 칸 암호화용(AES-256-GCM)과 찾기용 지문(HMAC-SHA256).
 * 관리할 키는 하나로 두되, 지문이 새어도 암호화 키를 짐작할 수 없게 용도마다 다른 키를 쓴다.
 * 키가 없거나 형식이 틀리면 만들어지지 않는다(평문으로 저장되는 일이 없게).
 * <p>{@code @Lazy}: 처음 쓰일 때 만든다. 엔티티 칸에 변환기를 붙이기 전(1단계)에는 아무도 쓰지 않으므로 키가 없는 PC·testenv 도
 * 지금처럼 켜진다. 변환기를 붙이면 앱이 켜질 때 쓰이므로, 그때부터 키가 없으면 앱이 켜지지 않는다.
 */
@Lazy
@Component
public class DataKeys {

    private static final Pattern HEX_64 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final String ENCRYPTION_LABEL = "annual-leave/field-encryption/v1";
    private static final String BLIND_INDEX_LABEL = "annual-leave/blind-index/v1";

    private final byte[] encryption;
    private final byte[] blindIndex;

    public DataKeys(CryptoProperties properties) {
        byte[] master = parse(properties.key());
        this.encryption = derive(master, ENCRYPTION_LABEL);
        this.blindIndex = derive(master, BLIND_INDEX_LABEL);
    }

    /** 칸 암호화(AES-256)용 32바이트 키 */
    byte[] encryption() {
        return encryption.clone();
    }

    /** 찾기용 지문(HMAC-SHA256)용 32바이트 키 */
    byte[] blindIndex() {
        return blindIndex.clone();
    }

    private static byte[] parse(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("개인정보 암호화 키(app.crypto.key)가 없습니다. "
                    + "16진수 64자리 키를 넣어 주세요(만드는 명령: openssl rand -hex 32)");
        }
        String trimmed = key.trim();
        if (!HEX_64.matcher(trimmed).matches()) {
            // 키 값은 오류 문장에 넣지 않는다(로그에 남지 않게)
            throw new IllegalStateException("개인정보 암호화 키(app.crypto.key)는 16진수(0~9, a~f) 64자리여야 합니다. "
                    + "지금 값은 " + trimmed.length() + "자입니다");
        }
        return HexFormat.of().parseHex(trimmed);
    }

    /** HMAC-SHA256(마스터 키, 용도 이름): 같은 마스터 키면 늘 같은 키, 용도가 다르면 서로 다른 키 */
    private static byte[] derive(byte[] master, String label) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(master, "HmacSHA256"));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("암호화 키를 준비하지 못했습니다", e);
        }
    }
}
