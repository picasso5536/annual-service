package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * AccountMailService 단위 테스트. SMTP 대신 JavaMailSender 목으로 보낸 메시지를 확인한다.
 * 계정 생성(임시 비밀번호)·비밀번호 재설정(1회용 링크) 메일이 바른 주소로 가고, 메일 실패가 요청을 깨지 않으며,
 * 커밋 뒤 별도 스레드에서 보내지고, 비밀 값이 로그에 남지 않는지 본다.
 * 근거: docs/developer/developer-guide.md 5장(비밀번호 재설정)·12장(메일과 알림).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("계정 메일 발송")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AccountMailServiceTest {

    private static final String FROM = "no-reply@company.com";
    private static final String BASE_URL = "https://leave.company.com";
    private static final String TO = "user@company.com";

    @Mock
    private JavaMailSender mailSender;

    // 새 직원은 이 메일 하나로 첫 로그인을 한다. 보내는 주소·받는 사람·로그인 주소·임시 비밀번호가 모두 있어야 한다
    @Test
    void 계정_생성_메일은_로그인_주소와_임시_비밀번호를_담아_보낸다() {
        // when: 홍길동 계정 생성 이벤트를 처리한다
        서비스().onAccountCreated(new AccountMailEvents.AccountCreated(TO, "홍길동", "Tmp#Pass1234"));

        // then: 보내는 주소·받는 사람·제목과, 본문의 이름·로그인 주소·임시 비밀번호·변경 안내
        SimpleMailMessage message = 보낸_메일();
        assertThat(message.getFrom()).isEqualTo(FROM);
        assertThat(message.getTo()).containsExactly(TO);
        assertThat(message.getSubject()).contains("계정이 생성");
        assertThat(message.getText())
                .contains("홍길동님")
                .contains(BASE_URL + "/login")
                .contains("Tmp#Pass1234")
                .contains("첫 로그인 시 비밀번호를 변경해야 합니다");
    }

    // 재설정 링크는 30분·한 번만 쓸 수 있다(개발 문서 5장). 받은 사람이 그 제한과, 요청하지 않았을 때 무시하라는 안내를 알아야 한다
    @Test
    void 재설정_메일은_토큰을_담은_1회용_링크와_유효시간을_안내한다() {
        // when: 토큰 abc-DEF_123 재설정 이벤트를 처리한다
        서비스().onPasswordReset(new AccountMailEvents.PasswordReset(TO, "홍길동", "abc-DEF_123"));

        // then: 받는 사람·제목과, 토큰 링크·30분·한 번만·무시 안내
        SimpleMailMessage message = 보낸_메일();
        assertThat(message.getTo()).containsExactly(TO);
        assertThat(message.getSubject()).contains("비밀번호 재설정");
        assertThat(message.getText())
                .contains(BASE_URL + "/reset-password?token=abc-DEF_123")
                .contains("30분")
                .contains("한 번만")
                .contains("요청하지 않았다면 이 메일을 무시하세요");
    }

    // 운영 설정에 기준 주소를 "…/"로 적어도 "//reset-password" 같은 링크가 나오면 안 된다
    @Test
    void 링크_기준_주소_끝에_슬래시가_있어도_주소가_중복되지_않는다() {
        // when: 기준 주소 끝에 / 가 붙은 설정으로 재설정 메일을 보낸다
        new AccountMailService(mailSender, new AccountMailProperties(FROM, BASE_URL + "/"), MailRecorder.NONE)
                .onPasswordReset(new AccountMailEvents.PasswordReset(TO, "홍길동", "token"));

        // then: 링크에 슬래시가 한 번만 들어간다
        assertThat(보낸_메일().getText())
                .contains(BASE_URL + "/reset-password?token=token")
                .doesNotContain(BASE_URL + "//");
    }

    // 메일은 커밋 뒤에 보내므로 여기서 예외가 나도 되돌릴 것이 없다. 메일 서버 장애가 오류로 번지면 안 된다(개발 문서 12장)
    @Test
    void SMTP_발송에_실패해도_예외를_던지지_않는다() {
        // given: SMTP 발송이 실패한다
        doThrow(new MailSendException("SMTP 연결 실패")).when(mailSender).send(any(SimpleMailMessage.class));

        // when & then: 재설정 메일 처리가 예외 없이 끝난다
        assertThatCode(() -> 서비스().onPasswordReset(
                new AccountMailEvents.PasswordReset(TO, "홍길동", "token")))
                .doesNotThrowAnyException();
    }

    // 이벤트 객체는 디버그 로그 등에 toString 으로 찍힐 수 있다. 임시 비밀번호·토큰이 로그 파일에 남으면 계정을 뺏길 수 있다
    @Test
    void 이벤트_로그에_임시_비밀번호와_토큰이_노출되지_않는다() {
        // when & then: 두 이벤트의 문자열에는 주소만 있고 비밀 값은 없다
        assertThat(new AccountMailEvents.AccountCreated(TO, "홍길동", "Tmp#Pass1234").toString())
                .contains(TO).doesNotContain("Tmp#Pass1234");
        assertThat(new AccountMailEvents.PasswordReset(TO, "홍길동", "secret-token").toString())
                .contains(TO).doesNotContain("secret-token");
    }

    /** 커밋 전에 보내면 저장이 취소돼도 메일이 나가고, 같은 스레드에서 보내면 SMTP 가 느릴 때 요청이 멈춘다(개발 문서 12장). 애너테이션으로 확인한다. */
    @Test
    void 발송은_트랜잭션_커밋_후_비동기로_실행된다() throws NoSuchMethodException {
        // when & then: 두 처리 메서드 모두 @Async 이고 커밋 후(AFTER_COMMIT) 이벤트 리스너다
        for (String name : new String[] {"onAccountCreated", "onPasswordReset"}) {
            Method method = findMethod(name);
            assertThat(method.getAnnotation(Async.class)).as(name + " @Async").isNotNull();
            TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
            assertThat(listener).as(name + " @TransactionalEventListener").isNotNull();
            assertThat(listener.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        }
    }

    // --- 테스트 도구 ---

    // 가짜 메일 발송기와 기본 주소 설정, 메일 기록 없음으로 만든 서비스
    private AccountMailService 서비스() {
        return new AccountMailService(mailSender, new AccountMailProperties(FROM, BASE_URL), MailRecorder.NONE);
    }

    // 가짜 발송기에 한 번 넘긴 메일을 꺼낸다
    private SimpleMailMessage 보낸_메일() {
        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        return captor.getValue();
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
