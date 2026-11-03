package com.company.leave.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.excel.ProtectedExportService.ExportFile;
import com.company.leave.excel.ProtectedExportService.ProtectedFile;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.ExportPasswordMailService;
import com.company.leave.mail.MailRecorder;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 비밀번호를 건 엑셀 내려받기({@link ProtectedExportService}): 연차현황표·사용자 엑셀이 함께 쓴다.
 * <p>지키는 규칙(2026-10-30 사용자 요구·결정):
 * <ul>
 *   <li>내려받을 때마다 사유 필수(공백만은 안 됨, 200자까지).</li>
 *   <li>비밀번호는 매번 새 무작위 12자(0·O·1·l·I 없음), 메일로만 간다. 받는 사람은 본인, 본인 메일 주소가 없으면(admin)
 *       고른 재직자(메일 주소 있음). 본인 주소가 있는데 남을 고르면 막는다.</li>
 *   <li>메일이 실패하면 파일을 주지 않는다(바이트를 돌려주지 않고 오류).</li>
 *   <li>이벤트 로그 문구에는 사유·받는 사람 이름·조회 조건만, 비밀번호는 없다.</li>
 * </ul>
 * 근거: docs/decisions/2026-10-30-encrypted-excel-export.md, docs/policy/policy-overview.md "엑셀 내려받기".
 */
@DisplayName("비밀번호를 건 엑셀 내려받기")
class ProtectedExportServiceTest {

    private static final ExportFile REPORT = new ExportFile("연차현황표 엑셀", "연차_사용현황_2026.xlsx", "/admin/reports");
    private static final String CONDITIONS = "연도 2026 · 직원 ID 8";

    private EmployeeRepository employees;
    private JavaMailSender mailSender;
    private MailRecorder recorder;
    private ProtectedExportService service;
    /** 이벤트 로그에 붙이라고 넘긴 문구들 */
    private List<String> notes;
    private int builds;

    private Employee hongGildong;
    private Employee admin;
    private Employee kimActive;

    // 메일은 가짜 발송기로 받아 두고, 시각은 2026-10-30 14:05(서울)로 고정한다
    @BeforeEach
    void setUp() {
        employees = mock(EmployeeRepository.class);
        mailSender = mock(JavaMailSender.class);
        lenient().when(mailSender.createMimeMessage()).thenAnswer(inv -> SentMails.blank());
        recorder = mock(MailRecorder.class);
        ExportPasswordMailService mail = new ExportPasswordMailService(mailSender,
                new AccountMailProperties("no-reply@company.com", "https://leave.company.com"), recorder);
        Clock clock = Clock.fixed(Instant.parse("2026-10-30T05:05:00Z"), ZoneId.of("Asia/Seoul"));
        service = new ProtectedExportService(employees, mail, clock);
        notes = new ArrayList<>();
        builds = 0;

        hongGildong = employee(7L, "hong.gildong@company.com", "홍길동", EmployeeStatus.ACTIVE, false);
        admin = employee(1L, "admin", "관리자", EmployeeStatus.ACTIVE, true);
        kimActive = employee(8L, "kim@company.com", "김재직", EmployeeStatus.ACTIVE, false);
    }

    // 핵심 규칙: 비밀번호 없이는 못 열고, 메일로 받은 비밀번호로는 원래 엑셀이 열린다. 틀린 비밀번호는 실패한다.
    @Test
    @DisplayName("만든 파일은 메일로 보낸 비밀번호로만 열린다")
    void fileOpensOnlyWithMailedPassword() throws Exception {
        // given: 메일 주소가 있는 홍길동
        // when: 사유를 적고 내려받는다
        ProtectedFile file = download(hongGildong, "연말 연차 점검", null);

        // then: 홍길동 본인에게 메일 한 통, 본문의 비밀번호로 풀면 원래 엑셀이 열린다
        MimeMessage sent = sentMail();
        assertThat(sent.getRecipients(Message.RecipientType.TO)[0].toString()).isEqualTo("hong.gildong@company.com");
        String password = SentMails.password(sent);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(ExcelEncryption.decrypt(file.bytes(), password)))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("연차 내용");
        }
        // then: 그대로는 엑셀로 열리지 않고, 틀린 비밀번호로는 풀리지 않는다
        assertThatThrownBy(() -> new XSSFWorkbook(new ByteArrayInputStream(file.bytes())))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> ExcelEncryption.decrypt(file.bytes(), password + "x"))
                .isInstanceOf(GeneralSecurityException.class);
        // then: 화면에는 일부를 가린 주소만 돌려준다
        assertThat(file.maskedMailTo()).isEqualTo("ho***@company.com");
    }

    // 같은 비밀번호를 다시 쓰면 지난 메일을 본 사람이 새 파일도 연다. 메일을 보고 옮겨 적으므로 헷갈리는 글자는 뺀다.
    @Test
    @DisplayName("비밀번호는 내려받을 때마다 새로 만들고 헷갈리는 글자가 없다")
    void generatesFreshPasswordEachDownloadWithoutAmbiguousChars() throws Exception {
        // given: 같은 사람이 두 번 내려받는다
        download(hongGildong, "1차", null);
        download(hongGildong, "2차", null);

        // when: 두 메일의 비밀번호를 꺼낸다
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender, times(2)).send(captor.capture());
        String first = SentMails.password(captor.getAllValues().get(0));
        String second = SentMails.password(captor.getAllValues().get(1));

        // then: 서로 다르고, 12자이며 0·O·1·l·I 가 없다
        assertThat(first).isNotEqualTo(second);
        assertThat(List.of(first, second)).allSatisfy(p -> {
            assertThat(p).hasSize(12).matches("[A-Za-z2-9]+");
            assertThat(p).doesNotContain("0", "O", "1", "l", "I");
        });
    }

    // 사유는 꼭 받는다(사용자 결정). 공백·줄바꿈만 넣어 통과하면 사유 칸이 의미가 없다. 엑셀을 만들거나 메일을 보내기 전에 막는다.
    @ParameterizedTest
    @DisplayName("사유가 없거나 공백뿐이면 막는다")
    @NullSource
    @ValueSource(strings = {"", "   ", "\n\t "})
    void rejectsMissingOrBlankReason(String reason) {
        // when & then: INVALID_INPUT, 사유를 적으라는 안내
        assertThatThrownBy(() -> download(hongGildong, reason, null))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("내려받는 사유를 적어 주세요.");
                });
        // then: 엑셀도 메일도 없다. 이벤트 로그에는 사유가 없었다는 사실과 조건이 남는다
        assertThat(builds).isZero();
        verify(mailSender, never()).send(any(MimeMessage.class));
        assertThat(notes).containsExactly("사유 없음", CONDITIONS);
    }

    // 상한(200자) 경계: 200자는 받고 201자는 막는다. 이벤트 로그 상세 칸(1000자)을 사유가 다 차지하지 않게 한다.
    @Test
    @DisplayName("사유는 200자까지 받는다")
    void acceptsReasonUpTo200Chars() {
        // when & then: 200자는 통과
        download(hongGildong, "가".repeat(200), null);
        // when & then: 201자는 막힌다
        assertThatThrownBy(() -> download(hongGildong, "가".repeat(201), null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("사유는 200자까지 적을 수 있습니다."));
        // then: 엑셀은 처음 한 번만 만들었다
        assertThat(builds).isEqualTo(1);
    }

    // admin(관리 전용 계정)은 메일 주소가 없다. 받는 사람을 고르지 않으면 비밀번호가 갈 곳이 없어 파일을 열 수 없다.
    @Test
    @DisplayName("메일 주소가 없는 admin이 받는 사람을 고르지 않으면 막는다")
    void rejectsAdminWithoutEmailWhenNoRecipientChosen() {
        // when & then: 받는 사람을 골라 달라는 안내
        assertThatThrownBy(() -> download(admin, "감사 자료", null))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("비밀번호를 받을 재직자를 골라 주세요");
                });
        assertThat(builds).isZero();
    }

    // admin 이 고른 재직자에게 비밀번호가 가고, 메일에는 누가 내려받았는지가 보여야 받은 사람이 전해 줄 수 있다.
    @Test
    @DisplayName("admin은 고른 재직자의 메일로 비밀번호를 보낸다")
    void adminSendsPasswordToChosenActiveEmployee() throws Exception {
        // when: admin 이 김재직을 받는 사람으로 골라 내려받는다
        ProtectedFile file = download(admin, "감사 자료", 8L);

        // then: 김재직에게 가고, 본문에 내려받은 사람(관리자)과 사유가 있다
        MimeMessage sent = sentMail();
        assertThat(sent.getRecipients(Message.RecipientType.TO)[0].toString()).isEqualTo("kim@company.com");
        assertThat(SentMails.texts(sent)).contains("내려받은 사람: 관리자", "수신자: 김재직", "사유: 감사 자료");
        assertThat(file.maskedMailTo()).isEqualTo("ki***@company.com");
        // then: 이벤트 로그 문구에 받는 사람 이름
        assertThat(notes).contains("비밀번호 받는 사람 김재직");
    }

    // 퇴사자나 메일 주소 없는 계정에게 보내면 비밀번호가 회사 밖으로 나가거나 아무에게도 가지 않는다.
    @Test
    @DisplayName("받는 사람이 퇴사자이거나 메일 주소가 없으면 막는다")
    void rejectsResignedRecipientOrRecipientWithoutEmail() {
        // given: 퇴사한 이퇴사(9), 주소가 없는 계정(10), 관리 전용 계정 자신(1)
        employee(9L, "lee@company.com", "이퇴사", EmployeeStatus.RESIGNED, false);
        employee(10L, "noaddr", "무주소", EmployeeStatus.ACTIVE, false);

        // when & then: 셋 모두 재직자를 다시 고르라는 안내
        for (Long id : List.of(9L, 10L, 1L)) {
            assertThatThrownBy(() -> download(admin, "감사 자료", id))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("메일 주소가 있는 재직자에게만"));
        }
        // then: 엑셀도 메일도 없다
        assertThat(builds).isZero();
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    // 본인 주소가 있는 사람이 남을 고르면 비밀번호를 다른 사람에게 넘겨 파일을 건네는 길이 된다. 본인에게만 보낸다.
    @Test
    @DisplayName("본인 메일이 있는 사람은 남을 받는 사람으로 고를 수 없다")
    void userWithOwnEmailCannotChooseAnotherRecipient() throws Exception {
        // when & then: 홍길동이 김재직을 고르면 막힌다
        assertThatThrownBy(() -> download(hongGildong, "점검", 8L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("본인의 메일로만"));
        verify(mailSender, never()).send(any(MimeMessage.class));

        // when: 자기 번호를 보내면 그대로 본인에게
        download(hongGildong, "점검", 7L);
        // then: 홍길동에게 갔다
        assertThat(sentMail().getRecipients(Message.RecipientType.TO)[0].toString())
                .isEqualTo("hong.gildong@company.com");
    }

    // 메일이 안 가면 비밀번호를 알 길이 없는 파일이 된다(사용자 결정: 그때는 파일도 주지 않는다). 실패 기록에도 비밀번호가 없어야 한다.
    @Test
    @DisplayName("메일이 실패하면 파일을 돌려주지 않고 실패를 기록한다")
    void returnsNoFileAndRecordsFailureWhenMailFails() throws Exception {
        // given: SMTP 가 거부한다
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        doThrow(new MailSendException("smtp down")).when(mailSender).send(captor.capture());

        // when & then: EXPORT_MAIL_FAILED, 파일은 돌려받지 못한다
        assertThatThrownBy(() -> download(hongGildong, "연말 점검", null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EXPORT_MAIL_FAILED));

        // then: 보내려던 메일의 비밀번호는 실패 안내·이벤트 로그 문구·메일 기록 어디에도 없다
        String password = SentMails.password(captor.getValue());
        assertThat(ErrorCode.EXPORT_MAIL_FAILED.defaultMessage()).doesNotContain(password);
        assertThat(notes).noneMatch(n -> n.contains(password));
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> error = ArgumentCaptor.forClass(String.class);
        verify(recorder).record(eq("엑셀 비밀번호 메일"), eq(List.of("hong.gildong@company.com")), eq(List.of()),
                subject.capture(), error.capture());
        assertThat(subject.getValue()).doesNotContain(password);
        assertThat(error.getValue()).isEqualTo("smtp down");
    }

    // 이벤트 로그 "상세"에는 사유·받는 사람·조건이 남아야 하고(사용자 결정: 사유는 이벤트 로그에만), 비밀번호는 절대 없어야 한다.
    // 사유·받는 사람을 앞에 두어 고른 직원이 많아 상세 칸 끝이 잘려도 남게 한다.
    @Test
    @DisplayName("이벤트 로그 문구에는 사유와 받는 사람과 조건이 있고 비밀번호는 없다")
    void auditNoteHasReasonRecipientAndFiltersButNoPassword() throws Exception {
        // when: 줄바꿈이 섞인 사유로 내려받는다
        download(hongGildong, "  연말\n연차 점검  ", null);

        // then: 사유(줄바꿈은 빈칸으로) → 받는 사람 → 조건 순서
        assertThat(notes).containsExactly("사유: 연말 연차 점검", "비밀번호 받는 사람 홍길동", CONDITIONS);
        // then: 비밀번호는 문구에도, 메일 기록의 제목에도 없다
        String password = SentMails.password(sentMail());
        assertThat(notes).noneMatch(n -> n.contains(password));
        verify(recorder).record(eq("엑셀 비밀번호 메일"), anyList(), anyList(),
                argThat(s -> !s.contains(password)), isNull());
    }

    // 범위 밖(팀장)처럼 엑셀 만들기가 막히면 메일을 보내지 않는다. 쓸모없는 비밀번호 메일이 가면 안 된다.
    @Test
    @DisplayName("엑셀 만들기가 막히면 메일을 보내지 않는다")
    void sendsNoMailWhenWorkbookCreationFails() {
        // when & then: 만들기가 FORBIDDEN 이면 그대로 전한다
        assertThatThrownBy(() -> service.export(7L, "점검", null, REPORT, CONDITIONS, () -> {
            throw new BusinessException(ErrorCode.FORBIDDEN, "범위 밖");
        }, notes::add)).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 메일은 없고, 이벤트 로그 문구는 사유·받는 사람·조건까지 남는다
        verify(mailSender, never()).send(any(MimeMessage.class));
        assertThat(notes).containsExactly("사유: 점검", "비밀번호 받는 사람 홍길동", CONDITIONS);
    }

    // 화면 안내("○○ 메일로 보냈습니다")에 주소 전체를 내보내지 않는다. 짧은 주소도 무엇인가는 가린다.
    @Test
    @DisplayName("화면에 보일 주소는 앞 두 글자만 남기고 가린다")
    void masksDisplayedAddressExceptFirstTwoChars() {
        // when & then: 긴 주소는 앞 두 글자, 두 글자 이하는 한 글자만
        assertThat(ProtectedExportService.mask("hong.gildong@company.com")).isEqualTo("ho***@company.com");
        assertThat(ProtectedExportService.mask("ab@company.com")).isEqualTo("a***@company.com");
        assertThat(ProtectedExportService.mask("k@company.com")).isEqualTo("k***@company.com");
    }

    // --- 도우미 ---

    /** 시트 하나("연차 내용")짜리 엑셀을 만드는 내려받기 한 건. 만든 횟수를 센다 */
    private ProtectedFile download(Employee actor, String reason, Long recipientId) {
        Supplier<byte[]> build = () -> {
            builds++;
            try {
                return ExcelEncryptionTest.xlsxWithText("연차 내용");
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        };
        return service.export(actor.getId(), reason, recipientId, REPORT, CONDITIONS, build, notes::add);
    }

    /** 보낸 메일 한 통(한 통만 보냈어야 한다) */
    private MimeMessage sentMail() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender, org.mockito.Mockito.atLeastOnce()).send(captor.capture());
        return captor.getValue();
    }

    /** 저장소에서 찾을 수 있는 직원 */
    private Employee employee(Long id, String email, String name, EmployeeStatus status, boolean system) {
        Employee e = Employee.builder().email(email).name(name).status(status)
                .role(system ? Role.SYSTEM_ADMIN : Role.HR_ADMIN).systemAccount(system).build();
        ReflectionTestUtils.setField(e, "id", id);
        lenient().when(employees.findById(id)).thenReturn(Optional.of(e));
        return e;
    }
}
