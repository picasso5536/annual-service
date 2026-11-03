package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;

/**
 * 파일 업로드 임시 파일 설정(application.yml 의 spring.servlet.multipart): 직원 엑셀 업로드는 이름·이메일·전화번호가 든 파일이라
 * 받을 수 있는 크기(5MB)까지는 메모리에서만 다루고 디스크 임시 파일을 만들지 않는다.
 * <p>근거: 2026-11-03 ZAP Z6(docs/decisions/2026-11-03-zap-active-scan.md), docs/security/SECURITY.md 6장(요청 크기 제한).
 */
@DisplayName("업로드 임시 파일 설정")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MultipartTempFileSettingTest {

    // 기본값(0)이면 모든 업로드가 임시 폴더에 쓰였다. 한도보다 작게 두면 4MB 파일은 다시 디스크로 가고,
    // 나중에 파일 한도만 올리면 그 차이만큼 디스크로 가므로 둘이 같은지 본다.
    @Test
    void 메모리에서만_다루는_크기는_파일_한도와_같은_5MB_다() throws IOException {
        // given: application.yml 을 읽은 Spring 환경
        StandardEnvironment env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);

        // when: 임시 파일 기준과 파일 한도
        DataSize threshold = DataSize.parse(env.getProperty("spring.servlet.multipart.file-size-threshold", "0"));
        DataSize maxFile = DataSize.parse(env.getRequiredProperty("spring.servlet.multipart.max-file-size"));

        // then: 둘 다 5MB
        assertThat(threshold).isEqualTo(DataSize.ofMegabytes(5)).isEqualTo(maxFile);
    }
}
