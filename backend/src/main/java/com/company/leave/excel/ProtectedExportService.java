package com.company.leave.excel;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.ExportPasswordMailService;
import com.company.leave.mail.ExportPasswordMailTemplates;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 비밀번호를 건 엑셀 내려받기(2026-10-30 사용자 요구, 결정 문서 docs/decisions/2026-10-30-encrypted-excel-export.md).
 * 연차현황표 엑셀과 사용자 엑셀이 함께 쓴다.
 * <ol>
 *   <li>사유는 꼭 적는다(공백만은 안 됨, {@value #MAX_REASON}자까지).</li>
 *   <li>비밀번호 받는 사람: 내려받은 사람 본인. 본인에게 메일 주소가 없으면(관리 전용 계정) 화면에서 고른 재직자
 *       (메일 주소가 있어야 한다). 본인 주소가 있는데 다른 사람을 고르면 막는다.</li>
 *   <li>엑셀을 만들고, 내려받을 때마다 새 무작위 비밀번호({@value #PASSWORD_LENGTH}자, 헷갈리는 0·O·1·l·I 뺌)로 감싼다.</li>
 *   <li>비밀번호 메일을 요청 안에서 바로 보낸다. 실패하면 파일을 돌려주지 않고 오류로 끝낸다.</li>
 * </ol>
 * 비밀번호는 메일 본문에만 쓴다: DB·서버 로그·이벤트 로그·응답에 남기지 않는다. 이벤트 로그 상세에는 사유·받는 사람 이름·
 * 조회 조건만 붙인다(auditNote, 컨트롤러가 요청 속성으로 넘겨 AuditAspect 가 상세 끝에 붙인다).
 * <p>트랜잭션을 두지 않는다: SMTP 를 기다리는 동안 DB 연결을 잡고 있지 않게(엑셀 만들기는 각 서비스의 읽기 트랜잭션 안).
 */
@Service
public class ProtectedExportService {

    /** 사유 최대 글자 수 */
    public static final int MAX_REASON = 200;
    /** 비밀번호 길이 */
    static final int PASSWORD_LENGTH = 12;
    /** 비밀번호 글자: 영문 대소문자·숫자에서 서로 헷갈리는 0 O 1 l I 를 뺐다(메일을 보고 손으로 옮겨 적는다) */
    static final String PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    /** 응답 머리글: 비밀번호를 보낸 메일 주소(일부 가림). 화면이 "○○ 메일로 보냈습니다" 안내에 쓴다 */
    public static final String MAIL_TO_HEADER = "X-Password-Mail-To";
    /** 비밀번호를 건 파일은 바깥이 옛 오피스 상자(OLE2)지만, 확장자·형식은 그대로 .xlsx 로 내려 엑셀이 열게 한다 */
    public static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final Logger log = LoggerFactory.getLogger(ProtectedExportService.class);

    private final EmployeeRepository employeeRepository;
    private final ExportPasswordMailService mailService;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public ProtectedExportService(EmployeeRepository employeeRepository, ExportPasswordMailService mailService) {
        this(employeeRepository, mailService, Clock.system(ZONE));
    }

    ProtectedExportService(EmployeeRepository employeeRepository, ExportPasswordMailService mailService, Clock clock) {
        this.employeeRepository = employeeRepository;
        this.mailService = mailService;
        this.clock = clock;
    }

    /**
     * 내려받기 한 건.
     *
     * @param actorId     내려받는 사람(로그인한 사람)
     * @param reason      사유(화면 입력)
     * @param recipientId 비밀번호 받는 사람(본인 메일 주소가 없을 때만, 아니면 null)
     * @param file        무슨 파일인지(메일·이벤트 로그 표시)
     * @param conditions  이벤트 로그에 붙일 조회 조건(예: "연도 2026 · 직원 ID 8"). 없으면 null
     * @param build       엑셀 바이트를 만드는 일(범위 검사 포함). 받는 사람까지 확인한 뒤에 부른다
     * @param auditNote   이벤트 로그 상세에 붙일 문구를 받는 곳. 비밀번호는 넘기지 않는다
     * @return 비밀번호를 건 파일과 메일을 보낸 주소(일부 가림)
     */
    public ProtectedFile export(Long actorId, String reason, Long recipientId, ExportFile file, String conditions,
                                Supplier<byte[]> build, Consumer<String> auditNote) {
        String cleanReason = clean(reason);
        // 사유와 받는 사람을 먼저 붙인다: 고른 직원 ID 가 길면 상세 칸(1000자) 끝이 잘린다
        auditNote.accept(cleanReason.isEmpty() ? "사유 없음" : "사유: " + cleanReason);
        try {
            checkReason(cleanReason);
            Employee actor = employeeRepository.findById(actorId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
            Employee recipient = recipientOf(actor, recipientId);
            auditNote.accept("비밀번호 받는 사람 " + recipient.getName());

            byte[] xlsx = build.get();
            String password = newPassword();
            byte[] encrypted = encrypt(xlsx, password);
            LocalDateTime now = LocalDateTime.now(clock);
            mailService.send(recipient.getEmail(), ExportPasswordMailTemplates.password(file.label(), file.fileName(),
                    actor.getName(), recipient.getName(), now, cleanReason, password,
                    mailService.linkBaseUrl(), file.screenPath()));
            return new ProtectedFile(encrypted, mask(recipient.getEmail()));
        } finally {
            if (StringUtils.hasText(conditions)) {
                auditNote.accept(conditions);
            }
        }
    }

    /** 파일 종류: 메일·이벤트 로그에 보일 이름, 내려받는 파일 이름, 메일의 바로가기 화면 */
    public record ExportFile(String label, String fileName, String screenPath) {
    }

    /** 비밀번호를 건 파일과 비밀번호를 보낸 주소(일부 가림) */
    public record ProtectedFile(byte[] bytes, String maskedMailTo) {
    }

    /** 앞뒤 공백을 떼고, 줄바꿈·탭 같은 제어 문자는 빈칸으로(이벤트 로그·메일 표가 한 줄로 보이게) */
    static String clean(String reason) {
        if (reason == null) {
            return "";
        }
        return reason.replaceAll("\\p{Cntrl}", " ").strip();
    }

    private static void checkReason(String reason) {
        if (reason.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "내려받는 사유를 적어 주세요.");
        }
        if (reason.length() > MAX_REASON) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "사유는 " + MAX_REASON + "자까지 적을 수 있습니다.");
        }
    }

    /**
     * 비밀번호 받는 사람. 본인에게 메일 주소가 있으면 본인뿐이다(다른 사람을 고르면 막는다: 남에게 비밀번호를 보내 파일을 넘기는 길을
     * 막는다). 주소가 없으면(관리 전용 계정) 고른 사람이 재직 중이고 메일 주소가 있어야 한다.
     */
    private Employee recipientOf(Employee actor, Long recipientId) {
        if (actor.hasMailAddress()) {
            if (recipientId != null && !recipientId.equals(actor.getId())) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "비밀번호는 내려받는 사람 본인의 메일로만 보냅니다. 받는 사람을 고르지 마세요.");
            }
            return actor;
        }
        if (recipientId == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "이 계정에는 메일 주소가 없습니다. 비밀번호를 받을 재직자를 골라 주세요.");
        }
        Employee recipient = employeeRepository.findById(recipientId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND,
                        "비밀번호를 받을 사람을 찾을 수 없습니다. 다시 골라 주세요."));
        if (!recipient.isActive() || recipient.isSystemAccount() || !recipient.hasMailAddress()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "비밀번호는 메일 주소가 있는 재직자에게만 보낼 수 있습니다. 다른 사람을 골라 주세요.");
        }
        return recipient;
    }

    String newPassword() {
        StringBuilder sb = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            sb.append(PASSWORD_CHARS.charAt(random.nextInt(PASSWORD_CHARS.length())));
        }
        return sb.toString();
    }

    private static byte[] encrypt(byte[] xlsx, String password) {
        try {
            return ExcelEncryption.encrypt(xlsx, password);
        } catch (IOException | GeneralSecurityException | RuntimeException ex) {
            // 예외 문장에는 비밀번호가 들어가지 않는다. 원문은 서버 로그에만
            log.error("엑셀 파일 암호화 실패", ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "엑셀 파일에 비밀번호를 걸지 못했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        }
    }

    /** "hong.gildong@company.com" → "ho***@company.com". 앞 두 글자(한두 글자 주소는 한 글자)만 보인다 */
    static String mask(String email) {
        int at = email.indexOf('@');
        String local = email.substring(0, at);
        int keep = local.length() <= 2 ? 1 : 2;
        return local.substring(0, Math.min(keep, local.length())) + "***" + email.substring(at);
    }
}
