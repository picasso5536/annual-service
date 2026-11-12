package com.company.leave.common.crypto;

import org.springframework.stereotype.Component;

/**
 * 마스터 키 하나에서 개인정보 칸용 키 두 개를 뽑는다: 칸 암호화용(AES-256-GCM)과 찾기용 지문(HMAC-SHA256).
 * 관리할 키는 하나로 두되, 지문이 새어도 암호화 키를 짐작할 수 없게 용도마다 다른 키를 쓴다.
 * 운영 설정값(ENC) 키는 같은 마스터 키에서 다른 라벨로 따로 뽑는다({@link ConfigCipher}).
 * 키가 없거나 형식이 틀리면 만들어지지 않는다(평문으로 저장되는 일이 없게).
 * <p>엔티티 칸 변환기({@link EncryptedStringConverter})와 V34 마이그레이션이 앱이 켜질 때 쓰므로, 키가 없으면 앱이 켜지지 않는다.
 */
@Component
public class DataKeys {

    // 두 라벨은 절대 바꾸지 않는다. 바꾸면 DB 의 암호문과 이메일 지문을 풀거나 맞출 수 없다
    private static final String ENCRYPTION_LABEL = "annual-leave/field-encryption/v1";
    private static final String BLIND_INDEX_LABEL = "annual-leave/blind-index/v1";

    private final byte[] encryption;
    private final byte[] blindIndex;

    public DataKeys(CryptoProperties properties) {
        byte[] master = MasterKey.parse(properties.key());
        this.encryption = MasterKey.derive(master, ENCRYPTION_LABEL);
        this.blindIndex = MasterKey.derive(master, BLIND_INDEX_LABEL);
    }

    /** 칸 암호화(AES-256)용 32바이트 키 */
    byte[] encryption() {
        return encryption.clone();
    }

    /** 찾기용 지문(HMAC-SHA256)용 32바이트 키 */
    byte[] blindIndex() {
        return blindIndex.clone();
    }
}
