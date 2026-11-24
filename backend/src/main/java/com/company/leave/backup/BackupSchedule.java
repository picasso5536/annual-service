package com.company.leave.backup;

import com.company.leave.common.text.KoreanParticles;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.scheduling.support.CronExpression;

/**
 * 자동 백업 실행 시각: Spring cron 6칸(초 분 시 일 월 요일). 서버 시간대는 Asia/Seoul.
 * 예: "0 0 2 * * *" 매일 02:00, "0 30 3 * * MON,THU" 매주 월·목 03:30, "0 0 4 1 * *" 매월 1일 04:00, "0 0 0/6 * * *" 6시간마다.
 * 백업은 무거운 작업이라 1시간보다 자주 돌 수 없고, 초는 숫자 하나로 정한다.
 */
public record BackupSchedule(String cron) {

    /** 기본: 매일 02:00 */
    public static final String DEFAULT_CRON = "0 0 2 * * *";
    /** cron 글자 수 상한(저장·미리보기 모두) */
    public static final int MAX_LENGTH = 100;

    /** 시각이 코드에 고정된 다른 자동 작업. 같은 시각이면 화면에 경고만 한다(막지 않음). */
    public static final Map<LocalTime, String> FIXED_JOBS = Map.of(
            LocalTime.of(0, 10), "공휴일 동기화(매일 00:10)",
            LocalTime.of(9, 0), "연차 촉진 자동 발송(매일 09:00)",
            LocalTime.of(4, 30), "비밀번호 재설정 링크 정리(매일 04:30)",
            LocalTime.of(0, 20), "이벤트 로그 연도 칸 준비(매일 00:20)");

    /**
     * 자동 백업과 겹치는지 볼 다른 자동 작업: 고정 작업 + 정책에서 정한 연차 부여·소멸 시각(2026-10-21, 예전에는 01:00 고정).
     * 연차 부여 시각이 고정 작업과 같으면 이름을 이어 붙인다.
     */
    public static Map<LocalTime, String> otherJobs(LocalTime grantRunTime) {
        Map<LocalTime, String> jobs = new TreeMap<>(FIXED_JOBS);
        jobs.merge(grantRunTime, "연차 부여·소멸(매일 " + String.format("%02d:%02d", grantRunTime.getHour(),
                grantRunTime.getMinute()) + ")", (a, b) -> a + "·" + b);
        return jobs;
    }

    /**
     * 같은 시각에 도는 다른 자동 작업 안내 한 줄(자동 백업 설정과 연차 부여 시각 설정이 같이 쓴다). 조사는 작업 이름표의
     * 괄호 앞 말에 맞춘다: "공휴일 동기화(매일 00:10)와", "자동 백업(매일 02:00)과" (2026-11-24 최종 점검 L4, 전에는 늘 "과").
     *
     * @param job 작업 이름표 "이름(매일 HH:mm)", 여러 작업이면 "·"로 이은 것
     */
    public static String sameTimeWarning(String job) {
        return KoreanParticles.comitativeAfterLabel(job)
                + " 같은 시각에 실행됩니다. 서로 겹치지 않는 시각을 권장합니다.";
    }

    private static final Duration MIN_GAP = Duration.ofHours(1);
    private static final String[] DAY_NAMES = {"일", "월", "화", "수", "목", "금", "토", "일"};
    private static final List<String> DAY_CODES = List.of("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT");

    public BackupSchedule {
        cron = cron == null ? "" : cron.trim().replaceAll("\\s+", " ");
    }

    /**
     * 저장할 수 있는 규칙인지 확인한다. 문제가 있으면 화면에 보여 줄 한국어 문장, 없으면 null.
     *
     * @param from 실행 간격을 살펴볼 기준 시각
     */
    public String problem(LocalDateTime from) {
        // 저장(SettingsRequest)과 같은 길이 제한. 미리보기는 길이 검사 없이 받아, 아주 긴 값이 아래 정규식 해석에서
        // 스택을 넘길 수 있었다(SonarQube, 2026-10-21)
        if (cron.length() > MAX_LENGTH) {
            return "실행 시각은 " + MAX_LENGTH + "자까지 입력할 수 있습니다.";
        }
        String[] f = cron.split(" ");
        if (f.length != 6) {
            return "6칸(초 분 시 일 월 요일)을 띄어 써서 입력해 주세요. 예: 0 0 2 * * *";
        }
        CronExpression expression;
        try {
            expression = CronExpression.parse(cron);
        } catch (IllegalArgumentException ex) {
            return "형식이 올바르지 않습니다. " + koreanReason(ex.getMessage());
        }
        if (!f[0].matches("\\d{1,2}")) {
            return "초는 0처럼 숫자 하나로 정해 주세요(백업은 1시간보다 자주 실행할 수 없습니다).";
        }
        // N개월마다는 12의 약수만: 5개월마다면 11월 다음이 이듬해 1월(2개월 뒤)이라 "5개월마다"가 사실이 아니게 된다
        Matcher monthStep = MONTH_STEP.matcher(f[4]);
        if (monthStep.matches() && 12 % Math.max(1, Integer.parseInt(monthStep.group(2))) != 0) {
            return "개월마다는 1·2·3·4·6·12 중에서 골라 주세요(12를 나누어떨어지게 해야 해마다 같은 간격으로 돕니다).";
        }
        LocalDateTime prev = expression.next(from);
        if (prev == null) {
            return "실행될 날짜가 없습니다(예: 2월 30일).";
        }
        for (int i = 0; i < 200; i++) {
            LocalDateTime t = expression.next(prev);
            if (t == null) {
                break;
            }
            if (Duration.between(prev, t).compareTo(MIN_GAP) < 0) {
                return "백업은 1시간보다 자주 실행할 수 없습니다.";
            }
            prev = t;
        }
        return null;
    }

    /** after 이후 첫 실행 시각(없으면 null). */
    public LocalDateTime next(LocalDateTime after) {
        return CronExpression.parse(cron).next(after);
    }

    /** after 이후 실행 시각 count 개. */
    public List<LocalDateTime> nextRuns(LocalDateTime after, int count) {
        CronExpression expression = CronExpression.parse(cron);
        List<LocalDateTime> runs = new ArrayList<>();
        LocalDateTime t = after;
        while (runs.size() < count && (t = expression.next(t)) != null) {
            runs.add(t);
        }
        return runs;
    }

    /**
     * 화면 표시: "매일 02:00", "매주 월·목 03:30", "매월 1일 04:00", "6시간마다(0시부터, 매시 00분)" 등. 못 읽으면 cron 그대로.
     * N개월마다는 실제 달을 앞에 쓰고 간격은 뒤에: "1·4·7·10월 1일 04:00 (3개월마다)" — 그 달들에 한 번씩(1년 4번).
     */
    public String label() {
        String body = labelBody();
        String every = monthEvery(cron.split(" ").length == 6 ? cron.split(" ")[4] : "*");
        return every == null || body.startsWith("cron ") ? body : body + " (" + every + ")";
    }

    private String labelBody() {
        String[] f = cron.split(" ");
        if (f.length != 6) {
            return cron;
        }
        String min = f[1];
        String hour = f[2];
        String dom = any(f[3]) ? "*" : f[3];
        String month = f[4];
        String dow = any(f[5]) ? "*" : f[5];

        String time = time(hour, min);
        if (time == null) {
            return "cron " + cron;
        }
        String months = months(month);
        if ("*".equals(dom) && "*".equals(dow)) {
            return months.isEmpty() ? (time.startsWith("매") || time.contains("마다") ? time : "매일 " + time)
                    : months + "매일 " + time;
        }
        if ("*".equals(dom)) {
            String days = days(dow);
            return days == null ? "cron " + cron : months + "매주 " + days + " " + time;
        }
        if ("*".equals(dow)) {
            String day = "L".equals(dom) ? "말일" : dom.replace(",", "·") + "일";
            return (months.isEmpty() ? "매월 " : months) + day + " " + time;
        }
        return "cron " + cron;
    }

    /** 1년 동안 실행되는 하루 중 시각들(같은 시각 겹침 확인용). */
    public Set<LocalTime> timesOfDay() {
        CronExpression expression = CronExpression.parse(cron);
        TreeSet<LocalTime> times = new TreeSet<>();
        LocalDateTime t = LocalDateTime.of(2026, 1, 1, 0, 0).minusSeconds(1);
        LocalDateTime end = t.plusYears(1);
        for (int i = 0; i < 5000 && (t = expression.next(t)) != null && t.isBefore(end); i++) {
            times.add(t.toLocalTime());
        }
        return times;
    }

    /** 다른 자동 작업({@link #otherJobs})과 같은 시각에 실행되면 그 작업 이름들(1년 동안 실행 시각 기준). */
    public List<String> conflicts(Map<LocalTime, String> otherJobs) {
        Set<LocalTime> times = timesOfDay();
        List<String> jobs = new ArrayList<>();
        otherJobs.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .filter(e -> times.contains(e.getKey()))
                .forEach(e -> jobs.add(e.getValue()));
        return jobs;
    }

    private static final Map<String, String> FIELD_NAMES = Map.of(
            "SecondOfMinute", "초", "MinuteOfHour", "분", "HourOfDay", "시",
            "DayOfMonth", "일", "MonthOfYear", "월", "DayOfWeek", "요일");
    private static final Pattern RANGE_ERROR = Pattern.compile(
            "Invalid value for (\\w+) \\(valid values? (\\d+) - (\\d+)\\): (\\S+)");

    /** Spring 의 영어 오류를 화면용 한국어로: "시 칸에는 0~23만 쓸 수 있습니다(입력: 25)." 못 읽으면 일반 안내. */
    static String koreanReason(String message) {
        Matcher m = RANGE_ERROR.matcher(message == null ? "" : message);
        if (m.find() && FIELD_NAMES.containsKey(m.group(1))) {
            return FIELD_NAMES.get(m.group(1)) + " 칸에는 " + m.group(2) + "~" + m.group(3) + "만 쓸 수 있습니다(입력: "
                    + m.group(4).replaceAll("[,:]$", "") + ").";
        }
        return "칸마다 쓸 수 있는 값을 확인해 주세요(예: 시 0~23, 요일 MON~SUN).";
    }

    /**
     * 월 칸 → 문장 앞부분(실행하는 달). 모든 달·1개월 간격은 매월(빈 문자열), 3개월 간격은 "1·4·7·10월 ",
     * "2/3" 은 "2·5·8·11월 ", "1,7" 은 "1·7월 ".
     */
    private static String months(String month) {
        if (any(month)) {
            return "";
        }
        Matcher step = MONTH_STEP.matcher(month);
        if (step.matches()) {
            int from = "*".equals(step.group(1)) ? 1 : Integer.parseInt(step.group(1));
            int every = Integer.parseInt(step.group(2));
            if (every <= 1 && from == 1) {
                return "";
            }
            List<String> list = new ArrayList<>();
            for (int m = from; m <= 12 && every > 0; m += every) {
                list.add(String.valueOf(m));
            }
            return String.join("·", list) + "월 ";
        }
        return month.replace(",", "·") + "월 ";
    }

    /** 월 칸이 2개월 이상 간격이면 "3개월마다", 아니면 null. */
    private static String monthEvery(String month) {
        Matcher step = MONTH_STEP.matcher(month);
        if (!step.matches()) {
            return null;
        }
        int every = Integer.parseInt(step.group(2));
        return every >= 2 ? every + "개월마다" : null;
    }

    private static final Pattern MONTH_STEP = Pattern.compile("(\\*|\\d{1,2})/(\\d{1,2})");

    private static boolean any(String field) {
        return "*".equals(field) || "?".equals(field);
    }

    /** 시·분 → "02:00", "02:00·14:00", "6시간마다(0시부터, 매시 00분)", "매시간 30분". 못 읽으면 null. */
    private static String time(String hour, String min) {
        if (!min.matches("\\d{1,2}")) {
            return null;
        }
        String mm = "%02d".formatted(Integer.parseInt(min));
        if (hour.matches("\\d{1,2}(,\\d{1,2})*")) {
            List<String> times = new ArrayList<>();
            for (String h : hour.split(",")) {
                times.add("%02d:%s".formatted(Integer.parseInt(h), mm));
            }
            return String.join("·", times);
        }
        if ("*".equals(hour)) {
            return "매시간 " + mm + "분";
        }
        if (hour.matches("(\\*|\\d{1,2})/\\d{1,2}")) {
            String[] p = hour.split("/");
            String from = "*".equals(p[0]) ? "0" : String.valueOf(Integer.parseInt(p[0]));
            return Integer.parseInt(p[1]) + "시간마다(" + from + "시부터, 매번 " + mm + "분)";
        }
        return null;
    }

    /** 요일 칸 → "월·목", "월~금". 못 읽으면 null. */
    private static String days(String dow) {
        List<String> parts = new ArrayList<>();
        for (String part : dow.toUpperCase().split(",")) {
            String[] range = part.split("-");
            if (range.length == 2) {
                String a = day(range[0]);
                String b = day(range[1]);
                if (a == null || b == null) {
                    return null;
                }
                parts.add(a + "~" + b);
            } else {
                String d = day(part);
                if (d == null) {
                    return null;
                }
                parts.add(d);
            }
        }
        return String.join("·", parts) + "요일";
    }

    private static String day(String token) {
        if (token.matches("[0-7]")) {
            return DAY_NAMES[Integer.parseInt(token)];
        }
        int i = DAY_CODES.indexOf(token);
        return i < 0 ? null : DAY_NAMES[i];
    }
}
