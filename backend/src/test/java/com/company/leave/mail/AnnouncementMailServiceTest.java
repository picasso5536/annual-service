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
 * 공지 메일 발송: 받는 사람 칸은 보내는 주소, 실제 받는 사람은 숨은 참조로 한 통. 받는 사람이 없으면 보내지 않고,
 * 발송 실패는 삼킨다(요청 처리에 영향 없음).
 * 공지(금지 기간·일정 변경)는 재직자 전원에게도 가므로 서로의 주소가 드러나면 안 된다.
 * 근거: docs/policy/policy-overview.md 5장(금지 기간 안내)·11장(부서 일정 알림), docs/developer/developer-reference.html 11-1장(메일).
 */
@DisplayName("공지 메일 발송")
class AnnouncementMailServiceTest {

    private JavaMailSender sender;
    private AnnouncementMailService service;

    // 실제 MimeMessage 를 만들어 주는 가짜 발송기와, 보내는 주소가 no-reply 인 공지 메일 서비스를 준비한다
    @BeforeEach
    void setUp() {
        sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        service = new AnnouncementMailService(sender,
                new AccountMailProperties("no-reply@company.com", "http://localhost"), MailRecorder.NONE);
    }

    /** 전원 공지를 받는 사람 칸에 모두 넣으면 전 직원 주소가 서로에게 보인다. 한 명씩 보내면 사건마다 수십 통이 된다. */
    @Test
    @DisplayName("받는 사람끼리 주소가 보이지 않게 숨은 참조로 한 통만 보낸다")
    void sendsOneMailWithBccSoRecipientsAreHidden() throws Exception {
        // when: 두 사람에게 금지 기간 추가 공지를 보낸다
        service.onAnnouncement(new AnnouncementMail(List.of("a@company.com", "b@company.com"),
                "[연차관리] 연차 사용 금지 기간 추가", "본문", "<p>본문</p>"));

        // then: 한 통만 보냈고, 받는 사람 칸은 보내는 주소, 숨은 참조에 두 사람, 보낸 사람·제목도 맞다
        MimeMessage sent = sent();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("no-reply@company.com");
        assertThat(sent.getRecipients(Message.RecipientType.BCC))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("a@company.com", "b@company.com");
        assertThat(((InternetAddress) sent.getFrom()[0]).getAddress()).isEqualTo("no-reply@company.com");
        assertThat(sent.getSubject()).isEqualTo("[연차관리] 연차 사용 금지 기간 추가");
    }

    // 운영 설정은 보내는 주소에 표시 이름을 붙인다("연차관리 <…>"). 그 글자 그대로 받는 사람 칸에 넣으면 주소로 읽히지 않는다.
    @Test
    @DisplayName("보내는 주소에 표시 이름이 붙어 있어도 받는 사람 칸에는 그 주소가 들어간다")
    void displayNameSenderStillPutsAddressInToField() throws Exception {
        // given: 보내는 주소에 표시 이름이 붙은 설정의 공지 메일 서비스
        AnnouncementMailService named = new AnnouncementMailService(sender,
                new AccountMailProperties("연차관리 <no-reply@company.com>", "http://localhost"), MailRecorder.NONE);

        // when: 두 사람에게 공지를 보낸다
        named.onAnnouncement(new AnnouncementMail(List.of("a@company.com", "b@company.com"), "제목", "본문", "<p>본문</p>"));

        // then: 한 통, 받는 사람 칸은 보내는 주소, 숨은 참조에 두 사람
        MimeMessage sent = sent();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("no-reply@company.com");
        assertThat(sent.getRecipients(Message.RecipientType.BCC))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("a@company.com", "b@company.com");
    }

    // HTML 을 못 그리는 메일 프로그램도 읽을 수 있게 두 형식을 함께(multipart/alternative) 넣어야 한다
    @Test
    @DisplayName("HTML 본문과 일반 텍스트 본문을 함께 담는다")
    void includesHtmlAndPlainTextBodies() throws Exception {
        // when: 일반 텍스트·HTML 본문이 다른 공지를 보낸다
        service.onAnnouncement(new AnnouncementMail(List.of("a@company.com"), "제목", "plain body", "<p>html body</p>"));

        // then: 보낸 메일 원문에 multipart/alternative 와 두 본문이 모두 있다
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        sent().writeTo(raw);
        assertThat(raw.toString(StandardCharsets.UTF_8))
                .contains("multipart/alternative")
                .contains("text/plain").contains("plain body")
                .contains("text/html").contains("<p>html body</p>");
    }

    // 받는 사람 없이 보내면 SMTP 가 거절하거나, 보내는 주소(받는 사람 칸)에만 메일이 쌓인다
    @Test
    @DisplayName("받는 사람이 없으면 보내지 않는다")
    void doesNotSendWithoutRecipients() {
        // when: 받는 사람 없는 공지를 처리한다
        service.onAnnouncement(new AnnouncementMail(List.of(), "제목", "본문", "<p>본문</p>"));

        // then: 발송하지 않았다
        verify(sender, never()).send(any(MimeMessage.class));
    }

    // 공지는 저장이 끝난 뒤 보내므로 메일 서버 장애가 금지 기간·일정 저장을 실패로 만들면 안 된다
    @Test
    @DisplayName("발송에 실패해도 예외를 밖으로 던지지 않는다")
    void sendFailureDoesNotThrow() {
        // given: SMTP 발송이 실패한다
        doThrow(new MailSendException("SMTP 연결 실패")).when(sender).send(any(MimeMessage.class));

        // when & then: 공지 처리가 예외 없이 끝난다
        assertThatCode(() -> service.onAnnouncement(
                new AnnouncementMail(List.of("a@company.com"), "제목", "본문", "<p>본문</p>")))
                .doesNotThrowAnyException();
    }

    // 가짜 발송기에 한 번 넘긴 메일을 꺼낸다
    private MimeMessage sent() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(captor.capture());
        return captor.getValue();
    }
}
