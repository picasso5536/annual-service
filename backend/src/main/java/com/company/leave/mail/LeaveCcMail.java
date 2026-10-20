package com.company.leave.mail;

import java.util.List;

/**
 * 휴가 참조 안내 메일 발송 요청 이벤트(개인 설정 › 휴가 메일 참조). 신청자에게 가는 결과 메일과 따로, 받는 사람끼리
 * 주소가 보이지 않게 숨은 참조(BCC) 한 통으로 보낸다. 발행한 트랜잭션이 커밋된 뒤에만 발송된다({@link LeaveMailService}).
 *
 * @param bcc 받는 사람 주소(숨은 참조)
 */
public record LeaveCcMail(List<String> bcc, String subject, String text, String html) {
}
