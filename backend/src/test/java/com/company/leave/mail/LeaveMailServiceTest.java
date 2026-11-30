package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 휴가 결재 메일 발송(LeaveMailService)을 검증한다.
 * 신청 건 하나의 메일들이 메일함에서 한 대화로 묶이도록 Message-ID·In-Reply-To·References 머리글을 바르게 넣고,
 * 담당 팀장은 참조(CC)로, 휴가 메일 참조 안내는 숨은 참조(BCC) 한 통으로 보낸다. 메일 실패는 요청을 깨지 않는다.
 * 근거: docs/developer/developer-reference.html 11장(메일과 알림, 휴가 메일 참조), docs/policy/policy-overview.md 8-1장, LeaveMailTemplates 클래스 주석.
 */
@DisplayName("휴가 결재 메일 발송")
class LeaveMailServiceTest {

    private JavaMailSender sender;
    private LeaveMailService service;

    // 실제 MimeMessage 를 만들어 주는 가짜 발송기와, 보내는 주소가 no-reply 인 휴가 메일 서비스를 준비한다
    @BeforeEach
    void setUp() {
        sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        service = new LeaveMailService(sender,
                new AccountMailProperties("no-reply@company.com", "http://localhost"), MailRecorder.NONE);
    }

    /** 대화의 첫 메일 ID 를 우리가 정해 둬야 뒤따르는 답장(승인·반려 등)이 같은 대화에 붙는다. 메일 서버가 ID 를 새로 만들면 묶이지 않는다. */
    @Test
    @DisplayName("대화의 첫 메일은 정한 Message-ID로 한 통에 모든 받는 사람에게 보낸다")
    void firstMailUsesGivenMessageIdAndOneMailForAllRecipients() throws Exception {
        // when: 두 사람에게 정해 둔 Message-ID 로 결재 요청 메일을 보낸다
        service.onLeaveMail(new LeaveMail(List.of("a@company.com", "b@company.com"), "[연차관리] 휴가 결재 요청",
                "본문", "<p>본문</p>", "<leave-1-0.hr@company.com>", null));

        // then: Message-ID 가 그대로, 답장 머리글은 없고, 받는 사람 두 명·제목·보낸 사람이 맞다
        MimeMessage sent = sent();
        assertThat(sent.getHeader("Message-ID", null)).isEqualTo("<leave-1-0.hr@company.com>");
        assertThat(sent.getHeader("In-Reply-To")).isNull();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress())
                .containsExactly("a@company.com", "b@company.com");
        assertThat(sent.getSubject()).isEqualTo("[연차관리] 휴가 결재 요청");
        assertThat(((InternetAddress) sent.getFrom()[0]).getAddress()).isEqualTo("no-reply@company.com");
    }

    // 답장은 첫 메일 ID 를 In-Reply-To·References 에 넣어야 메일 프로그램이 같은 대화로 묶는다. 답장에 같은 Message-ID 를 또 쓰면 안 된다
    @Test
    @DisplayName("답장은 In-Reply-To와 References로 같은 대화에 묶는다")
    void replyThreadsWithInReplyToAndReferences() throws Exception {
        // when: 신청자 대화 첫 메일에 대한 답장을 보낸다
        service.onLeaveMail(new LeaveMail(List.of("a@company.com"), "RE: [연차관리] 휴가 신청 접수", "본문", "<p>본문</p>",
                null, "<leave-1-0.applicant@company.com>"));

        // then: In-Reply-To·References 가 첫 메일 ID 이고, 정해 둔 Message-ID 는 넣지 않는다
        MimeMessage sent = sent();
        assertThat(sent.getHeader("In-Reply-To", null)).isEqualTo("<leave-1-0.applicant@company.com>");
        assertThat(sent.getHeader("References", null)).isEqualTo("<leave-1-0.applicant@company.com>");
        assertThat(sent.getHeader("Message-ID")).isNull();
    }

    /**
     * 담당 팀장이 아닌 사람이 처리한 결과는 신청자에게 보내면서 팀장을 참조로 건다. 팀장 메일함에서는 결재 요청 대화에
     * 이어 붙어야 하므로 References 에 신청자 대화와 결재 요청 대화의 첫 메일 ID 를 모두 넣는다(LeaveMailTemplates 주석).
     */
    @Test
    @DisplayName("참조와 References를 함께 보내면 두 대화의 첫 메일 ID를 모두 넣는다")
    void ccWithReferencesIncludesBothThreadFirstIds() throws Exception {
        // when: 신청자에게 팀장 참조로, 두 대화 ID 를 References 에 담아 답장을 보낸다
        service.onLeaveMail(new LeaveMail(List.of("emp@company.com"), List.of("lead@company.com"),
                "RE: [연차관리] 휴가 - 홍길동 연차 2026-10-14", "본문", "<p>본문</p>", null,
                "<leave-1-0.applicant@company.com>",
                List.of("<leave-1-0.applicant@company.com>", "<leave-1-0.approver@company.com>")));

        // then: 받는 사람은 신청자, 참조는 팀장, In-Reply-To 는 신청자 대화, References 는 두 ID 를 공백으로 이은 값
        MimeMessage sent = sent();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("emp@company.com");
        assertThat(sent.getRecipients(Message.RecipientType.CC))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("lead@company.com");
        assertThat(sent.getHeader("In-Reply-To", null)).isEqualTo("<leave-1-0.applicant@company.com>");
        assertThat(sent.getHeader("References", null))
                .isEqualTo("<leave-1-0.applicant@company.com> <leave-1-0.approver@company.com>");
    }

    // 빈 CC 머리글이 붙으면 일부 메일 서버가 거절하거나 빈 참조 줄이 보인다
    @Test
    @DisplayName("참조가 없으면 CC 헤더를 넣지 않는다")
    void omitsCcHeaderWithoutCc() throws Exception {
        // when: 참조 없이 보낸다
        service.onLeaveMail(new LeaveMail(List.of("a@company.com"), "제목", "본문", "<p>본문</p>", null, null));

        // then: CC 가 없다
        assertThat(sent().getRecipients(Message.RecipientType.CC)).isNull();
    }

    // HTML 을 못 그리는 메일 프로그램도 읽을 수 있게 두 형식을 함께(multipart/alternative) 넣어야 한다
    @Test
    @DisplayName("HTML 본문과 일반 텍스트 본문을 함께 담는다")
    void includesHtmlAndPlainTextBodies() throws Exception {
        // when: 일반 텍스트·HTML 본문이 다른 메일을 보낸다
        service.onLeaveMail(new LeaveMail(List.of("a@company.com"), "제목", "plain body", "<p>html body</p>",
                null, null));

        // then: 보낸 메일 원문에 multipart/alternative 와 두 본문이 모두 있다
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        sent().writeTo(raw);
        assertThat(raw.toString(StandardCharsets.UTF_8))
                .contains("multipart/alternative")
                .contains("text/plain").contains("plain body")
                .contains("text/html").contains("<p>html body</p>");
    }

    // 메일 주소가 없는 사람만 남은 경우 등: 받는 사람 없이 보내면 SMTP 가 거절한다
    @Test
    @DisplayName("받는 사람이 없으면 보내지 않는다")
    void skipsSendingWithoutRecipients() {
        // when: 받는 사람 없는 메일을 처리한다
        service.onLeaveMail(new LeaveMail(List.of(), "제목", "본문", "<p>본문</p>", null, null));

        // then: 발송하지 않았다
        verify(sender, never()).send(any(MimeMessage.class));
    }

    // 메일은 커밋 뒤에 보낸다. 메일 서버 장애가 신청·승인 요청을 실패로 만들면 안 된다(개발 문서 12장)
    @Test
    @DisplayName("발송에 실패해도 예외를 밖으로 던지지 않는다")
    void sendFailureDoesNotThrow() {
        // given: SMTP 발송이 실패한다
        doThrow(new MailSendException("SMTP down")).when(sender).send(any(MimeMessage.class));

        // when & then: 메일 처리가 예외 없이 끝난다
        assertThatCode(() -> service.onLeaveMail(new LeaveMail(List.of("a@company.com"), "제목", "본문", "<p>본문</p>", null, null)))
                .doesNotThrowAnyException();
    }

    // --- 휴가 참조 안내(개인 설정 › 휴가 메일 참조) ---

    /**
     * 참조 안내는 고른 사람이 없으면 재직자 전원에게 간다(정책 8-1장). 받는 사람 칸에 모두 넣으면 서로 주소가 보이고,
     * 한 명씩 보내면 사건마다 수십 통이라 숨은 참조 한 통으로 보낸다. 이벤트 로그에는 "휴가 참조 메일"로 남아야 한다.
     */
    @Test
    @DisplayName("참조 안내는 받는 사람끼리 주소가 보이지 않게 숨은 참조 한 통으로 보내고 메일 기록에 남긴다")
    void ccNoticeGoesAsOneBccMailAndIsLogged() throws Exception {
        // given: 메일 기록을 확인할 수 있는 서비스
        MailRecorder recorder = mock(MailRecorder.class);
        LeaveMailService withRecorder = new LeaveMailService(sender,
                new AccountMailProperties("no-reply@company.com", "http://localhost"), recorder);

        // when: 두 사람에게 휴가 승인 참조 안내를 보낸다
        withRecorder.onLeaveCcMail(new LeaveCcMail(List.of("c@company.com", "d@company.com"),
                "[연차관리] 홍길동님 휴가 승인 안내 (2026-11-03)", "본문", "<p>본문</p>"));

        // then: 받는 사람 칸은 보내는 주소, 참조는 없고, 숨은 참조에 두 사람, 메일 기록에 참조 메일 종류로 남는다
        MimeMessage sent = sent();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("no-reply@company.com");
        assertThat(sent.getRecipients(Message.RecipientType.CC)).isNull();
        assertThat(sent.getRecipients(Message.RecipientType.BCC))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("c@company.com", "d@company.com");
        verify(recorder).record(LeaveMailService.CC_KIND, List.of("c@company.com", "d@company.com"), List.of(),
                "[연차관리] 홍길동님 휴가 승인 안내 (2026-11-03)", null);
    }

    // 묶음 신청 자동 승인의 참조 안내는 날짜마다 한 통이고 둘째부터는 첫 안내의 답장이다(2026-10-26 M-02 피드백).
    // 헤더가 빠지면 메일함에 날짜별 안내가 흩어진다
    @Test
    @DisplayName("참조 안내 답장은 In-Reply-To와 References로 첫 안내에 붙는다")
    void ccNoticeReplyThreadsToFirstNotice() throws Exception {
        // when: 둘째 날짜의 참조 안내(첫 안내에 답장)를 보낸다
        service.onLeaveCcMail(new LeaveCcMail(List.of("c@company.com"),
                "RE: [연차관리] 홍길동님 휴가 승인 안내 (11/5)", "본문", "<p>본문</p>", null,
                "<leave-batch-101-0.cc@company.com>"));

        // then: 첫 안내에 답장으로 붙고 자기 Message-ID 는 정하지 않는다
        MimeMessage sent = sent();
        assertThat(sent.getHeader("In-Reply-To", null)).isEqualTo("<leave-batch-101-0.cc@company.com>");
        assertThat(sent.getHeader("References", null)).isEqualTo("<leave-batch-101-0.cc@company.com>");
        assertThat(sent.getHeader("Message-ID")).isNull();
    }

    // 고른 사람이 담당 팀장뿐이면 받을 사람이 없다(정책 8-1장). 이때 보내는 주소에만 빈 메일이 가면 안 된다
    @Test
    @DisplayName("참조 안내를 받을 사람이 없으면 보내지 않는다")
    void skipsCcNoticeWithoutRecipients() {
        // when: 받을 사람 없는 참조 안내를 처리한다
        service.onLeaveCcMail(new LeaveCcMail(List.of(), "제목", "본문", "<p>본문</p>"));

        // then: 발송하지 않았다
        verify(sender, never()).send(any(MimeMessage.class));
    }

    // 가짜 발송기에 한 번 넘긴 메일을 꺼낸다
    private MimeMessage sent() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(captor.capture());
        return captor.getValue();
    }
}
