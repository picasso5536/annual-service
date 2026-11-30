package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Address;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.lang.reflect.Method;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * AccountMailService 단위 테스트. SMTP 대신 JavaMailSender 목으로 보낸 메시지를 확인한다.
 * 계정 생성(임시 비밀번호)·비밀번호 재설정(1회용 링크) 메일이 바른 주소로 가고, 메일 실패가 요청을 깨지 않으며,
 * 커밋 뒤 별도 스레드에서 보내지고, 비밀 값이 로그에 남지 않는지 본다.
 * 근거: docs/developer/developer-reference.html 6-4장(비밀번호 재설정)·11장(메일과 알림).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("계정 메일 발송")
class AccountMailServiceTest {

    private static final String FROM = "no-reply@company.com";
    private static final String BASE_URL = "https://leave.company.com";
    private static final String TO = "user@company.com";

    @Mock
    private JavaMailSender mailSender;

    // 새 직원은 이 메일 하나로 첫 로그인을 한다. 보내는 주소·받는 사람이 맞고, 이벤트의 임시 비밀번호와 설정의 기준 주소가
    // 글자·HTML 두 본문에 실려야 한다(안내 문구 자체는 AccountMailTemplatesTest 가 본다)
    @Test
    @DisplayName("계정 생성 메일은 로그인 주소와 임시 비밀번호를 담아 보낸다")
    void accountCreatedMailHasLoginUrlAndTempPassword() throws Exception {
        // given: 실제 MimeMessage 를 만들어 주는 가짜 발송기
        stubMimeMessage();

        // when: 홍길동 계정 생성 이벤트를 처리한다
        service().onAccountCreated(new AccountMailEvents.AccountCreated(TO, "홍길동", "Tmp#Pass1234"));

        // then: 보내는 주소·받는 사람·제목, 두 본문 모두 임시 비밀번호, 글자 본문에 설정 기준 주소의 로그인 링크
        MimeMessage message = sentMail();
        assertThat(addresses(message.getFrom())).containsExactly(FROM);
        assertThat(addresses(message.getAllRecipients())).containsExactly(TO);
        assertThat(message.getSubject()).contains("계정이 생성");
        assertThat(part(message, "text/html")).contains("Tmp#Pass1234");
        assertThat(part(message, "text/plain"))
                .contains(BASE_URL + "/login")
                .contains("Tmp#Pass1234");
    }

    // 재설정 링크는 30분·한 번만 쓸 수 있다(개발 문서 5장). 이벤트의 토큰이 설정 기준 주소의 링크로 두 본문에 실려야 한다
    // (유효 시간·무시 안내 문구는 AccountMailTemplatesTest 가 본다)
    @Test
    @DisplayName("재설정 메일은 토큰을 담은 1회용 링크를 보낸다")
    void resetMailHasOneTimeTokenLink() throws Exception {
        // given: 실제 MimeMessage 를 만들어 주는 가짜 발송기
        stubMimeMessage();

        // when: 토큰 abc-DEF_123 재설정 이벤트를 처리한다
        service().onPasswordReset(new AccountMailEvents.PasswordReset(TO, "홍길동", "abc-DEF_123"));

        // then: 받는 사람·제목과, 글자·HTML 두 본문의 토큰 링크
        MimeMessage message = sentMail();
        assertThat(addresses(message.getAllRecipients())).containsExactly(TO);
        assertThat(message.getSubject()).contains("비밀번호 재설정");
        assertThat(part(message, "text/plain")).contains(BASE_URL + "/reset-password?token=abc-DEF_123");
        assertThat(part(message, "text/html")).contains(BASE_URL + "/reset-password?token=abc-DEF_123");
    }

    // 첫 비밀번호 변경 전 비밀번호 찾기 안내(2026-11-23 UI 테스트 피드백)도 다른 계정 메일처럼 본인 주소로 두 본문을 보낸다
    // (안내 문구 자체는 AccountMailTemplatesTest 가 본다)
    @Test
    @DisplayName("첫 비밀번호 변경 전 안내 메일은 본인에게 로그인 주소를 담아 보낸다")
    void firstPasswordGuideMailGoesToOwnerWithLoginUrl() throws Exception {
        // given: 실제 MimeMessage 를 만들어 주는 가짜 발송기
        stubMimeMessage();

        // when: 홍길동 안내 이벤트를 처리한다
        service().onFirstPasswordGuide(new AccountMailEvents.FirstPasswordGuide(TO, "홍길동"));

        // then: 받는 사람·제목과, 글자·HTML 두 본문의 로그인 주소(재설정 링크 없음)
        MimeMessage message = sentMail();
        assertThat(addresses(message.getAllRecipients())).containsExactly(TO);
        assertThat(message.getSubject()).contains("임시 비밀번호로 먼저 로그인");
        assertThat(part(message, "text/plain")).contains(BASE_URL + "/login").doesNotContain("reset-password");
        assertThat(part(message, "text/html")).contains(BASE_URL + "/login");
    }

    // 메일은 커밋 뒤에 보내므로 여기서 예외가 나도 되돌릴 것이 없다. 메일 서버 장애가 오류로 번지면 안 된다(개발 문서 12장)
    @Test
    @DisplayName("SMTP 발송에 실패해도 예외를 던지지 않는다")
    void smtpFailureDoesNotThrow() {
        // given: SMTP 발송이 실패한다
        stubMimeMessage();
        doThrow(new MailSendException("SMTP 연결 실패")).when(mailSender).send(any(MimeMessage.class));

        // when & then: 재설정 메일 처리가 예외 없이 끝난다
        assertThatCode(() -> service().onPasswordReset(
                new AccountMailEvents.PasswordReset(TO, "홍길동", "token")))
                .doesNotThrowAnyException();
    }

    // 이벤트 객체는 디버그 로그 등에 toString 으로 찍힐 수 있다. 임시 비밀번호·토큰이 로그 파일에 남으면 계정을 뺏길 수 있다
    @Test
    @DisplayName("이벤트 로그에 임시 비밀번호와 토큰이 노출되지 않는다")
    void eventLogDoesNotExposeTempPasswordOrToken() {
        // when & then: 두 이벤트의 문자열에는 주소만 있고 비밀 값은 없다
        assertThat(new AccountMailEvents.AccountCreated(TO, "홍길동", "Tmp#Pass1234").toString())
                .contains(TO).doesNotContain("Tmp#Pass1234");
        assertThat(new AccountMailEvents.PasswordReset(TO, "홍길동", "secret-token").toString())
                .contains(TO).doesNotContain("secret-token");
    }

    /** 커밋 전에 보내면 저장이 취소돼도 메일이 나가고, 같은 스레드에서 보내면 SMTP 가 느릴 때 요청이 멈춘다(개발 문서 12장). 애너테이션으로 확인한다. */
    @Test
    @DisplayName("발송은 트랜잭션 커밋 후 비동기로 실행된다")
    void sendsAsyncAfterCommit() throws NoSuchMethodException {
        // when & then: 세 처리 메서드 모두 @Async 이고 커밋 후(AFTER_COMMIT) 이벤트 리스너다
        for (String name : new String[] {"onAccountCreated", "onPasswordReset", "onFirstPasswordGuide"}) {
            Method method = findMethod(name);
            assertThat(method.getAnnotation(Async.class)).as(name + " @Async").isNotNull();
            TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
            assertThat(listener).as(name + " @TransactionalEventListener").isNotNull();
            assertThat(listener.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        }
    }

    // --- 테스트 도구 ---

    // 가짜 메일 발송기와 기본 주소 설정, 메일 기록 없음으로 만든 서비스
    private AccountMailService service() {
        return new AccountMailService(mailSender, new AccountMailProperties(FROM, BASE_URL), MailRecorder.NONE);
    }

    // 가짜 발송기가 실제 MimeMessage 를 만들어 주게 한다(글자·HTML 두 본문을 담는 메일)
    private void stubMimeMessage() {
        when(mailSender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
    }

    // 가짜 발송기에 한 번 넘긴 메일을 꺼낸다
    private MimeMessage sentMail() throws Exception {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        // 실제 발송 때처럼 머리글(Content-Type)을 확정해야 여러 부분으로 된 본문을 종류별로 읽을 수 있다
        MimeMessage message = captor.getValue();
        message.saveChanges();
        return message;
    }

    // 주소 목록을 글자 주소로
    private static String[] addresses(Address[] list) {
        return java.util.Arrays.stream(list).map(a -> ((InternetAddress) a).getAddress()).toArray(String[]::new);
    }

    // 여러 부분으로 된 메일에서 주어진 종류(text/plain, text/html)의 본문을 찾는다
    private static String part(Part p, String type) throws Exception {
        if (p.isMimeType(type)) {
            return (String) p.getContent();
        }
        if (p.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) p.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                String found = part(mp.getBodyPart(i), type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // 이름으로 서비스의 공개 메서드를 찾는다(애너테이션 확인용)
    private static Method findMethod(String name) throws NoSuchMethodException {
        for (Method m : AccountMailService.class.getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        throw new NoSuchMethodException(name);
    }
}
