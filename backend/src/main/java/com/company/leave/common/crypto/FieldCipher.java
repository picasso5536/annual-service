package com.company.leave.common.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 개인정보 칸 암호화 = AES-256-GCM 이다.
 * <ul>
 *   <li>글자 칸 저장 모양: {@code "v1:" + Base64(nonce 12바이트 + 암호문 + 태그 16바이트)}. "v1" 은 키 버전으로,
 *       회사 키 라이브러리로 옮길 때 옛 값을 어느 키로 풀지 가른다.</li>
 *   <li>바이트(로그인 세션 내용) 저장 모양: {@code "v1:"} 3바이트 + nonce + 암호문 + 태그. Base64 는 하지 않는다.</li>
 *   <li>nonce 는 암호화할 때마다 새로 뽑는다. 같은 값도 매번 다른 암호문이 되어, 암호문끼리 비교해 같은 사람인지
 *       알 수 없다. 대신 DB 에서 이 칸으로 찾거나 정렬할 수 없다(찾기가 필요하면 {@link BlindIndex}).</li>
 *   <li>태그가 위변조를 잡는다. 한 글자라도 바뀐 암호문은 풀지 않고 오류를 낸다.</li>
 *   <li>NULL 은 NULL 그대로 둔다.</li>
 * </ul>
 * 오류 문장에는 값(평문·암호문)을 넣지 않는다. 키가 없으면 {@link DataKeys} 가 만들어지지 않아 앱이 켜지지 않는다.
 * 결정: docs/decisions/2026-10-29-personal-data-encryption.md
 */
@Component
public class FieldCipher {

    /** 지금 키 버전. 암호문 앞에 붙는다 */
    public static final String PREFIX = "v1:";

    private static final byte[] PREFIX_BYTES = PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public FieldCipher(DataKeys keys) {
        this(keys.encryption());
    }

    /** 다른 용도 키로 같은 형식을 쓸 때(운영 설정값 {@link ConfigCipher}). Spring 없이 만든다 */
    FieldCipher(byte[] aesKey) {
        this.key = new SecretKeySpec(aesKey, "AES");
    }

    public String encrypt(String plain) {
        if (plain == null) {
            return null;
        }
        return PREFIX + Base64.getEncoder().encodeToString(seal(plain.getBytes(StandardCharsets.UTF_8)));
    }

    public String decrypt(String stored) {
        if (stored == null) {
            return null;
        }
        if (!isEncrypted(stored)) {
            // 마이그레이션이 빠진 평문이거나 다른 키 버전. 값은 오류 문장에 넣지 않는다
            throw new IllegalStateException("암호화되지 않았거나 알 수 없는 형식의 값입니다(키 버전 " + PREFIX + " 아님)");
        }
        byte[] in;
        try {
            in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("암호문 형식이 잘못되었습니다", e);
        }
        return new String(open(in), StandardCharsets.UTF_8);
    }

    /** 바이트 암호화(로그인 세션 내용). 앞에 키 버전 3바이트가 붙는다 */
    public byte[] encryptBytes(byte[] plain) {
        if (plain == null) {
            return null;
        }
        byte[] sealed = seal(plain);
        return ByteBuffer.allocate(PREFIX_BYTES.length + sealed.length).put(PREFIX_BYTES).put(sealed).array();
    }

    public byte[] decryptBytes(byte[] stored) {
        if (stored == null) {
            return null;
        }
        if (stored.length < PREFIX_BYTES.length
                || !Arrays.equals(stored, 0, PREFIX_BYTES.length, PREFIX_BYTES, 0, PREFIX_BYTES.length)) {
            throw new IllegalStateException("암호화되지 않았거나 알 수 없는 형식의 값입니다(키 버전 " + PREFIX + " 아님)");
        }
        return open(Arrays.copyOfRange(stored, PREFIX_BYTES.length, stored.length));
    }

    /** 이 형식(지금 키 버전)으로 암호화된 글자인지 */
    public static boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    /** nonce + 암호문 + 태그 */
    private byte[] seal(byte[] plain) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] sealed = cipher.doFinal(plain);
            return ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("개인정보를 암호화하지 못했습니다", e);
        }
    }

    private byte[] open(byte[] in) {
        if (in.length < NONCE_BYTES + TAG_BITS / 8) {
            throw new IllegalStateException("암호문 형식이 잘못되었습니다");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
            return cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
        } catch (GeneralSecurityException e) {
            // 키가 다르거나 암호문이 바뀌었다(태그 불일치)
            throw new IllegalStateException("암호문을 풀지 못했습니다(키가 다르거나 값이 바뀌었습니다)", e);
        }
    }
}
