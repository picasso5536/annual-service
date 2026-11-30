package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditLabels;
import com.company.leave.audit.AuditService;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 메일 발송을 이벤트 로그에 남긴다: 동작 "메일 발송", 대상 "메일", 상세에 종류·받는 사람·제목, 실패면 사유.
 * 메일은 커밋 뒤 별도 스레드에서 보내 로그인 사용자가 없으므로 SYSTEM 으로 남긴다. 메일이 실제로 나갔는지 관리자가 확인하는 유일한 기록이다.
 * 근거: AuditMailRecorder 클래스 주석, docs/developer/developer-reference.html 11-1장(메일)·15-3장(이벤트 로그).
 */
@DisplayName("메일 발송 이벤트 로그")
class MailAuditTest {

    private final AuditService auditService = mock(AuditService.class);
    private final AuditMailRecorder recorder = new AuditMailRecorder(auditService);

    // 이벤트 로그 화면은 한글 이름표로 보여 주므로 동작·대상 코드와 이름표도 함께 맞아야 한다
    @Test
    @DisplayName("성공하면 종류 받는 사람 참조 제목을 SYSTEM 으로 남긴다")
    void successRecordsTypeRecipientsCcAndSubjectAsSystem() {
        // when: 참조가 있는 휴가 메일 성공을 기록한다
        recorder.record("휴가 메일", List.of("a@company.com"), List.of("lead@company.com"), "[연차관리] 휴가 승인 안내", null);

        // then: SYSTEM 사용자, mail_send·mail, 상세 "종류 · 받는 사람 (참조) · 제목", 성공으로 남고 이름표는 "메일 발송"·"메일"
        verify(auditService).record(null, "SYSTEM", "mail_send", "mail", null,
                "휴가 메일 · 받는 사람 a@company.com (참조 lead@company.com) · 제목: [연차관리] 휴가 승인 안내", true);
        assertThat(AuditLabels.action("mail_send")).isEqualTo("메일 발송");
        assertThat(AuditLabels.resource("mail")).isEqualTo("메일");
    }

    // 실패 원문은 여러 줄 스택 정보까지 담겨 화면이 지저분해진다. 첫 줄만 사유로 붙이고 참조가 없으면 참조 괄호도 없다
    @Test
    @DisplayName("실패하면 사유를 붙여 실패로 남긴다")
    void failureRecordsWithReason() {
        // when: 두 줄짜리 오류로 실패한 계정 메일을 기록한다
        recorder.record("계정 생성", List.of("new@company.com"), List.of(), "[연차관리] 계정 안내",
                "Connection refused\n  nested exception is: java.net.ConnectException");

        // then: 상세 끝에 "실패: Connection refused"(첫 줄만), 실패로 남는다
        verify(auditService).record(null, "SYSTEM", "mail_send", "mail", null,
                "계정 생성 · 받는 사람 new@company.com · 제목: [연차관리] 계정 안내 · 실패: Connection refused", false);
    }

    // 전원 공지는 수십 명에게 간다. 모두 적으면 상세 칸(1000자)을 넘으므로 10명까지만 적고 나머지는 인원수로
    @Test
    @DisplayName("받는 사람이 많으면 10명까지 적고 나머지는 인원만 적는다")
    void listsUpTo10RecipientsThenCount() {
        // given: 받는 사람 13명
        List<String> many = IntStream.rangeClosed(1, 13).mapToObj(i -> "u" + i + "@company.com").toList();

        // when: 상세 문구를 만든다
        String detail = AuditMailRecorder.detail("공지 메일", many, List.of(), "공지", null);

        // then: 10번째 뒤에 "외 3명", 11번째부터는 주소가 없다
        assertThat(detail).contains("u10@company.com 외 3명").doesNotContain("u11@");
    }

    // 이벤트 로그 DB 쓰기가 실패해도 메일 발송 처리(다음 메일 포함)가 멈추면 안 된다
    @Test
    @DisplayName("기록이 실패해도 메일 흐름을 깨지 않는다")
    void auditFailureDoesNotBreakMailFlow() {
        // given: 이벤트 로그 저장이 실패한다
        doThrow(new IllegalStateException("db down")).when(auditService)
                .record(any(), anyString(), anyString(), anyString(), any(), anyString(), anyBoolean());

        // when & then: 기록 호출이 예외 없이 끝난다(예외가 나면 테스트가 실패한다)
        recorder.record("휴가 메일", List.of("a@company.com"), List.of(), "제목", null); // 예외 없이 끝난다
    }

    // 기록기만 따로 맞아도 메일 서비스가 성공·실패 때 실제로 기록기를 부르지 않으면 소용없다. 두 경우를 이어서 확인한다
    @Test
    @DisplayName("휴가 메일은 보내면 성공을 보내지 못하면 실패를 남긴다")
    void leaveMailRecordsSuccessOrFailure() {
        // given: 기록을 목록에 모으는 휴가 메일 서비스, 같은 메일 하나
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        List<String> results = new ArrayList<>();
        LeaveMailService service = new LeaveMailService(sender,
                new AccountMailProperties("no-reply@company.com", "http://localhost"),
                (kind, to, cc, subject, error) -> results.add(kind + "|" + to + "|" + (error == null ? "성공" : "실패")));
        LeaveMail mail = new LeaveMail(List.of("a@company.com"), "[연차관리] 휴가 결재 요청", "본문", "<p>본문</p>", null, null);

        // when: 한 번은 정상 발송, SMTP 를 고장 낸 뒤 한 번 더 발송한다
        service.onLeaveMail(mail);
        doThrow(new MailSendException("smtp down")).when(sender).send(any(MimeMessage.class));
        service.onLeaveMail(mail);

        // then: 성공 한 줄, 실패 한 줄이 순서대로 기록됐다
        assertThat(results).containsExactly("휴가 메일|[a@company.com]|성공", "휴가 메일|[a@company.com]|실패");
    }

    // 새 API·동작을 만들면 AuditLabels 에 이름표를 달아야 이벤트 로그에 영문 코드가 그대로 보이지 않는다(CLAUDE.md 감사 로그 규칙)
    @Test
    @DisplayName("공휴일 라이선스 대상과 동기화 동작도 한글로 보인다")
    void holidayLicenseTargetsAndSyncActionsShowInKorean() {
        // when & then: 공휴일·라이선스 대상, 동기화·금지 기간 자동 반려·비밀번호 찾기 요청 동작의 한글 이름표
        assertThat(AuditLabels.resource("holidays")).isEqualTo("공휴일");
        assertThat(AuditLabels.resource("license")).isEqualTo("라이선스");
        assertThat(AuditLabels.action("sync")).isEqualTo("동기화");
        assertThat(AuditLabels.action("blackout_reject")).isEqualTo("금지 기간 자동 반려");
        assertThat(AuditLabels.action("PASSWORD_RESET_REQUEST")).isEqualTo("비밀번호 찾기 요청");
    }
}
