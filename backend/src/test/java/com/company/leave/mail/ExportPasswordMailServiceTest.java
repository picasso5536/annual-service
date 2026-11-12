package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.LocalDateTime;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 엑셀 비밀번호 메일 발송 실패: 파일을 주지 않고(EXPORT_MAIL_FAILED), 서버 로그에는 받는 주소가 섞일 수 있는 SMTP 오류 원문 대신
 * 예외 종류만 남긴다. 다른 메일 발송과 같은 규칙이다.
 * <p>근거: Fable 점검 2026-11-12 L16, docs/decisions/2026-10-30-encrypted-excel-export.md.
 */
@DisplayName("엑셀 비밀번호 메일 발송")
class ExportPasswordMailServiceTest {

    // L16: 실패 로그에 SMTP 오류 원문을 그대로 써서 "550 ... 받는주소: user unknown" 처럼 받는 주소가 평문 서버 로그에 남았다.
    @Test
    @DisplayName("발송에 실패하면 파일을 주지 않고 서버 로그에는 받는 주소 없이 예외 종류만 남긴다")
    void failureLogsExceptionTypeWithoutRecipientAddress() {
        // given: 받는 주소가 든 SMTP 오류로 실패하는 발송기, 이 클래스의 로그를 받아 볼 수 있게 함
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new MailSendException("550 5.1.1 hong@company.com: Recipient address rejected"))
                .when(sender).send(any(MimeMessage.class));
        ExportPasswordMailService service = new ExportPasswordMailService(sender,
                new AccountMailProperties("no-reply@company.com", "http://localhost"), MailRecorder.NONE);
        ExportPasswordMailTemplates.Mail mail = ExportPasswordMailTemplates.password("연차현황표 엑셀", "report.xlsx",
                "홍길동", "홍길동", LocalDateTime.of(2026, 11, 12, 14, 5), "월말 보고", "Abcdefghjkmn",
                "http://localhost", "/admin/reports");
        Logger logger = (Logger) LoggerFactory.getLogger(ExportPasswordMailService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            // when & then: 보내면 "비밀번호 메일 실패"로 끝난다(파일을 내려보내지 않음)
            assertThatThrownBy(() -> service.send("hong@company.com", mail))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EXPORT_MAIL_FAILED));
        } finally {
            logger.detachAppender(logs);
        }

        // then: 실패 로그에는 예외 종류만 있고 받는 주소·SMTP 원문·비밀번호가 없다
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("발송 실패").contains("MailSendException"));
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                .doesNotContain("hong@company.com").doesNotContain("550").doesNotContain("Abcdefghjkmn"));
    }
}
