package com.company.leave.common.crypto;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 운영 설정값 암호화 도구 = 앱 jar 안에 든 명령줄 도구다(Spring 을 띄우지 않는다). 평문은 표준 입력으로만 받는다.
 * <pre>
 * printf '%s' '값' | java -Dloader.main=com.company.leave.common.crypto.ConfigCipherTool -cp app.jar \
 *     org.springframework.boot.loader.launch.PropertiesLauncher encrypt --key-file secrets/master_key
 * </pre>
 * <ul>
 *   <li>{@code encrypt}: 표준 입력의 평문 → {@code ENC(v1:…)} 한 줄. 맨 앞 BOM 과 끝 줄바꿈 하나는 지운다
 *       (echo·편집기·PowerShell 로 넣어도 같게).</li>
 *   <li>{@code decrypt}: 표준 입력의 {@code ENC(…)} → 평문 한 줄. 운영자가 값을 확인할 때만 쓴다(화면에 평문이 나온다).</li>
 *   <li>키: {@code --key-file 경로}, 없으면 환경변수 {@code MASTER_KEY}. 평문·키를 명령 인자로 받지 않는다(프로세스 목록·셸 기록에 남지 않게).</li>
 *   <li>끝 코드: 0 성공, 1 실패(키·값 문제), 2 사용법 오류. 오류 문장에 값은 넣지 않는다.</li>
 * </ul>
 * 서버에는 자바가 없으므로 install.sh 는 백엔드 이미지로 돌린다(docs/operations/DEPLOY.md 6-3).
 */
public final class ConfigCipherTool {

    static final int OK = 0;
    static final int FAILED = 1;
    static final int USAGE = 2;

    private static final String USAGE_TEXT = """
            사용법: (표준 입력으로 값) | java -Dloader.main=%s -cp app.jar \\
                      org.springframework.boot.loader.launch.PropertiesLauncher encrypt|decrypt [--key-file 경로]
              encrypt  평문 → ENC(v1:…)
              decrypt  ENC(…) → 평문 (화면에 평문이 나옵니다)
              키는 --key-file 의 파일, 없으면 환경변수 MASTER_KEY""".formatted(ConfigCipherTool.class.getName());

    private ConfigCipherTool() {
    }

    public static void main(String[] args) {
        int code = run(args, System.in, System.out, System.err, System.getenv());
        System.exit(code);
    }

    static int run(String[] args, InputStream in, PrintStream out, PrintStream err, Map<String, String> env) {
        if (args.length != 1 && !(args.length == 3 && "--key-file".equals(args[1]))) {
            err.println(USAGE_TEXT);
            return USAGE;
        }
        String mode = args[0];
        if (!"encrypt".equals(mode) && !"decrypt".equals(mode)) {
            err.println(USAGE_TEXT);
            return USAGE;
        }
        try {
            ConfigCipher cipher = ConfigCipher.fromMasterKey(key(args, env));
            String input = cleanInput(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if ("encrypt".equals(mode)) {
                if (input.isEmpty()) {
                    err.println("암호화할 값이 비어 있습니다(표준 입력으로 넣어 주세요)");
                    return FAILED;
                }
                out.println(cipher.encrypt(input));
            } else {
                out.println(cipher.decrypt(input));
            }
            out.flush();
            return OK;
        } catch (IllegalStateException | IOException e) {
            err.println("실패: " + e.getMessage());
            return FAILED;
        }
    }

    private static String key(String[] args, Map<String, String> env) throws IOException {
        if (args.length == 3) {
            Path file = Path.of(args[2]);
            if (!Files.isReadable(file)) {
                throw new IllegalStateException("마스터 키 파일을 읽을 수 없습니다: " + file);
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        }
        String key = env.get("MASTER_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("마스터 키가 없습니다. --key-file 경로나 환경변수 MASTER_KEY 로 넣어 주세요");
        }
        return key;
    }

    /**
     * 맨 앞 BOM 과 끝 줄바꿈 하나(\n 또는 \r\n)만 지운다. 값 안의 공백은 그대로 둔다.
     * Windows PowerShell 5.1 은 외부 명령의 표준 입력 앞에 BOM 을 붙인다(testenv/setup.ps1, 2026-11-12 확인).
     */
    private static String cleanInput(String text) {
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        if (text.endsWith("\r\n")) {
            return text.substring(0, text.length() - 2);
        }
        if (text.endsWith("\n")) {
            return text.substring(0, text.length() - 1);
        }
        return text;
    }
}
