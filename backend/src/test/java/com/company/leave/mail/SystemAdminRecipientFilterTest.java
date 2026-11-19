package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import jakarta.mail.Address;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 시스템 관리자에게는 어떤 메일도 보내지 않는다(2026-11-19 사용자 결정). 모든 메일이 지나는 {@code JavaMailSender} 빈을
 * {@link SystemAdminRecipientFilter} 로 감싸, SYSTEM_ADMIN 권한 줄이 있는 직원의 주소를 받는 사람·참조·숨은 참조에서 빼고
 * 남는 사람이 없으면 보내지 않는다. 판단은 로그인 아이디가 아니라 권한으로 한다. 앱 알림은 이 경로가 아니라 그대로 간다.
 * 엑셀 비밀번호 메일은 관리 계정이 고른 다른 직원에게 가므로 그대로 보내져야 한다(docs/decisions/2026-10-30-encrypted-excel-export.md).
 */
@DisplayName("시스템 관리자 메일 차단")
class SystemAdminRecipientFilterTest {

    // 공통 준비: 시스템 관리자(ID 1, 주소가 있다고 가정)와 직원 두 명(ID 2·3), 실제로 보내는 발송기는 목
    private static final String ADMIN = "sysadmin@company.com";
    private static final String HONG = "hong@company.com";
    private static final String KIM = "kim@company.com";

    private final JavaMailSender delegate = mock(JavaMailSender.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private SystemAdminRecipientFilter filter;

    @BeforeEach
    void setUp() {
        when(delegate.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        lenient().when(employees.findIdsByRole(Role.SYSTEM_ADMIN)).thenReturn(List.of(1L));
        lenient().when(employees.findByEmail(anyString())).thenReturn(Optional.empty());
        lenient().when(employees.findByEmail(ADMIN)).thenReturn(Optional.of(employee(1L, ADMIN)));
        lenient().when(employees.findByEmail(HONG)).thenReturn(Optional.of(employee(2L, HONG)));
        lenient().when(employees.findByEmail(KIM)).thenReturn(Optional.of(employee(3L, KIM)));
        filter = new SystemAdminRecipientFilter(delegate, () -> employees);
    }

    // 결재 메일처럼 받는 사람·참조가 여럿일 때 시스템 관리자만 빠지고 나머지는 그대로 받아야 한다.
    @Test
    @DisplayName("여러 명에게 가는 메일에서 시스템 관리자 주소만 뺀다")
    void removesAdminFromMultiRecipientMail() throws Exception {
        // given: 받는 사람 홍길동·시스템 관리자, 참조 시스템 관리자·김철수
        MimeMessage message = message(new String[] {HONG, ADMIN}, new String[] {ADMIN, KIM});

        // when: 보낸다
        filter.send(message);

        // then: 한 통이 나가고 받는 사람은 홍길동, 참조는 김철수만 남는다
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(delegate).send(sent.capture());
        assertThat(addresses(sent.getValue(), RecipientType.TO)).containsExactly(HONG);
        assertThat(addresses(sent.getValue(), RecipientType.CC)).containsExactly(KIM);
    }

    // 받는 사람이 시스템 관리자뿐이면 빈 메일을 보내거나 관리자에게 보내지 말고 아예 보내지 않아야 한다.
    @Test
    @DisplayName("받는 사람이 시스템 관리자뿐이면 보내지 않는다")
    void skipsMailWhenOnlyAdminRemains() throws Exception {
        // given: 받는 사람과 숨은 참조가 모두 시스템 관리자
        MimeMessage message = message(new String[] {ADMIN}, null);
        message.setRecipients(RecipientType.BCC, ADMIN);

        // when: 보낸다
        filter.send(message);

        // then: 실제 발송기는 불리지 않는다
        verify(delegate, never()).send(any(MimeMessage.class));
        verify(delegate, never()).send(any(MimeMessage[].class));
    }

    // 관리자가 없는 평소 메일은 받는 사람이 하나도 바뀌지 않아야 한다(이 필터가 다른 메일을 망가뜨리면 안 된다).
    @Test
    @DisplayName("시스템 관리자가 없는 메일은 그대로 보낸다")
    void leavesNormalMailUntouched() throws Exception {
        // given: 받는 사람 홍길동, 참조 김철수
        MimeMessage message = message(new String[] {HONG}, new String[] {KIM});

        // when: 보낸다
        filter.send(message);

        // then: 같은 메일이 받는 사람·참조 그대로 나간다
        verify(delegate).send(message);
        assertThat(addresses(message, RecipientType.TO)).containsExactly(HONG);
        assertThat(addresses(message, RecipientType.CC)).containsExactly(KIM);
    }

    // 관리 계정이 엑셀을 내려받으면 비밀번호 메일은 고른 다른 직원에게 간다. 이 메일까지 막히면 파일을 받을 수 없다.
    @Test
    @DisplayName("관리 계정의 엑셀 비밀번호 메일은 고른 다른 직원에게 그대로 보낸다")
    void exportPasswordMailToOtherEmployeeIsStillSent() throws Exception {
        // given: 필터를 거치는 엑셀 비밀번호 메일 서비스, 받는 사람은 관리 계정이 고른 홍길동
        ExportPasswordMailService service = new ExportPasswordMailService(filter,
                new AccountMailProperties("no-reply@company.com", "http://localhost"), MailRecorder.NONE);
        ExportPasswordMailTemplates.Mail mail = ExportPasswordMailTemplates.password("연차현황표 엑셀", "report.xlsx",
                "시스템관리자", "홍길동", LocalDateTime.of(2026, 11, 19, 10, 0), "월말 보고", "Abcdefghjkmn",
                "http://localhost", "/admin/reports");

        // when: 보낸다
        service.send(HONG, mail);

        // then: 홍길동에게 한 통이 나간다
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(delegate).send(sent.capture());
        assertThat(addresses(sent.getValue(), RecipientType.TO)).containsExactly(HONG);
    }

    // 관리자인지 확인하지 못했는데 그냥 보내면 막으려던 메일이 샐 수 있다. 보내지 않고 메일 실패로 돌려준다.
    @Test
    @DisplayName("시스템 관리자인지 확인하지 못하면 보내지 않고 메일 실패로 알린다")
    void failsClosedWhenLookupFails() throws Exception {
        // given: 권한 조회에서 DB 오류
        when(employees.findIdsByRole(Role.SYSTEM_ADMIN)).thenThrow(new DataAccessResourceFailureException("db down"));
        MimeMessage message = message(new String[] {HONG}, null);

        // when & then: 메일 실패 예외(서비스들이 잡는 MailException)이고 발송기는 불리지 않는다
        assertThatThrownBy(() -> filter.send(message)).isInstanceOf(MailPreparationException.class);
        verify(delegate, never()).send(any(MimeMessage.class));
    }

    // 감싸기는 빈 후처리기가 한다: 메일 서비스가 주입받는 발송기가 필터여야 지금과 앞으로의 모든 메일에 규칙이 걸린다.
    @Test
    @DisplayName("앱의 메일 발송기 빈은 시스템 관리자 메일 차단으로 감싸여 주입된다")
    void mailSenderBeanIsWrappedByFilter() {
        // given: 메일 발송기 빈과 차단 설정만 있는 작은 컨텍스트
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EmployeeRepository.class, () -> employees);
            context.registerBean("mailSender", JavaMailSender.class, () -> delegate);
            context.register(SystemAdminMailGuardConfig.class);

            // when: 컨텍스트를 띄운다
            context.refresh();

            // then: 꺼낸 발송기는 필터다
            assertThat(context.getBean(JavaMailSender.class)).isInstanceOf(SystemAdminRecipientFilter.class);
        }
    }

    // --- 테스트 도구 ---

    // 받는 사람·참조를 넣은 메일
    private MimeMessage message(String[] to, String[] cc) throws Exception {
        MimeMessage message = filter.createMimeMessage();
        message.setFrom("no-reply@company.com");
        message.setSubject("제목");
        message.setText("본문");
        if (to != null) {
            message.setRecipients(RecipientType.TO, String.join(",", to));
        }
        if (cc != null) {
            message.setRecipients(RecipientType.CC, String.join(",", cc));
        }
        return message;
    }

    // 그 칸의 주소 목록(없으면 빈 목록)
    private static List<String> addresses(MimeMessage message, RecipientType type) throws Exception {
        Address[] addresses = message.getRecipients(type);
        return addresses == null ? List.of() : Arrays.stream(addresses)
                .map(a -> ((InternetAddress) a).getAddress()).toList();
    }

    // ID 와 주소만 있는 직원
    private static Employee employee(long id, String email) {
        Employee employee = Employee.builder().email(email).passwordHash("h").name("직원" + id).build();
        ReflectionTestUtils.setField(employee, "id", id);
        return employee;
    }
}
