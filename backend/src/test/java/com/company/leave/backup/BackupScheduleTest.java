package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 자동 백업 실행 시각: cron 6칸(초 분 시 일 월 요일). 설명 문장·다음 실행·검사(1시간보다 자주 불가)·다른 작업과 겹침.
 *
 * <p>관리자는 cron 을 직접 읽지 못하므로 화면은 이 클래스가 만든 한글 설명("매주 월·목요일 03:30")과 다음 실행 시각을
 * 보여 준다. 설명이 실제 실행과 다르면 관리자가 엉뚱한 시각을 믿게 된다.
 * 근거: docs/developer/developer-reference.html 10-1장(겹침 안내가 정책의 연차 부여 시각을 따름)·10-2장(실행 시각 화면).
 */
@DisplayName("자동 백업 실행 시각(cron)")
class BackupScheduleTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 8, 12, 0); // 목요일
    /** 연차 부여·소멸이 기본 시각(01:00)일 때 다른 자동 작업 */
    private static final Map<LocalTime, String> DEFAULT_JOBS = BackupSchedule.otherJobs(LocalTime.of(1, 0));

    /** cron 문자열로 실행 시각 객체를 만든다(줄임 이름). */
    private static BackupSchedule s(String cron) {
        return new BackupSchedule(cron);
    }

    // 가장 흔한 "매일" 설정의 설명과 다음 실행 시각. 하루에 여러 시각도 한 줄로 읽혀야 한다.
    @Test
    @DisplayName("매일은 정한 시각에 실행한다")
    void dailyRunsAtGivenTime() {
        // when & then: 매일 00:10, 다음 02:00 은 내일, 02·14시 두 번
        assertThat(s("0 10 0 * * *").label()).isEqualTo("매일 00:10");
        assertThat(s("0 0 2 * * *").next(NOW)).isEqualTo(LocalDateTime.of(2026, 10, 9, 2, 0));
        assertThat(s("0 0 2,14 * * *").label()).isEqualTo("매일 02:00·14:00");
    }

    // cron 요일은 MON 같은 이름과 1-5 같은 숫자 범위 둘 다 쓰인다. 둘 다 같은 한글 설명이 나와야 한다.
    @Test
    @DisplayName("요일은 이름이나 숫자로 여러 개 고를 수 있다")
    void weekdaysCanBeNamesOrNumbers() {
        // when & then: 월·목 03:30(다음은 10월 12일 월요일), 월~금 22:00, 일요일 23:00(다음은 10월 11일)
        assertThat(s("0 30 3 * * MON,THU").label()).isEqualTo("매주 월·목요일 03:30");
        assertThat(s("0 30 3 * * MON,THU").next(NOW)).isEqualTo(LocalDateTime.of(2026, 10, 12, 3, 30));
        assertThat(s("0 0 22 * * 1-5").label()).isEqualTo("매주 월~금요일 22:00");
        assertThat(s("0 0 23 * * SUN").next(NOW)).isEqualTo(LocalDateTime.of(2026, 10, 11, 23, 0));
    }

    // 화면의 매월·매년 탭은 1일~31일·말일(L)과 특정 달을 고른다. L 은 달마다 날짜가 달라 틀리기 쉽다.
    @Test
    @DisplayName("매월 날짜와 말일과 특정 달도 읽는다")
    void parsesMonthDayLastDayAndSpecificMonths() {
        // when & then: 매월 1일(다음은 11월 1일), 매월 말일(다음은 10월 31일), 1·7월 1일
        assertThat(s("0 0 4 1 * *").label()).isEqualTo("매월 1일 04:00");
        assertThat(s("0 0 4 1 * *").next(NOW)).isEqualTo(LocalDateTime.of(2026, 11, 1, 4, 0));
        assertThat(s("0 0 4 L * *").label()).isEqualTo("매월 말일 04:00");
        assertThat(s("0 0 4 L * *").next(NOW)).isEqualTo(LocalDateTime.of(2026, 10, 31, 4, 0));
        assertThat(s("0 0 4 1 1,7 *").label()).isEqualTo("1·7월 1일 04:00");
    }

    // "*/3" 은 지금부터 3개월 뒤가 아니라 1월부터 3개월 간격(1·4·7·10월)이다. 설명에 실제 달을 적어 오해를 막는다.
    @Test
    @DisplayName("N개월마다는 1월부터 N개월 간격의 달에 한 번씩 실행한다")
    void everyNMonthsRunsFromJanuaryAtNMonthIntervals() {
        // when & then: 3개월마다 1일 = 1·4·7·10월 1일, 1년에 4번
        assertThat(s("0 0 4 1 */3 *").label()).isEqualTo("1·4·7·10월 1일 04:00 (3개월마다)");
        assertThat(s("0 0 4 1 */3 *").nextRuns(NOW, 4)).containsExactly(
                LocalDateTime.of(2027, 1, 1, 4, 0), LocalDateTime.of(2027, 4, 1, 4, 0),
                LocalDateTime.of(2027, 7, 1, 4, 0), LocalDateTime.of(2027, 10, 1, 4, 0));
        assertThat(s("0 0 4 1 2/3 *").label()).isEqualTo("2·5·8·11월 1일 04:00 (3개월마다)");
        assertThat(s("0 0 4 L */6 *").label()).isEqualTo("1·7월 말일 04:00 (6개월마다)");
        // 1개월 간격은 매월과 같다
        assertThat(s("0 0 4 1 */1 *").label()).isEqualTo("매월 1일 04:00");
        assertThat(s("0 0 4 1 */12 *").label()).isEqualTo("1월 1일 04:00 (12개월마다)");
        assertThat(s("0 0 4 1 */3 *").problem(NOW)).isNull();
    }

    // 미리보기는 길이 검사 없이 받는다: 아주 긴 시 칸(1,1,1,…)이 정규식 해석에서 스택을 넘길 수 있었다(SonarQube)
    @Test
    @DisplayName("실행 시각이 100자를 넘으면 해석하지 않고 안내한다")
    void rejectsScheduleOver100CharsWithoutParsing() {
        // given: 1만 자가 넘는 시 칸
        String longHour = "1" + ",1".repeat(5000);

        // when & then: 해석하지 않고 100자 안내, 100자 안의 올바른 실행 시각(91자, 매일 01:00·02:00)은 문제없이 받는다
        assertThat(s("0 0 " + longHour + " * * *").problem(NOW)).isEqualTo("실행 시각은 100자까지 입력할 수 있습니다.");
        String within = "0 0 " + "1,".repeat(40) + "2 * * *"; // 91자
        assertThat(within).hasSize(91);
        assertThat(s(within).problem(NOW)).isNull();
    }

    // 12의 약수가 아니면(예: 5개월마다) 해가 바뀔 때 간격이 어긋나 "N개월마다"라는 설명이 틀리게 된다.
    @Test
    @DisplayName("N개월마다는 12의 약수만 받는다")
    void everyNMonthsAcceptsOnlyDivisorsOf12() {
        // when & then: 1·2·4·6·12개월은 통과, 5·7개월은 허용 값 목록을 안내
        for (String ok : new String[] {"0 0 4 1 */1 *", "0 0 4 1 */2 *", "0 0 4 1 */4 *", "0 0 4 1 */6 *", "0 0 4 1 */12 *"}) {
            assertThat(s(ok).problem(NOW)).as(ok).isNull();
        }
        assertThat(s("0 0 4 1 */5 *").problem(NOW)).contains("1·2·3·4·6·12");
        assertThat(s("0 0 4 1 */7 *").problem(NOW)).contains("1·2·3·4·6·12");
    }

    // 시간 간격은 시작 시각(0시) 기준이고, 분 칸이 따로 있어 "매번 몇 분"까지 알려야 한다.
    // "0/5" 는 지금부터 5시간 뒤가 아니라 0시 기준 5시간 간격(0·5·10·15·20시)이라 틀리기 쉽다.
    @Test
    @DisplayName("N시간마다는 시작 시각부터 N시간 간격으로 실행한다")
    void everyNHoursRunsFromStartTimeAtNHourIntervals() {
        // when & then: 5시간마다(다음은 15:00), 6시간마다 15분, 매시간 30분
        assertThat(s("0 0 0/5 * * *").label()).isEqualTo("5시간마다(0시부터, 매번 00분)");
        assertThat(s("0 0 0/5 * * *").next(NOW)).isEqualTo(LocalDateTime.of(2026, 10, 8, 15, 0));
        assertThat(s("0 15 */6 * * *").label()).isEqualTo("6시간마다(0시부터, 매번 15분)");
        assertThat(s("0 30 * * * *").label()).isEqualTo("매시간 30분");
    }

    // 화면의 "다음 실행 시각 목록"이 시간 순서로 빠짐없이 나와야 한다.
    @Test
    @DisplayName("앞으로의 실행 시각을 차례로 돌려준다")
    void returnsUpcomingRunTimesInOrder() {
        // when & then: 매일 02:00 의 다음 3번은 9·10·11일
        assertThat(s("0 0 2 * * *").nextRuns(NOW, 3)).containsExactly(
                LocalDateTime.of(2026, 10, 9, 2, 0), LocalDateTime.of(2026, 10, 10, 2, 0),
                LocalDateTime.of(2026, 10, 11, 2, 0));
    }

    // 직접 입력 탭에서 공백을 여러 개 넣어도 칸 수를 바르게 세고, 같은 값이면 같은 cron 으로 저장되게 한다.
    @Test
    @DisplayName("칸 사이 공백은 하나로 정리한다")
    void collapsesSpacesBetweenFields() {
        // when & then: 앞뒤·사이 공백이 한 칸씩으로 정리된다
        assertThat(s("  0  0   2 * * * ").cron()).isEqualTo("0 0 2 * * *");
    }

    // 검사를 엄격하게 고치다 정상 규칙까지 막지 않는지 본다. 매시간 정각(0 0 * * * *)은 딱 1시간 간격이라 허용.
    @Test
    @DisplayName("저장할 수 있는 규칙이면 문제가 없다")
    void savableRuleHasNoProblem() {
        // when & then: 화면 탭마다 만드는 대표 규칙은 모두 문제 없음
        for (String ok : new String[] {"0 0 2 * * *", "0 30 3 * * MON,THU", "0 0 4 L * *", "0 0 * * * *",
                "0 0 0/6 * * *", "0 10 0 1 1 *"}) {
            assertThat(s(ok).problem(NOW)).as(ok).isNull();
        }
    }

    // 흔히 쓰는 리눅스 cron 은 5칸이라 그대로 붙여 넣기 쉽다. 칸 수와 어느 칸이 틀렸는지를 알려 준다.
    @Test
    @DisplayName("칸 수가 틀리거나 형식이 틀리면 이유를 알려준다")
    void explainsWrongFieldCountOrFormat() {
        // when & then: 5칸·빈 값은 "6칸", 25시·61분은 그 칸의 범위, 알 수 없는 요일은 일반 형식 안내
        assertThat(s("0 2 * * *").problem(NOW)).contains("6칸");
        assertThat(s("0 0 25 * * *").problem(NOW)).isEqualTo("형식이 올바르지 않습니다. 시 칸에는 0~23만 쓸 수 있습니다(입력: 25).");
        assertThat(s("0 61 2 * * *").problem(NOW)).contains("분 칸에는 0~59만");
        assertThat(s("0 0 2 * * XYZ").problem(NOW)).isEqualTo(
                "형식이 올바르지 않습니다. 칸마다 쓸 수 있는 값을 확인해 주세요(예: 시 0~23, 요일 MON~SUN).");
        assertThat(s("").problem(NOW)).contains("6칸");
    }

    // DB 전체를 덤프하므로 자주 돌면 디스크와 DB 에 부담이다. 초 칸·분 칸 어디로 잦게 만들어도 막아야 한다.
    @Test
    @DisplayName("한 시간보다 자주 실행하는 규칙은 막는다")
    void rejectsRulesMoreFrequentThanHourly() {
        // when & then: 매초·30초마다는 초 칸 안내, 10분마다·같은 시간에 두 번(0·30분)은 "1시간보다 자주"
        assertThat(s("* 0 2 * * *").problem(NOW)).contains("초는");
        assertThat(s("0/30 0 2 * * *").problem(NOW)).contains("초는");
        assertThat(s("0 */10 * * * *").problem(NOW)).contains("1시간보다 자주");
        assertThat(s("0 0,30 2 * * *").problem(NOW)).contains("1시간보다 자주");
    }

    // 형식은 맞아도 영영 돌지 않는 규칙을 저장하면 자동 백업이 조용히 멈춘다.
    @Test
    @DisplayName("실행될 날이 없으면 막는다")
    void rejectsRuleWithNoRunDays() {
        // when & then: 2월 30일은 실행될 날짜가 없다고 안내
        assertThat(s("0 0 2 30 2 *").problem(NOW)).contains("실행될 날짜가 없습니다");
    }

    // 같은 시각에 다른 작업이 돌면 서로 느려질 수 있어 알려 준다. 간격·특정 날짜 규칙도 겹치는 시각을 찾아야 한다.
    @Test
    @DisplayName("다른 자동 작업과 같은 시각이면 그 작업을 알려 준다")
    void reportsOtherJobAtSameTime() {
        // when & then: 00:10 은 공휴일 동기화, 수요일 01:00 은 연차 부여, 3시간마다는 09:00 촉진,
        // 매시간은 01:00·09:00 두 작업, 매월 1일 09:00 은 촉진과 겹치고, 02:00 은 겹치지 않는다
        assertThat(s("0 10 0 * * *").conflicts(DEFAULT_JOBS)).containsExactly("공휴일 동기화(매일 00:10)");
        assertThat(s("0 0 1 * * WED").conflicts(DEFAULT_JOBS)).containsExactly("연차 부여·소멸(매일 01:00)");
        assertThat(s("0 0 0/3 * * *").conflicts(DEFAULT_JOBS)).containsExactly("연차 촉진 자동 발송(매일 09:00)");
        assertThat(s("0 0 * * * *").conflicts(DEFAULT_JOBS))
                .containsExactly("연차 부여·소멸(매일 01:00)", "연차 촉진 자동 발송(매일 09:00)");
        assertThat(s("0 0 9 1 * *").conflicts(DEFAULT_JOBS)).containsExactly("연차 촉진 자동 발송(매일 09:00)"); // 매월 1일도 찾는다
        assertThat(s("0 0 2 * * *").conflicts(DEFAULT_JOBS)).isEmpty();
    }

    // 연차 부여 시각은 정책에서 바꿀 수 있다(grant_run_time). 예전처럼 01:00 으로 고정해 보면 안내가 틀린다.
    @Test
    @DisplayName("연차 부여 시각은 정책에서 정한 시각으로 겹침을 본다")
    void accrualOverlapUsesPolicyGrantTime() {
        // given: 정책의 연차 부여 시각이 03:30
        Map<LocalTime, String> at0330 = BackupSchedule.otherJobs(LocalTime.of(3, 30));

        // when & then: 03:30 은 겹치고, 01:00 은 겹치지 않는다
        assertThat(s("0 30 3 * * *").conflicts(at0330)).containsExactly("연차 부여·소멸(매일 03:30)");
        assertThat(s("0 0 1 * * *").conflicts(at0330)).as("예전 고정 시각은 이제 겹치지 않는다").isEmpty();
    }

    // 연차 부여를 00:10 으로 잡으면 공휴일 동기화와 같은 시각이 된다. 한쪽 이름이 덮여 사라지면 안 된다.
    @Test
    @DisplayName("연차 부여 시각이 고정 작업과 같으면 이름을 이어 붙인다")
    void joinsNamesWhenAccrualTimeMatchesFixedJob() {
        // when & then: 00:10 백업은 두 작업 이름을 이어 붙인 한 줄로 안내
        assertThat(s("0 10 0 * * *").conflicts(BackupSchedule.otherJobs(LocalTime.of(0, 10))))
                .containsExactly("공휴일 동기화(매일 00:10)·연차 부여·소멸(매일 00:10)");
    }
}
