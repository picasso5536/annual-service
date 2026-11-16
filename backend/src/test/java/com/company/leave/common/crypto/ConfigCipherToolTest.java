package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 운영 설정값 암호화 도구(setup.sh 가 백엔드 이미지로 돌린다): 평문은 표준 입력으로만 받고, 키는 파일이나 MASTER_KEY,
 * encrypt → decrypt 가 원래 값으로 돌아오며, 오류 문장에 값을 넣지 않는다.
 * 근거: docs/decisions/2026-11-12-config-encryption.md, docs/operations/DEPLOY.md 11-2·11-3
 */
@DisplayName("설정값 암호화 도구")
class ConfigCipherToolTest {

    @TempDir
    Path dir;

    // setup.sh 가 쓰는 길 그대로: 키 파일 + 표준 입력. 셸에서 echo 로 넣으면 끝 줄바꿈이 붙는데, 그것은 값이 아니다
    @Test
    @DisplayName("표준 입력의 평문을 ENC 로 바꾸고 다시 풀면 원래 값이다")
    void encryptThenDecryptRoundTripsThroughStdin() throws IOException {
        // given: 끝 줄바꿈 있는 키 파일, echo 처럼 끝 줄바꿈이 붙은 평문
        Path keyFile = dir.resolve("master_key");
        Files.writeString(keyFile, DataKeysTest.KEY + "\n");

        // when: encrypt 한 결과를 decrypt 에 넣는다
        Result enc = run("hr@example.com\n", Map.of(), "encrypt", "--key-file", keyFile.toString());
        Result dec = run(enc.out(), Map.of(), "decrypt", "--key-file", keyFile.toString());

        // then: ENC 한 줄이 나오고, 풀면 줄바꿈 없는 원래 값이다
        assertThat(enc.code()).isZero();
        assertThat(enc.out()).startsWith("ENC(v1:").doesNotContain("hr@example.com");
        assertThat(dec.code()).isZero();
        assertThat(dec.out().strip()).isEqualTo("hr@example.com");
        // 앱이 같은 값을 그대로 풀 수 있다
        assertThat(ConfigCipher.fromMasterKey(DataKeysTest.KEY).decrypt(enc.out())).isEqualTo("hr@example.com");
    }

    // 키 파일 대신 환경변수 MASTER_KEY 로도 돌릴 수 있다(자바가 있는 PC 에서 직접 쓸 때)
    @Test
    @DisplayName("키 파일이 없으면 환경변수 MASTER_KEY 를 쓴다")
    void usesMasterKeyEnvironmentVariable() {
        // when: 환경변수 키로 암호화
        Result enc = run("leave", Map.of("MASTER_KEY", DataKeysTest.KEY), "encrypt");

        // then: 성공
        assertThat(enc.code()).isZero();
        assertThat(ConfigCipher.fromMasterKey(DataKeysTest.KEY).decrypt(enc.out())).isEqualTo("leave");
    }

    // Windows PowerShell 5.1 은 파이프로 넘긴 글자 앞에 BOM 을 붙이고 끝에 \r\n 을 단다(testenv/setup.ps1).
    // 그대로 암호화하면 DB 이름 앞에 보이지 않는 글자가 붙어 접속이 안 된다
    @Test
    @DisplayName("PowerShell 이 붙인 BOM 과 \\r\\n 은 값에 넣지 않는다")
    void stripsBomAndCrLfFromPowerShellInput() {
        // given: BOM + 값 + \r\n
        String piped = "﻿annual_leave\r\n";

        // when: 암호화한 뒤 다시 BOM 을 붙여 푼다
        Result enc = run(piped, Map.of("MASTER_KEY", DataKeysTest.KEY), "encrypt");
        Result dec = run("﻿" + enc.out(), Map.of("MASTER_KEY", DataKeysTest.KEY), "decrypt");

        // then: 보이지 않는 글자 없이 원래 값
        assertThat(ConfigCipher.fromMasterKey(DataKeysTest.KEY).decrypt(enc.out())).isEqualTo("annual_leave");
        assertThat(dec.code()).isZero();
        assertThat(dec.out().strip()).isEqualTo("annual_leave");
    }

    // 키가 없으면 엉뚱한 키로 만든 값을 .env 에 넣게 된다. 멈추고, 값은 화면 오류에도 남기지 않는다
    @Test
    @DisplayName("키가 없으면 값 없이 실패하고 끝 코드 1을 돌려준다")
    void failsWithoutKeyAndWithoutValue() {
        // when: 키 없이 암호화
        Result result = run("S3cret-pw", Map.of(), "encrypt");

        // then: 실패, 출력 없음, 오류에 값 없음
        assertThat(result.code()).isEqualTo(ConfigCipherTool.FAILED);
        assertThat(result.out()).isEmpty();
        assertThat(result.err()).contains("MASTER_KEY").doesNotContain("S3cret-pw");
    }

    // 다른 키로 만든 값을 풀려고 하면 실패해야 한다(운영자가 키를 헷갈렸을 때 엉뚱한 값을 보지 않게)
    @Test
    @DisplayName("다른 키로 만든 ENC 는 풀지 못한다")
    void decryptFailsWithOtherKey() {
        // given: 다른 키로 만든 값
        String enc = ConfigCipher.fromMasterKey("ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100")
                .encrypt("leave");

        // when: 테스트 키로 풀기
        Result result = run(enc, Map.of("MASTER_KEY", DataKeysTest.KEY), "decrypt");

        // then: 실패
        assertThat(result.code()).isEqualTo(ConfigCipherTool.FAILED);
        assertThat(result.err()).contains("키가 다르거나");
    }

    // 평문을 명령 인자로 넘기면 프로세스 목록·셸 기록에 남는다. 인자는 모드와 키 파일만 받는다
    @Test
    @DisplayName("값을 인자로 주거나 모드가 틀리면 사용법을 보여 주고 끝 코드 2를 돌려준다")
    void rejectsValueAsArgument() {
        // when: 평문을 인자로, 모르는 모드
        Result asArgument = run("", Map.of("MASTER_KEY", DataKeysTest.KEY), "encrypt", "S3cret-pw");
        Result unknownMode = run("", Map.of("MASTER_KEY", DataKeysTest.KEY), "show");

        // then: 사용법 오류
        assertThat(asArgument.code()).isEqualTo(ConfigCipherTool.USAGE);
        assertThat(asArgument.err()).contains("사용법");
        assertThat(unknownMode.code()).isEqualTo(ConfigCipherTool.USAGE);
    }

    private static Result run(String stdin, Map<String, String> env, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = ConfigCipherTool.run(args, new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8), env);
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private record Result(int code, String out, String err) {
    }
}
