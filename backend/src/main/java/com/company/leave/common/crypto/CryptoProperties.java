package com.company.leave.common.crypto;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 개인정보 칸 암호화 설정 (app.crypto.*).
 *
 * @param key 16진수 64자리(32바이트) 마스터 키. 만드는 명령: {@code openssl rand -hex 32}.
 *            코드·git 에 두지 않는다: 로컬은 backend/application-secret.yml, 운영·testenv 는 Docker secret data_key.
 *            회사 키 라이브러리를 받기 전까지 쓰는 임시 키다(2026-10-29 결정)
 */
@ConfigurationProperties(prefix = "app.crypto")
public record CryptoProperties(String key) {
}
