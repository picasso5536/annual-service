package com.company.leave.audit;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 이벤트 로그(audit_logs) 연도 칸 만들기. audit_logs 는 한국 시간 연도별 칸으로 나뉜 표다(V39, 설계
 * docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계). 칸이 없는 연도의 기록은 저장되지 않으므로
 * (DEFAULT 칸을 두지 않음) 올해·내년 칸을 미리 만들어 둔다.
 * <ul>
 *   <li>칸 이름·경계: {@code audit_logs_y2026} = 2026-01-01 00:00:00+09 이상 2027-01-01 00:00:00+09 미만. V39 와 같은 꼴</li>
 *   <li>부르는 곳: 서버 시작({@code batch.AuditPartitionScheduler#run}), 매일 00:20 작업, 복원 직후({@code RestoreService}:
 *       지난해에 만든 백업에는 올해 칸이 없을 수 있다)</li>
 *   <li>SQL 은 연도(int)만 끼워 넣는 고정 꼴이라 바깥 글자가 들어갈 길이 없다</li>
 * </ul>
 */
@Component
public class AuditLogPartitions {

    private static final Logger log = LoggerFactory.getLogger(AuditLogPartitions.class);

    /** 칸 경계의 시간대. 한국은 1988년 뒤로 서머타임이 없어 늘 +09:00 이다(V39 의 경계 글자 '+09' 와 같음) */
    static final ZoneOffset KST = ZoneOffset.ofHours(9);
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final String PARENT = "audit_logs";
    static final String PREFIX = "audit_logs_y";
    /** 칸을 만들 수 있는 연도. 다음 해 경계까지 네 자리 연도로 쓰도록 9998 까지 */
    static final int MIN_YEAR = 1900;
    static final int MAX_YEAR = 9998;
    private static final Pattern NAME = Pattern.compile(PREFIX + "(\\d{4})");

    /**
     * 이 부모 표에 붙은 칸 이름들. 부모 이름은 고정값이다. to_regclass 는 실행할 때마다 표를 찾으므로 복원으로 표를 새로 만든 뒤에도
     * 맞는 표를 본다(표가 없으면 빈 목록)
     */
    static final String LIST_SQL = "SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid "
            + "WHERE i.inhparent = to_regclass('" + PARENT + "')";

    private final JdbcTemplate jdbc;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계) */
    private final Clock clock;

    @Autowired
    public AuditLogPartitions(JdbcTemplate jdbc) {
        this(jdbc, Clock.system(SEOUL));
    }

    AuditLogPartitions(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 칸 이름: 2026 → audit_logs_y2026. */
    public static String partitionName(int year) {
        return PREFIX + checkYear(year);
    }

    /** 그해 칸의 시작(포함): 한국 시간 1월 1일 0시. 끝(제외)은 다음 해의 시작이다. */
    public static Instant yearStart(int year) {
        return OffsetDateTime.of(checkYear(year), 1, 1, 0, 0, 0, 0, KST).toInstant();
    }

    /** 이 시각의 기록이 들어갈 칸의 연도(한국 시간). */
    public static int yearOf(Instant at) {
        return at.atOffset(KST).getYear();
    }

    /** 그해 칸을 만드는 SQL. 이미 있으면 PostgreSQL 이 알림만 남기고 넘어간다. */
    public static String createSql(int year) {
        checkYear(year);
        return "CREATE TABLE IF NOT EXISTS " + partitionName(year) + " PARTITION OF " + PARENT
                + " FOR VALUES FROM ('" + bound(year) + "') TO ('" + bound(year + 1) + "')";
    }

    /** 경계 글자 "2026-01-01 00:00:00+09". */
    static String bound(int year) {
        return String.format("%04d-01-01 00:00:00+09", year);
    }

    /** 오늘(한국 날짜) 기준으로 있어야 하는 칸: 올해·내년. */
    public List<Integer> requiredYears() {
        int thisYear = LocalDate.now(clock.withZone(SEOUL)).getYear();
        return List.of(thisYear, thisYear + 1);
    }

    /** 지금 붙어 있는 칸의 연도(이름이 audit_logs_yYYYY 인 것만). */
    public Set<Integer> existingYears() {
        Set<Integer> years = new TreeSet<>();
        for (String name : jdbc.queryForList(LIST_SQL, String.class)) {
            Matcher m = NAME.matcher(name);
            if (m.matches()) {
                years.add(Integer.parseInt(m.group(1)));
            }
        }
        return years;
    }

    /** 올해·내년 중 칸이 없는 연도. */
    public List<Integer> missingYears() {
        Set<Integer> existing = existingYears();
        return requiredYears().stream().filter(y -> !existing.contains(y)).toList();
    }

    /**
     * 올해·내년 칸 중 없는 것을 만든다.
     *
     * @return 결과(새로 만든 연도, 이미 있던 연도)
     */
    public Result ensure() {
        List<Integer> required = requiredYears();
        Set<Integer> existing = existingYears();
        List<Integer> created = new ArrayList<>();
        List<Integer> present = new ArrayList<>();
        for (int year : required) {
            if (existing.contains(year)) {
                present.add(year);
            } else {
                jdbc.execute(createSql(year));
                created.add(year);
                log.info("[이벤트 로그] {} 칸을 만들었습니다", partitionName(year));
            }
        }
        return new Result(created, present);
    }

    /**
     * {@link #ensure} 를 하되 실패해도 던지지 않는다(복원 직후). 실패하면 매일 00:20 작업이 다시 만든다.
     *
     * @return 결과, 실패하면 null
     */
    public Result ensureQuietly() {
        try {
            return ensure();
        } catch (RuntimeException ex) {
            log.warn("[이벤트 로그] 연도 칸을 만들지 못했습니다(매일 00:20 에 다시 시도): {}", ex.getMessage());
            return null;
        }
    }

    /**
     * 칸 만들기 결과.
     *
     * @param created 새로 만든 연도
     * @param present 이미 있던 연도
     */
    public record Result(List<Integer> created, List<Integer> present) {

        /** 자동화 탭에 남길 문구. 예: "2027년 칸 만듦, 2026년 칸 있음". 연도만 들어간다. */
        public String summary() {
            List<String> parts = new ArrayList<>();
            if (!created.isEmpty()) {
                parts.add(years(created) + " 칸 만듦");
            }
            if (!present.isEmpty()) {
                parts.add(years(present) + " 칸 있음");
            }
            return String.join(", ", parts);
        }

        private static String years(List<Integer> years) {
            return String.join("·", years.stream().map(y -> y + "년").toList());
        }
    }

    private static int checkYear(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new IllegalArgumentException("이벤트 로그 칸 연도가 범위를 벗어났습니다: " + year);
        }
        return year;
    }
}
