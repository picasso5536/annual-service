package com.company.leave.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 찾기용 지문(블라인드 인덱스) = HMAC-SHA256 이다. 암호화한 칸은 저장할 때마다 암호문이 달라 DB 에서 찾을 수 없으므로,
 * 정확히 같은 값을 찾거나 중복을 막아야 하는 칸에는 지문 칸을 함께 둔다. 지금은 이메일(로그인 아이디) 하나다.
 * <ul>
 *   <li>앞뒤 공백을 지우고 소문자로 바꾼 뒤 만든다. 그래서 로그인·중복 검사가 대소문자를 가리지 않는다.</li>
 *   <li>키가 들어가므로 DB 만 가진 사람은 "이 이메일의 지문"을 만들어 맞춰 볼 수 없다.</li>
 *   <li>결과는 16진수 64자리. NULL 은 NULL.</li>
 * </ul>
 * {@code @Lazy}: 처음 쓰일 때 만든다({@link DataKeys} 참고).
 */
@Lazy
@Component
public class BlindIndex {

    private final SecretKeySpec key;

    public BlindIndex(DataKeys keys) {
        this.key = new SecretKeySpec(keys.blindIndex(), "HmacSHA256");
    }

    /** 이메일(로그인 아이디)의 지문 */
    public String email(String email) {
        if (email == null) {
            return null;
        }
        return hmac(email.trim().toLowerCase(Locale.ROOT));
    }

    private String hmac(String normalized) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("찾기용 지문을 만들지 못했습니다", e);
        }
    }
}
