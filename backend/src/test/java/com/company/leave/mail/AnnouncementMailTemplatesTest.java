package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.mail.AnnouncementMailTemplates.Mail;
import com.company.leave.mail.AnnouncementMailTemplates.Schedule;
import com.company.leave.mail.LeaveMailTemplates.Handler;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 금지 기간(블랙아웃)·캘린더 일정 추가·변경·삭제 공지 메일의 문구(제목·본문)를 검증한다.
 * 받는 사람이 무엇이 어떻게 바뀌었는지(변경 전 내용 포함), 누가 처리했는지, 지금 연차를 낼 수 있는지 알 수 있어야 한다.
 * 실제로 보내는 방식(숨은 참조·받는 사람 없음·실패 처리)은 AnnouncementMailServiceTest 가, HTML 모양과 입력값 이스케이프는
 * 공통 틀인 MailLayoutTest 가 본다.
 * 근거: docs/policy/policy-overview.md 5장(금지 기간 추가·변경·삭제 안내)·11장(부서 일정 알림·메일).
 */
@DisplayName("블랙아웃·일정 공지 메일 문구")
class AnnouncementMailTemplatesTest {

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

    // 변경 메일만 보고 무엇이 바뀌었는지 알 수 있어야 한다. 사용자 요청(2026-11-27): 바뀐 칸은 "전 → 후"로 한 줄에 보인다.
    // 하루를 여러 날로 늘리면 하루 쪽도 "시작 ~ 끝"으로 쓴다: "12-28 → 12-28 ~ 12-31"은 안 바뀐 것처럼 읽혔다(최종 점검 R4)
    @Test
    @DisplayName("블랙아웃 변경 메일은 바뀐 이름·기간을 전 → 후로 보여 준다")
    void blackoutChangedMailShowsBeforeAndAfter() {
        // when: "결산"(12/28 하루)을 "결산 주간"(12/28~12/31)으로 바꾼 공지를 만든다
        Mail mail = AnnouncementMailTemplates.blackout(Change.UPDATED, new Schedule("결산 주간", D1, D2, null),
                new Schedule("결산", D1, D1, null), hr, ALL, BASE);

        // then: "내용이 변경되었습니다", 이름·기간이 전 → 후, 따로 있던 "변경 전" 줄은 없다
        assertThat(mail.body()).contains("연차 사용 금지 기간의 내용이 변경되었습니다.")
                .contains("이름: 결산 → 결산 주간\n기간: 2026-12-28 ~ 2026-12-28 → 2026-12-28 ~ 2026-12-31\n")
                .doesNotContain("변경 전");
    }

    // 이름만 바꾸면 기간은 그대로라 화살표 없이 지금 기간만 보여야 무엇이 바뀌었는지 한눈에 보인다
    @Test
    @DisplayName("블랙아웃 이름만 바꾸면 기간은 화살표 없이 그대로 보인다")
    void blackoutRenameKeepsPeriodPlain() {
        // when: "테스트 1234"(12/28~12/31)를 "연말"로 이름만 바꾼다
        Mail mail = AnnouncementMailTemplates.blackout(Change.UPDATED, new Schedule("연말", D1, D2, null),
                new Schedule("테스트 1234", D1, D2, null), hr, ALL, BASE);

        // then: 이름만 전 → 후, 기간은 그대로
        assertThat(mail.body()).contains("이름: 테스트 1234 → 연말\n기간: 2026-12-28 ~ 2026-12-31\n");
    }

    // 사용자가 든 예(2026-11-27): 하루짜리끼리 날짜만 바꾸면 "2027-01-06 → 2026-12-31"처럼 날짜 하나씩 보인다
    @Test
    @DisplayName("블랙아웃 하루짜리 날짜만 바꾸면 날짜 하나씩 전 → 후로 보인다")
    void blackoutOneDayMoveShowsSingleDates() {
        // when: 2027-01-06 하루를 2026-12-31 하루로 옮긴다
        Mail mail = AnnouncementMailTemplates.blackout(Change.UPDATED,
                new Schedule("연말", D2, D2, null),
                new Schedule("연말", LocalDate.of(2027, 1, 6), LocalDate.of(2027, 1, 6), null), hr, ALL, BASE);

        // then: 이름은 그대로, 기간은 날짜 하나씩
        assertThat(mail.body()).contains("이름: 연말\n기간: 2027-01-06 → 2026-12-31\n");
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
}
