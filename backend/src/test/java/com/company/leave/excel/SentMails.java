package com.company.leave.excel;

import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 테스트에서 보낸(보내려던) 메일을 읽는 도우미: 빈 메일 만들기, 본문 글자 모으기, 본문의 비밀번호 꺼내기. */
final class SentMails {

    /** 텍스트 본문의 "비밀번호: XXXX" 줄 */
    private static final Pattern PASSWORD_LINE = Pattern.compile("비밀번호: (\\S+)");

    private SentMails() {
    }

    /** JavaMailSender.createMimeMessage() 대신 쓸 빈 메일 */
    static MimeMessage blank() {
        return new MimeMessage(Session.getInstance(new Properties()));
    }

    /** 메일 안의 모든 글자 부분(텍스트·HTML)을 이어 붙인다 */
    static String texts(MimeMessage message) throws Exception {
        List<String> out = new ArrayList<>();
        collect(message, out);
        return String.join("\n", out);
    }

    /** 텍스트 본문에 적힌 비밀번호 */
    static String password(MimeMessage message) throws Exception {
        Matcher m = PASSWORD_LINE.matcher(texts(message));
        if (!m.find()) {
            throw new AssertionError("메일 본문에 비밀번호 줄이 없습니다.");
        }
        return m.group(1);
    }

    private static void collect(Part part, List<String> out) throws Exception {
        Object content = part.getContent();
        if (content instanceof String s) {
            out.add(s);
        } else if (content instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                collect(multipart.getBodyPart(i), out);
            }
        }
    }
}
