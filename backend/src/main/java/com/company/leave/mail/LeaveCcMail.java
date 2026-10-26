package com.company.leave.mail;

import java.util.List;

/**
 * 휴가 참조 안내 메일 발송 요청 이벤트(개인 설정 › 휴가 메일 참조). 신청자에게 가는 결과 메일과 따로, 받는 사람끼리
 * 주소가 보이지 않게 숨은 참조(BCC) 한 통으로 보낸다. 발행한 트랜잭션이 커밋된 뒤에만 발송된다({@link LeaveMailService}).
 *
 * 묶음 신청 자동 승인의 참조 안내는 날짜마다 한 통이고 첫 날짜 메일에 나머지가 답장으로 붙는다(messageId·inReplyTo).
 *
 * @param bcc       받는 사람 주소(숨은 참조)
 * @param messageId 대화의 첫 메일이면 그 Message-ID, 아니면 null
 * @param inReplyTo 답장이면 첫 메일의 Message-ID, 아니면 null
 */
public record LeaveCcMail(List<String> bcc, String subject, String text, String html, String messageId,
                          String inReplyTo) {

    /** 대화 없이 한 통 */
    public LeaveCcMail(List<String> bcc, String subject, String text, String html) {
        this(bcc, subject, text, html, null, null);
    }
}
