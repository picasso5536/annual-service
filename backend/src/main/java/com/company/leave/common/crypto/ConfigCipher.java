package com.company.leave.common.crypto;

/**
 * 운영 설정값 암호화 = 마스터 키에서 따로 뽑은 키로 하는 AES-256-GCM 이고, 모양은 {@code ENC(v1:Base64)} 이다.
 * <ul>
 *   <li>대상: 공휴일 API 키, 메일 계정·발신 주소·비밀번호, DB 이름·사용자·비밀번호(.env 환경변수, secret 파일, yml 어디든).</li>
 *   <li>키: 같은 마스터 키에서 라벨 {@value #LABEL} 로 뽑는다. 개인정보 칸 키와 달라서 서로의 암호문을 풀 수 없다.</li>
 *   <li>안쪽 형식은 개인정보 칸과 같다({@link FieldCipher}): "v1:" 은 키 버전이라 나중에 키를 바꿀 때 옛 값을 가른다.</li>
 *   <li>Spring 없이 쓴다. 앱이 켜질 때({@link ConfigDecryptingEnvironmentPostProcessor})와 암호화 도구({@link ConfigCipherTool}).</li>
 * </ul>
 * 오류 문장에는 값(평문·암호문)을 넣지 않는다. 결정: docs/decisions/2026-11-12-config-encryption.md
 */
public final class ConfigCipher {

    /** 설정용 키 라벨. 바꾸면 이미 만든 ENC 값을 풀 수 없다 */
    static final String LABEL = "annual-leave/config-encryption/v1";

    static final String START = "ENC(";
    static final String END = ")";

    private final FieldCipher cipher;

    private ConfigCipher(byte[] key) {
        this.cipher = new FieldCipher(key);
    }

    /** 16진수 64자리 마스터 키로 만든다. 키가 없거나 형식이 틀리면 {@link IllegalStateException} */
    public static ConfigCipher fromMasterKey(String masterKeyHex) {
        return new ConfigCipher(MasterKey.derive(MasterKey.parse(masterKeyHex), LABEL));
    }

    /** 평문 → {@code ENC(v1:…)}. 같은 값도 매번 다른 암호문이 된다 */
    public String encrypt(String plain) {
        if (plain == null) {
            throw new IllegalArgumentException("암호화할 값이 없습니다");
        }
        return START + cipher.encrypt(plain) + END;
    }

    /** {@code ENC(v1:…)} → 평문. 모양이 틀리거나 키가 다르거나 값이 바뀌었으면 {@link IllegalStateException} */
    public String decrypt(String value) {
        if (!isEncrypted(value)) {
            throw new IllegalStateException("ENC(…) 모양의 값이 아닙니다");
        }
        String trimmed = value.strip();
        if (!trimmed.endsWith(END)) {
            // 복사하다 끝이 잘린 값. 평문으로 넘기지 않고 멈춘다
            throw new IllegalStateException("ENC( 로 시작하지만 ) 로 끝나지 않습니다(값이 잘렸는지 확인하세요)");
        }
        return cipher.decrypt(trimmed.substring(START.length(), trimmed.length() - END.length()));
    }

    /**
     * 암호화한 값으로 다룰지: 앞뒤 공백·끝 줄바꿈을 빼고 {@code ENC(} 로 시작하면 그렇다. 아니면 평문 그대로 쓴다.
     * 끝이 잘린 값도 암호화한 값으로 보아, 평문으로 잘못 쓰이지 않고 {@link #decrypt} 에서 멈추게 한다.
     */
    public static boolean isEncrypted(String value) {
        return value != null && value.strip().startsWith(START);
    }
}
