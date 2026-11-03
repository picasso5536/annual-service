package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.mail.AnnouncementMailTemplates.Mail;
import com.company.leave.mail.AnnouncementMailTemplates.Schedule;
import com.company.leave.mail.LeaveMailTemplates.Handler;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.time.LocalDate;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 금지 기간(블랙아웃)·캘린더 일정 추가·변경·삭제 공지 메일의 문구와 발송 방식을 검증한다.
 * 받는 사람이 무엇이 어떻게 바뀌었는지(변경 전 내용 포함), 누가 처리했는지, 지금 연차를 낼 수 있는지 알 수 있어야 한다.
 * 근거: docs/policy/policy-overview.md 5장(금지 기간 추가·변경·삭제 안내)·11장(부서 일정 알림·메일).
 */
@DisplayName("블랙아웃·일정 공지 메일")
class AnnouncementMailTest {

    private static final String BASE = "https://leave.company.com";
    private static final LocalDate D1 = LocalDate.of(2026, 12, 28);
    private static final LocalDate D2 = LocalDate.of(2026, 12, 31);

    private static final String ALL = "재직 중인 전 직원";

    private final Handler hr = new Handler("인사관리자", "이인사");

    // 금지 기간 메일은 연차 신청이 막힌다는 사실과 기간·처리자를 알려야 한다. 금지 기간은 전사라 "범위" 줄은 넣지 않는다
    @Test
    @DisplayName("블랙아웃 추가 메일에는 수신 범위 처리자 이름 기간이 들어간다")
    void blackoutAddedMailHasScopeActorNameAndPeriod() {
        // when: 인사관리자가 "결산 주간"(12/28~12/31) 금지 기간을 추가한 공지를 만든다
        Mail mail = AnnouncementMailTemplates.blackout(Change.CREATED, new Schedule("결산 주간", D1, D2, null), null,
                hr, ALL, BASE);

        // then: 제목에 이름·기간, 본문에 안내·수신자·처리자·이름·기간·신청 불가·캘린더 링크, 범위 줄은 없다
        assertThat(mail.subject()).isEqualTo("[연차관리] 연차 사용 금지 기간 추가 - 결산 주간 (2026-12-28 ~ 2026-12-31)");
        assertThat(mail.body())
                .startsWith("연차 사용 금지 기간 추가 안내\n\n연차 사용 금지 기간이 추가되었습니다.\n이 기간에는 연차를 신청할 수 없습니다.")
                .contains("수신자: 재직 중인 전 직원\n처리자: 이인사 (인사관리자)")
                .contains("이름: 결산 주간")
                .contains("기간: 2026-12-28 ~ 2026-12-31")
                .contains("연차 신청: 불가")
                .contains("캘린더 보기: https://leave.company.com/calendar")
                .doesNotContain("범위:");
    }

    // 변경 메일만 보고 무엇이 바뀌었는지 알 수 있어야 한다. 하루짜리 기간은 "시작 ~ 끝" 대신 날짜 하나로 쓴다
    @Test
    @DisplayName("블랙아웃 변경 메일에는 변경 전 내용이 함께 들어간다")
    void blackoutChangedMailIncludesPreviousContent() {
        // when: "결산"(12/28 하루)을 "결산 주간"(12/28~12/31)으로 바꾼 공지를 만든다
        Mail mail = AnnouncementMailTemplates.blackout(Change.UPDATED, new Schedule("결산 주간", D1, D2, null),
                new Schedule("결산", D1, D1, null), hr, ALL, BASE);

        // then: "변경되었습니다"와 변경 전 이름·기간(하루짜리 날짜 하나)
        assertThat(mail.body()).contains("변경되었습니다").contains("변경 전 이름: 결산\n변경 전 기간: 2026-12-28\n");
    }

    // 금지 기간이 풀리면 그 기간에 다시 신청할 수 있다는 것이 핵심 안내다. 삭제에는 변경 전 내용이 없다
    @Test
    @DisplayName("블랙아웃 삭제 메일은 다시 신청할 수 있다고 안내한다")
    void blackoutDeletedMailSaysLeaveCanBeRequestedAgain() {
        // when: "결산 주간" 금지 기간 삭제 공지를 만든다
        Mail mail = AnnouncementMailTemplates.blackout(Change.DELETED, new Schedule("결산 주간", D1, D2, null), null,
                hr, ALL, BASE);

        // then: 제목은 "삭제", 본문에 신청 가능 안내, 변경 전 줄은 없다
        assertThat(mail.subject()).startsWith("[연차관리] 연차 사용 금지 기간 삭제 - 결산 주간");
        assertThat(mail.body()).contains("이 기간에도 연차를 신청할 수 있습니다").contains("연차 신청: 가능")
                .doesNotContain("변경 전");
    }

    /** 일정 공지는 범위(전체·부서)에 따라 받는 사람이 다르다. 부서 일정이 전체 일정으로 옮겨지면 이전 범위도 보여야 왜 받았는지 안다. */
    @Test
    @DisplayName("일정 메일에는 범위가 들어가고 범위가 바뀌면 변경 전 범위도 보인다")
    void eventMailShowsScopeAndPreviousScopeWhenChanged() {
        // when: QA팀 일정 "워크숍" 추가 공지와, 그 일정을 전체 일정으로 옮긴 변경 공지를 만든다
        Mail created = AnnouncementMailTemplates.event(Change.CREATED, new Schedule("워크숍", D1, D1, "QA팀 일정"), null,
                hr, "QA팀 소속 직원", BASE);
        Mail moved = AnnouncementMailTemplates.event(Change.UPDATED, new Schedule("워크숍", D1, D1, "전체 일정"),
                new Schedule("워크숍", D1, D1, "QA팀 일정"), hr, ALL, BASE);

        // then: 추가 공지에는 제목·범위·수신자·처리 상태, 변경 공지에는 새 범위와 변경 전 일정·기간·범위
        assertThat(created.subject()).isEqualTo("[연차관리] 일정 추가 - 워크숍 (2026-12-28)");
        assertThat(created.body()).startsWith("일정 추가 안내\n\nQA팀 일정이 추가되었습니다.")
                .contains("수신자: QA팀 소속 직원").contains("범위: QA팀 일정").contains("처리 상태: 추가됨");
        assertThat(moved.body()).contains("전체 일정이 변경되었습니다.")
                .contains("범위: 전체 일정\n변경 전 일정: 워크숍\n변경 전 기간: 2026-12-28\n변경 전 범위: QA팀 일정");
    }

    // 금지 기간 이름은 관리자가 입력한 글자다. HTML 에 그대로 넣으면 태그로 해석돼 메일이 깨지거나 조작될 수 있다
    @Test
    @DisplayName("HTML 본문도 같은 내용으로 만든다")
    void htmlBodyHasSameContent() {
        // when: 이름에 < > 가 든 금지 기간 추가 공지의 HTML 본문을 만든다
        String html = AnnouncementMailTemplates.blackout(Change.CREATED, new Schedule("결산 <주간>", D1, D2, null), null,
                hr, ALL, BASE).content().html();

        // then: 제목 줄·이스케이프된 이름·캘린더 버튼 링크가 있다
        assertThat(html).contains(">연차 사용 금지 기간 추가</h1>").contains("결산 &lt;주간&gt;")
                .contains(">캘린더 보기 &nbsp;›</a>");
    }

    // AnnouncementMailServiceTest 와 같은 규칙을, 보내는 주소에 표시 이름("연차관리 <…>")이 붙은 설정으로 확인한다. 받는 사람 칸에는 주소만 들어가야 한다
    @Test
    @DisplayName("받는 사람끼리 주소가 보이지 않게 숨은 참조로 한 통만 보낸다")
    void sendsOneMailWithBccSoRecipientsAreHidden() throws Exception {
        // given: 표시 이름이 붙은 보내는 주소 설정의 공지 메일 서비스
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        AnnouncementMailService service = new AnnouncementMailService(sender,
                new AccountMailProperties("연차관리 <no-reply@company.com>", BASE), MailRecorder.NONE);

        // when: 두 사람에게 공지를 보낸다
        service.onAnnouncement(new AnnouncementMail(List.of("a@company.com", "b@company.com"), "제목", "본문", "<p>본문</p>"));

        // then: 한 통, 받는 사람 칸은 보내는 주소, 숨은 참조에 두 사람
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(captor.capture());
        MimeMessage sent = captor.getValue();
        assertThat(sent.getRecipients(Message.RecipientType.TO))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("no-reply@company.com");
        assertThat(sent.getRecipients(Message.RecipientType.BCC))
                .extracting(a -> ((InternetAddress) a).getAddress()).containsExactly("a@company.com", "b@company.com");
    }

    // 받는 사람 없이 보내면 SMTP 가 거절하거나 보내는 주소에만 메일이 쌓인다(AnnouncementMailServiceTest 와 같은 검사)
    @Test
    @DisplayName("받는 사람이 없으면 보내지 않는다")
    void doesNotSendWithoutRecipients() {
        // when: 받는 사람 없는 공지를 처리한다
        JavaMailSender sender = mock(JavaMailSender.class);
        new AnnouncementMailService(sender, new AccountMailProperties("no-reply@company.com", BASE), MailRecorder.NONE)
                .onAnnouncement(new AnnouncementMail(List.of(), "제목", "본문", "<p>본문</p>"));

        // then: 발송하지 않았다
        verify(sender, never()).send(any(MimeMessage.class));
    }
}
