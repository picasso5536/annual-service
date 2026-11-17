package com.company.leave.license;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import tools.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.security.PublicKey;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 라이선스 검증/집행.
 *
 * <p>앱에는 <b>공개 키만</b> 내장되어 있어 서명 검증만 가능하며, 발급(서명)은 벤더가 보관한
 * 비공개 키로만 할 수 있다({@link com.company.leave.license.tool.LicenseTool}).</p>
 *
 * <p>키 형식·서명·설치처는 설정값만으로 정해지므로 기동 때 한 번 검사해 둔다. 만료와 남은 날은 날짜에 따라 바뀌므로
 * 상태를 물을 때마다({@link #status()}, {@link #valid()}) 오늘(서울 날짜)과 비교한다. 그래서 서버가 켜져 있는 동안
 * 만료일이 지나면 다음 요청부터 바로 막힌다(2026-11-16 사용자 결정, 예전에는 기동 때 계산한 상태를 재시작까지 썼다).</p>
 */
@Service
public class LicenseService {

    private static final Logger log = LoggerFactory.getLogger(LicenseService.class);

    /**
     * 앱 내장 공개 키(Base64, X.509).  LicenseTool keygen 으로 생성한 PUBLIC KEY 로 교체할 것.
     */
    private static final String PUBLIC_KEY_B64 =
            "MCowBQYDK2VwAyEAVSZEuH/Y2tdZfiF+p5tB1syp1BPUFghn4cxdiL6LeT4=";

    /**
     * 설치처 불일치 사유. {@code GET /api/license} 는 로그인 없이 열려 있어 사유가 누구에게나 보이므로 발급 host 값은 넣지 않고
     * 운영자가 할 일만 적는다(두 값은 서버 로그에만).
     */
    static final String HOST_MISMATCH_REASON =
            "설치처(host) 불일치: 서버 .env 의 LICENSE_HOST 를 라이선스 발급 때 받은 설치처 값으로 적으세요";

    /** 키를 읽을 수 없을 때(Base64·내용 형식) 공개 사유. 예외 문장은 서버 로그에만 남긴다. */
    static final String FORMAT_ERROR_REASON = "라이선스 형식 오류";

    private final ObjectMapper objectMapper;
    private final String licenseKey;
    private final String expectedHost;
    private final String publicKeyB64;
    private final Clock clock;

    /** 날짜와 상관없는 검사 결과(기동 때 한 번). 초기화 전에 물으면 그때 만든다 */
    private volatile Verified verified;
    /** 운영 중 만료를 처음 알아챘을 때 로그를 한 번만 남긴다 */
    private final AtomicBoolean expiryLogged = new AtomicBoolean();

    @Autowired
    public LicenseService(ObjectMapper objectMapper,
                          @Value("${app.license.key:}") String licenseKey,
                          @Value("${app.license.host:}") String expectedHost) {
        this(objectMapper, licenseKey, expectedHost, PUBLIC_KEY_B64, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    /** 테스트용: 다른 공개 키(테스트가 만든 키 쌍)와 시계를 넣는다. */
    LicenseService(ObjectMapper objectMapper, String licenseKey, String expectedHost, String publicKeyB64, Clock clock) {
        this.objectMapper = objectMapper;
        this.licenseKey = licenseKey;
        this.expectedHost = expectedHost;
        this.publicKeyB64 = publicKeyB64;
        this.clock = clock;
    }

    @PostConstruct
    void init() {
        this.verified = verify();
        LicenseStatus status = status();
        if (status.valid()) {
            log.info("[LICENSE] 유효 · 사용처={} · 만료={} · 최대사용자={}",
                    status.licensee(), status.expiresAt(), status.maxUsers());
        } else {
            log.error("[LICENSE] 유효하지 않음(모든 기능 차단됨): {}", status.reason());
        }
    }

    public boolean valid() {
        return status().valid();
    }

    /** 지금(오늘 날짜 기준) 라이선스 상태. 만료일이 지났으면 기동 뒤라도 만료로 답한다. */
    public LicenseStatus status() {
        Verified v = verified;
        if (v == null) {
            v = verify();
            verified = v;
        }
        if (v.invalid() != null) {
            return v.invalid();
        }
        LicensePayload p = v.payload();
        LocalDate today = LocalDate.now(clock);
        if (p.expiresAt() != null && today.isAfter(p.expiresAt())) {
            if (expiryLogged.compareAndSet(false, true)) {
                log.error("[LICENSE] 만료됨(만료일 {}), 라이선스 상태 조회 말고는 모든 기능을 막습니다", p.expiresAt());
            }
            return LicenseStatus.expiredOf(p);
        }
        if (v.hostMismatch()) {
            return LicenseStatus.invalidOf(p, HOST_MISMATCH_REASON);
        }
        long daysLeft = p.expiresAt() != null
                ? ChronoUnit.DAYS.between(today, p.expiresAt()) : Long.MAX_VALUE;
        return LicenseStatus.valid(p, daysLeft);
    }

    /** 사용자 정원 검사. 유효하며 상한이 있으면 초과 시 예외. */
    public void checkUserQuota(long currentActiveUsers) {
        LicenseStatus status = status();
        if (!status.valid()) {
            return;
        }
        int max = status.maxUsers();
        if (max > 0 && currentActiveUsers >= max) {
            throw new BusinessException(ErrorCode.LICENSE_USER_LIMIT,
                    "라이선스 최대 사용자 수(" + max + "명)에 도달했습니다.");
        }
    }

    /** 키 형식·서명·내용·설치처 검사(날짜와 상관없는 부분). 만료는 {@link #status()} 가 본다. */
    private Verified verify() {
        if (!StringUtils.hasText(licenseKey)) {
            return Verified.invalid(LicenseStatus.invalid("라이선스 키가 설정되지 않았습니다."));
        }
        try {
            String[] parts = licenseKey.trim().split("\\.");
            if (parts.length != 2) {
                return Verified.invalid(LicenseStatus.invalid(FORMAT_ERROR_REASON));
            }
            byte[] payloadBytes = LicenseCrypto.b64urlDecode(parts[0]);
            byte[] sig = LicenseCrypto.b64urlDecode(parts[1]);

            PublicKey pub = LicenseCrypto.publicKeyFromBase64(publicKeyB64);
            if (!LicenseCrypto.verify(pub, payloadBytes, sig)) {
                return Verified.invalid(LicenseStatus.invalid("서명 검증 실패(위조 또는 손상)"));
            }

            LicensePayload p = objectMapper.readValue(payloadBytes, LicensePayload.class);
            boolean hostMismatch = hostMismatch(p.host(), expectedHost);
            if (hostMismatch) {
                // 서버 로그에만 두 값을 남긴다(공개 상태 조회의 사유에는 발급 host 를 넣지 않는다)
                log.error("[LICENSE] 설치처 불일치: 라이선스 host={}, 서버 LICENSE_HOST={}",
                        p.host().trim(), StringUtils.hasText(expectedHost) ? expectedHost.trim() : "(비어 있음)");
            }
            return new Verified(null, p, hostMismatch);
        } catch (Exception e) {
            // 예외 문장에는 키 조각이나 내부 정보가 섞일 수 있어 공개 사유에는 넣지 않고 서버 로그에만 남긴다(키 전체는 찍지 않는다)
            log.error("[LICENSE] 라이선스 키를 읽지 못했습니다: {}: {}", e.getClass().getSimpleName(), abbreviate(e.getMessage()));
            return Verified.invalid(LicenseStatus.invalid(FORMAT_ERROR_REASON));
        }
    }

    /**
     * 설치처 검사. 라이선스에 host 가 있으면 서버 설정(LICENSE_HOST)이 그 값과 같아야 한다(앞뒤 공백·대소문자 무시).
     * 서버 값이 비어 있으면 불일치다(2026-11-17 사용자 결정, 전에는 어느 한쪽이 비면 검사하지 않아 LICENSE_HOST 를 비우면
     * 어느 서버에서나 쓸 수 있었다). 라이선스에 host 가 없으면 발급처가 설치처를 묶지 않은 것이라 어느 서버에서나 유효하다.
     */
    static boolean hostMismatch(String licenseHost, String serverHost) {
        if (!StringUtils.hasText(licenseHost)) {
            return false;
        }
        return !StringUtils.hasText(serverHost) || !serverHost.trim().equalsIgnoreCase(licenseHost.trim());
    }

    /** 로그에 남길 예외 문장을 줄인다(긴 입력이 통째로 찍히지 않게). */
    private static String abbreviate(String message) {
        if (message == null) {
            return "";
        }
        return message.length() <= 200 ? message : message.substring(0, 200) + "…";
    }

    /**
     * 기동 때 검사한 결과.
     *
     * @param invalid      날짜와 상관없이 유효하지 않으면 그 상태(키 없음·형식 오류·서명), 아니면 null
     * @param payload      서명을 확인한 라이선스 내용(invalid 가 null 일 때)
     * @param hostMismatch 설치처가 설정(app.license.host)과 다른지. 만료가 먼저 보이도록 상태를 물을 때 판단한다(예전 순서와 같음)
     */
    private record Verified(LicenseStatus invalid, LicensePayload payload, boolean hostMismatch) {
        static Verified invalid(LicenseStatus status) {
            return new Verified(status, null, false);
        }
    }

    /** 라이선스 상태 스냅샷. */
    public record LicenseStatus(
            boolean enforced,
            boolean valid,
            String reason,
            String licensee,
            LocalDate expiresAt,
            long daysLeft,
            int maxUsers) {

        static LicenseStatus valid(LicensePayload p, long daysLeft) {
            return new LicenseStatus(true, true, "OK", p.licensee(), p.expiresAt(), daysLeft, p.maxUsers());
        }

        static LicenseStatus expiredOf(LicensePayload p) {
            return new LicenseStatus(true, false, "라이선스가 만료되었습니다.",
                    p.licensee(), p.expiresAt(), 0, p.maxUsers());
        }

        static LicenseStatus invalidOf(LicensePayload p, String reason) {
            return new LicenseStatus(true, false, reason, p.licensee(), p.expiresAt(), 0, p.maxUsers());
        }

        static LicenseStatus invalid(String reason) {
            return new LicenseStatus(true, false, reason, null, null, 0, 0);
        }
    }
}
