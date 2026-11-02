package com.company.leave.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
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
 * 휴가 결재 메일 발송(신청·승인·반려·취소).
 * <p>{@link AccountMailService} 와 같이 요청 트랜잭션이 <b>커밋된 뒤</b> 별도 스레드에서 보내고,
 * 실패는 로그로만 남긴다(결재 처리에 영향 없음).
 * <p>같은 신청 건의 메일은 Message-ID / In-Reply-To / References 헤더로 한 대화로 묶는다. 담당 팀장을 참조(CC)로 건
 * 메일은 References 에 신청자 대화와 결재 요청 대화의 첫 메일 ID 를 함께 넣어 두 사람 모두 기존 대화에 붙게 한다.
 * 미리 정한 Message-ID 는 JavaMailSenderImpl 이 발송 시 그대로 유지한다.
 */
@Service
public class LeaveMailService {

    private static final Logger log = LoggerFactory.getLogger(LeaveMailService.class);

    private final JavaMailSender mailSender;
    private final AccountMailProperties properties;
    private final MailRecorder recorder;

    public LeaveMailService(JavaMailSender mailSender, AccountMailProperties properties, MailRecorder recorder) {
        this.mailSender = mailSender;
        this.properties = properties;
        this.recorder = recorder;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLeaveMail(LeaveMail mail) {
        if (mail.to().isEmpty()) {
            return;
        }
        try {
            mailSender.send(toMimeMessage(mail));
            // 제목(이름이 들어간다)·주소는 개인정보라 서버 로그에 쓰지 않는다(2026-10-29 추가 결정 1). 자세한 것은 이벤트 로그
            log.info("[휴가 메일] 발송 완료: 받는 사람 {}명, 참조 {}명", mail.to().size(), mail.cc().size());
            recorder.record("휴가 메일", mail.to(), mail.cc(), mail.subject(), null);
        } catch (MailException | MessagingException ex) {
            // 오류 문구에는 거부된 받는 주소가 섞일 수 있어 로그에는 종류만, 원문은 이벤트 로그(암호화)에 남긴다
            log.warn("[휴가 메일] 발송 실패: 받는 사람 {}명, 참조 {}명 ({})", mail.to().size(), mail.cc().size(),
                    ex.getClass().getSimpleName());
            recorder.record("휴가 메일", mail.to(), mail.cc(), mail.subject(), ex.getMessage());
        }
    }

    /**
     * 휴가 참조 안내(개인 설정 › 휴가 메일 참조). 공지 메일처럼 받는 사람 칸에는 보내는 주소를, 실제 받는 사람은 숨은 참조로
     * 넣어 한 통만 보낸다: 재직자 전원에게 갈 수 있어 한 명씩 보내면 사건마다 수십 통이 되고, 받는 사람끼리 주소가 보이면 안 된다.
     * 결재 대화(Message-ID)에는 묶지 않는다(받는 사람이 그 대화를 갖고 있지 않다).
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLeaveCcMail(LeaveCcMail mail) {
        if (mail.bcc().isEmpty()) {
            return;
        }
        try {
            mailSender.send(toMimeMessage(mail));
            log.info("[휴가 참조 메일] 발송 완료: {}명", mail.bcc().size());
            recorder.record(CC_KIND, mail.bcc(), java.util.List.of(), mail.subject(), null);
        } catch (MailException | MessagingException ex) {
            log.warn("[휴가 참조 메일] 발송 실패: {}명 ({})", mail.bcc().size(), ex.getClass().getSimpleName());
            recorder.record(CC_KIND, mail.bcc(), java.util.List.of(), mail.subject(), ex.getMessage());
        }
    }

    /** 메일 기록(이벤트 로그)에 남는 종류 이름 */
    static final String CC_KIND = "휴가 참조 메일";

    MimeMessage toMimeMessage(LeaveCcMail mail) throws MessagingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(properties.from());
        helper.setTo(properties.from());
        helper.setBcc(mail.bcc().toArray(String[]::new));
        helper.setSubject(mail.subject());
        helper.setText(mail.text(), mail.html());
        if (mail.messageId() != null) {
            message.setHeader("Message-ID", mail.messageId());
        }
        if (mail.inReplyTo() != null) {
            message.setHeader("In-Reply-To", mail.inReplyTo());
            message.setHeader("References", mail.inReplyTo());
        }
        return message;
    }

    MimeMessage toMimeMessage(LeaveMail mail) throws MessagingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(properties.from());
        helper.setTo(mail.to().toArray(String[]::new));
        if (!mail.cc().isEmpty()) {
            helper.setCc(mail.cc().toArray(String[]::new));
        }
        helper.setSubject(mail.subject());
        helper.setText(mail.text(), mail.html());
        if (mail.messageId() != null) {
            message.setHeader("Message-ID", mail.messageId());
        }
        if (mail.inReplyTo() != null) {
            message.setHeader("In-Reply-To", mail.inReplyTo());
        }
        if (!mail.references().isEmpty()) {
            message.setHeader("References", String.join(" ", mail.references()));
        } else if (mail.inReplyTo() != null) {
            message.setHeader("References", mail.inReplyTo());
        }
        return message;
    }
}
