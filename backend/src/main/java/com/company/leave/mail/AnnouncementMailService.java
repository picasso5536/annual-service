package com.company.leave.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 공지 메일 발송. 받는 사람(최대 전 직원)끼리 주소가 보이지 않도록 받는 사람 칸에는 보내는 주소를,
 * 실제 받는 사람은 숨은 참조(BCC)로 넣어 한 통만 보낸다.
 * 요청 트랜잭션이 커밋된 뒤 별도 스레드에서 보내며, 실패는 로그로만 남긴다.
 */
@Service
public class AnnouncementMailService {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementMailService.class);

    private final JavaMailSender mailSender;
    private final AccountMailProperties properties;
    private final MailRecorder recorder;

    public AnnouncementMailService(JavaMailSender mailSender, AccountMailProperties properties, MailRecorder recorder) {
        this.mailSender = mailSender;
        this.properties = properties;
        this.recorder = recorder;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnnouncement(AnnouncementMail mail) {
        if (mail.bcc().isEmpty()) {
            return;
        }
        try {
            mailSender.send(toMimeMessage(mail));
            // 제목(인사관리자가 쓴 글)·주소는 서버 로그에 쓰지 않는다(2026-10-29 추가 결정 1). 자세한 것은 이벤트 로그
            log.info("[공지 메일] 발송 완료: {}명", mail.bcc().size());
            recorder.record("공지 메일", mail.bcc(), List.of(), mail.subject(), null);
        } catch (MailException | MessagingException ex) {
            log.warn("[공지 메일] 발송 실패: {}명 ({})", mail.bcc().size(), ex.getClass().getSimpleName());
            recorder.record("공지 메일", mail.bcc(), List.of(), mail.subject(), ex.getMessage());
        }
    }

    MimeMessage toMimeMessage(AnnouncementMail mail) throws MessagingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(properties.from());
        helper.setTo(properties.from());
        helper.setBcc(mail.bcc().toArray(String[]::new));
        helper.setSubject(mail.subject());
        helper.setText(mail.text(), mail.html());
        return message;
    }
}
