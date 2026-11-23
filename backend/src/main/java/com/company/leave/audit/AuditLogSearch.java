package com.company.leave.audit;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.employee.repository.EmployeeText;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.data.jpa.domain.Specification;

/**
 * 이벤트 로그 검색 조건. 늘 조회 기간({@link AuditLogPeriod}) 안에서만 찾고, 검색 단어마다 표의 어느 칸이든 맞으면 되고,
 * 단어끼리는 모두 만족해야 한다.
 * <ul>
 *   <li>사용자: 이름·이메일이 맞는 직원이 처리한 기록(actor_id), 그리고 그 직원 계정에 대한 로그인 실패·차단 기록
 *       (대상 ID = 직원 ID). 처리자 이름은 암호문이라(V33·V34) 자바에서 직원을 고른다.
 *       직원이 아닌 기록(없는 아이디로 로그인 실패 등)은 이름으로 찾지 못한다</li>
 *   <li>대상 ID: 부분 일치. 상세는 암호문이라 찾지 않는다(2026-10-29 추가 결정 2)</li>
 *   <li>동작·대상: 코드 또는 한글 표시 이름(예: "로그인" → LOGIN, "휴가" → leave-requests·leave-types)</li>
 *   <li>결과: "성공" / "실패"</li>
 *   <li>날짜: 2026-10-01, 2026.10.01, 2026-10, 2026 (한국 시간 기준 그날·그달·그해),
 *       11-03·11.3 (연도 없이: 해마다 그날, 최근 순이라 올해가 먼저)</li>
 *   <li>시각: 13:01:13(그 초), 13:01(그 분), 13시·13:(그 시). 날짜와 상관없이 하루 중 그 시각(한국 시간).
 *       날짜와 함께 쓰면("2026-11-05 13:01") 그날 그 시각이다(2026-11-06 사용자 요청)</li>
 * </ul>
 */
final class AuditLogSearch {

    /** 화면이 한국 시간으로 보여 주므로 날짜 검색도 한국 시간 기준. */
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private AuditLogSearch() {
    }

    /**
     * 기간 안에서 검색어로 찾는 조건. 기간 조건은 검색어와 상관없이 늘 들어간다(전체 건수도 그 안에서만 센다).
     * 날짜·시각 검색어는 기간 안에서 더 좁힌다.
     *
     * @param employees 사용자 조건용 전체 직원 이름·이메일(검색어가 없으면 빈 목록이어도 된다)
     * @param period    조회 기간({@link AuditLogPeriod#resolve} 로 검사한 값)
     */
    static Specification<AuditLog> of(String keyword, List<EmployeeText> employees, AuditLogPeriod period) {
        List<String> tokens = SearchKeywords.tokens(keyword);
        return (root, query, cb) -> {
            List<Predicate> all = new ArrayList<>();
            all.add(cb.greaterThanOrEqualTo(root.get("createdAt"), period.startInclusive()));
            all.add(cb.lessThan(root.get("createdAt"), period.endExclusive()));
            for (String token : tokens) {
                all.add(cb.or(anyColumn(root, cb, employees, token).toArray(Predicate[]::new)));
            }
            return cb.and(all.toArray(Predicate[]::new));
        };
    }

    private static List<Predicate> anyColumn(Root<AuditLog> root, CriteriaBuilder cb, List<EmployeeText> employees,
                                             String token) {
        String like = SearchKeywords.likePattern(token);
        List<Predicate> or = new ArrayList<>();
        for (String column : List.of("action", "entityType", "entityId")) {
            or.add(cb.like(cb.lower(root.get(column)), like, '\\'));
        }
        Set<Long> actors = employees.stream().filter(e -> e.nameOrEmailContains(token)).map(EmployeeText::id)
                .collect(Collectors.toSet());
        if (!actors.isEmpty()) {
            or.add(root.get("actorId").in(actors));
            // 로그인 실패·차단: 누가 입력했는지 몰라 처리자(actor_id)는 비우고, 시도한 계정을 대상 ID 로 남긴다(AuthService)
            or.add(cb.and(cb.equal(root.get("action"), "LOGIN"), cb.equal(root.get("entityType"), "auth"),
                    root.get("entityId").in(actors.stream().map(String::valueOf).toList())));
        }
        String id = token.startsWith("#") ? token.substring(1) : null;
        if (id != null && !id.isEmpty()) {
            or.add(cb.equal(root.get("entityId"), id));
        }
        Set<String> actions = SearchKeywords.codesMatching(AuditLabels.ACTIONS, token);
        if (!actions.isEmpty()) {
            or.add(root.get("action").in(actions));
        }
        Set<String> resources = SearchKeywords.codesMatching(AuditLabels.RESOURCES, token);
        if (!resources.isEmpty()) {
            or.add(root.get("entityType").in(resources));
        }
        if ("성공".contains(token)) {
            or.add(cb.isTrue(root.get("success")));
        }
        if ("실패".contains(token)) {
            or.add(cb.isFalse(root.get("success")));
        }
        Predicate date = dateRange(root, cb, token);
        if (date != null) {
            or.add(date);
        }
        String monthDay = monthDay(token);
        if (monthDay != null) {
            or.add(cb.equal(koreanText(root, cb, "MM-DD"), monthDay));
        }
        String clock = clockPrefix(token);
        if (clock != null) {
            or.add(cb.like(koreanText(root, cb, "HH24:MI:SS"), clock + "%"));
        }
        return or;
    }

    /** 11-03 · 11.03 · 11/03 · 11-3 (연도 없는 월·일) */
    private static final Pattern MONTH_DAY = Pattern.compile("^(\\d{1,2})-(\\d{1,2})$");

    /**
     * 연도 없는 날짜를 "MM-DD" 로: "11-3" → "11-03". 해마다 그날을 찾는다(목록은 최근 순이라 올해가 먼저 나온다).
     * 없는 날(13-01, 02-30)이면 null. 2월 29일은 윤년에만 있으므로 받는다.
     */
    static String monthDay(String token) {
        String normalized = token.replace('.', '-').replace('/', '-');
        if (normalized.endsWith("-")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        Matcher m = MONTH_DAY.matcher(normalized);
        if (!m.matches()) {
            return null;
        }
        try {
            MonthDay day = MonthDay.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            return String.format("%02d-%02d", day.getMonthValue(), day.getDayOfMonth());
        } catch (DateTimeException notDay) {
            return null;
        }
    }

    /** 13:01:13 · 13:01 · 13시 · 13: (시는 한 자리도 된다: 9:05) */
    private static final Pattern CLOCK = Pattern.compile("^(\\d{1,2})(?::(\\d{2})(?::(\\d{2}))?|:|시)$");

    /**
     * 시각 단어를 화면 시각 모양(HH:MM:SS)의 앞부분으로: "13:01:13" → "13:01:13", "13:01" → "13:01:", "13시" → "13:".
     * 끝에 ":" 를 붙여 "1:"(1시)가 "10:"~"19:" 를 찾지 않게 한다. 시각이 아니거나 범위(0~23시, 0~59분·초) 밖이면 null.
     */
    static String clockPrefix(String token) {
        Matcher m = CLOCK.matcher(token);
        if (!m.matches()) {
            return null;
        }
        int hour = Integer.parseInt(m.group(1));
        if (hour > 23) {
            return null;
        }
        StringBuilder prefix = new StringBuilder(String.format("%02d:", hour));
        if (m.group(2) != null) {
            int minute = Integer.parseInt(m.group(2));
            if (minute > 59) {
                return null;
            }
            prefix.append(String.format("%02d", minute));
            if (m.group(3) != null) {
                int second = Integer.parseInt(m.group(3));
                if (second > 59) {
                    return null;
                }
                prefix.append(String.format(":%02d", second));
            } else {
                prefix.append(':');
            }
        }
        return prefix.toString();
    }

    /**
     * 기록 시각을 한국 시간 글자로(PostgreSQL to_char(timezone('Asia/Seoul', created_at), format)).
     * format 예: "HH24:MI:SS" → "13:01:13", "MM-DD" → "11-03"
     */
    private static Expression<String> koreanText(Root<AuditLog> root, CriteriaBuilder cb, String format) {
        Expression<LocalDateTime> local = cb.function("timezone", LocalDateTime.class,
                cb.literal(ZONE.getId()), root.get("createdAt"));
        return cb.function("to_char", String.class, local, cb.literal(format));
    }

    /** 날짜로 볼 연도 범위. 밖이면 날짜가 아닌 글자로만 찾는다 */
    static final int MIN_YEAR = 1900;
    static final int MAX_YEAR = 9999;

    /**
     * 2026-10-01 · 2026.10.01 · 2026/10/01 → 그날, 2026-10 → 그달, 2026 → 그해. 날짜가 아니면 null.
     * 연도가 {@link #MIN_YEAR}~{@link #MAX_YEAR} 밖이면(+999999999-12-31 등) 날짜로 보지 않는다: 다음 날 계산이 넘치거나
     * DB 가 다룰 수 없는 시각이 되어 500 이 나던 것(2026-10-21 오류 분석 M4).
     */
    private static Predicate dateRange(Root<AuditLog> root, CriteriaBuilder cb, String token) {
        String normalized = token.replace('.', '-').replace('/', '-');
        if (normalized.endsWith("-")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.matches("\\d{4}")) {
            int year = Integer.parseInt(normalized);
            return inRange(year)
                    ? between(root, cb, LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1)) : null;
        }
        try {
            LocalDate day = LocalDate.parse(normalized);
            return inRange(day.getYear()) ? between(root, cb, day, day.plusDays(1)) : null;
        } catch (DateTimeParseException notDay) {
            try {
                YearMonth month = YearMonth.parse(normalized);
                return inRange(month.getYear()) ? between(root, cb, month.atDay(1), month.plusMonths(1).atDay(1)) : null;
            } catch (DateTimeParseException notMonth) {
                return null;
            }
        }
    }

    private static boolean inRange(int year) {
        return year >= MIN_YEAR && year <= MAX_YEAR;
    }

    private static Predicate between(Root<AuditLog> root, CriteriaBuilder cb, LocalDate from, LocalDate toExclusive) {
        return cb.and(
                cb.greaterThanOrEqualTo(root.get("createdAt"), from.atStartOfDay(ZONE).toInstant()),
                cb.lessThan(root.get("createdAt"), toExclusive.atStartOfDay(ZONE).toInstant()));
    }
}
