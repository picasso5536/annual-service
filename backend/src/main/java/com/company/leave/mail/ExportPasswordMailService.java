package com.company.leave.mail;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * 엑셀 파일 비밀번호 메일 발송. 다른 메일과 달리 <b>요청 안에서 바로(동기로)</b> 보내고, 실패하면 예외를 던진다:
 * 메일이 가지 않으면 비밀번호를 알 길이 없는 파일이 되므로 파일도 주지 않는다(2026-10-30 사용자 결정).
 * <p>비밀번호는 본문에만 있다. 서버 로그·이벤트 로그(메일 발송 기록은 종류·받는 사람·제목, 실패면 SMTP 오류 첫 줄)에
 * 남지 않고, 실패 안내에도 SMTP 원문 대신 정해 둔 문장만 쓴다. 서버 로그에는 받는 주소도 쓰지 않는다(예외 종류만). SMTP 가 늦으면 application.yml 의 시간 제한(연결 5초, 응답 10초)에서 끊긴다.
 */
@Service
@RequiredArgsConstructor
public class ExportPasswordMailService {

    /** 이벤트 로그(메일 발송)에 남는 종류 이름 */
    static final String KIND = "엑셀 비밀번호 메일";

    private static final Logger log = LoggerFactory.getLogger(ExportPasswordMailService.class);

    private final JavaMailSender mailSender;
    private final AccountMailProperties properties;
    private final MailRecorder recorder;

    /** 화면 바로가기 링크의 기준 주소(APP_ORIGIN) */
    public String linkBaseUrl() {
        return properties.linkBaseUrl();
    }

    /**
     * 한 사람에게 보낸다. 실패하면 {@link ErrorCode#EXPORT_MAIL_FAILED}.
     *
     * @param to 받는 주소(메일 주소가 있는 재직자)
     */
    public void send(String to, ExportPasswordMailTemplates.Mail mail) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(properties.from());
            helper.setTo(to);
            helper.setSubject(mail.subject());
            helper.setText(mail.content().text(), mail.content().html());
            mailSender.send(message);
        } catch (MailException | MessagingException ex) {
            // 받는 주소·본문(비밀번호)은 서버 로그에 쓰지 않는다. SMTP 오류 문장에는 받는 주소가 섞일 수 있어(예: "550 ...
            // ho@company.com: user unknown") 로그에는 예외 종류만, 원문은 이벤트 로그(암호화)에 남긴다. 다른 메일과 같다
            // (Fable 점검 2026-11-12 L16)
            log.warn("[{}] 발송 실패 ({})", KIND, ex.getClass().getSimpleName());
            recorder.record(KIND, List.of(to), List.of(), mail.subject(), ex.getMessage());
            throw new BusinessException(ErrorCode.EXPORT_MAIL_FAILED);
        }
        log.info("[{}] 발송 완료", KIND);
        recorder.record(KIND, List.of(to), List.of(), mail.subject(), null);
    }
}
