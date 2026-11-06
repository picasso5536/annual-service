package com.company.leave.batch;

import com.company.leave.audit.AuditService;
import com.company.leave.backup.MaintenanceMode;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.realtime.RealtimeHub;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 자동 작업(스케줄러)의 마지막 실행 결과를 scheduled_job_runs 에 남긴다. 자동화 탭에서 보여 준다.
 * 기록에 실패해도 작업 자체는 막지 않는다(로그만 남김).
 * 작업이 끝나면(성공·실패) 열려 있는 화면에 실시간 신호를 보내 바뀐 데이터를 다시 불러오게 한다.
 * 자동 실행(예약 시각·서버 시작)의 결과(성공·실패·건너뜀)는 이벤트 로그에도 한 줄 남긴다({@link #AUDIT_ACTION}, 2026-11-06).
 * 관리자 버튼으로 돌린 실행({@link #runManual})은 그 요청이 이벤트 로그에 남으므로 여기서 또 남기지 않는다.
 */
@Component
public class JobRunRecorder {

    public static final String HOLIDAY_SYNC = "holiday-sync";
    public static final String LEAVE_GRANT = "leave-grant";
    public static final String PROMOTION_AUTO = "promotion-auto";
    public static final String BACKUP_AUTO = "backup-auto";

    /** 예상 못 한 오류 대신 화면·DB 에 남기는 문구(원문은 서버 로그에만, 보안 점검 L23) */
    public static final String UNEXPECTED_FAILURE = "예상하지 못한 오류로 실패했습니다. 자세한 내용은 서버 로그를 확인하세요.";

    /**
     * 실행 기록 문구에 직원을 적을 때 쓰는 꼴("직원 #12"). 이 표는 암호화하지 않으므로 이름 대신 번호만 남기고,
     * 자동화 탭이 보여 줄 때 이름으로 바꾼다({@link AutomationService}). 서버 로그에 같은 문구가 찍혀도 이름이 남지 않는다
     * (2026-10-30, 개인정보 암호화 결정 추가 결정 1).
     */
    static final Pattern EMPLOYEE_REF = Pattern.compile("직원 #(\\d{1,18})");

    private static final Logger log = LoggerFactory.getLogger(JobRunRecorder.class);
    private static final int MAX_MESSAGE = 500;

    /** 연차 데이터를 바꾸는 작업: 복원과 동시에 돌지 않게 한다(2026-10-21 오류 분석 H4) */
    static final Set<String> DATA_JOBS = Set.of(HOLIDAY_SYNC, LEAVE_GRANT);
    /** 끝나지 않은 채 남은 "실행 중" 기록을 바꿀 문구(L5) */
    static final String INTERRUPTED = "중단됨: 끝나기 전에 서버가 다시 시작되었거나 데이터를 복원했습니다.";

    /** 이벤트 로그 동작·대상 코드(표시 이름은 AuditLabels: "예약 작업 실행", "예약 작업") */
    public static final String AUDIT_ACTION = "job_run";
    public static final String AUDIT_ENTITY = "jobs";

    /** 이벤트 로그 상세에 쓰는 작업 이름(자동화 탭과 같은 이름) */
    static final Map<String, String> JOB_NAMES = Map.of(
            HOLIDAY_SYNC, "공휴일 동기화",
            LEAVE_GRANT, "연차 부여·소멸",
            PROMOTION_AUTO, "연차 촉진 자동 발송",
            BACKUP_AUTO, "자동 백업");

    private final JdbcTemplate jdbc;
    /** 없으면(단위 테스트) 신호를 보내지 않는다 */
    private final RealtimeHub realtime;
    /** 없으면(단위 테스트) 복원과의 동시 실행을 막지 않는다 */
    private final MaintenanceMode maintenance;
    /** 없으면(단위 테스트) 이벤트 로그에 남기지 않는다 */
    private final AuditService audit;
    /** 이 서버가 뜬 시각. 이보다 먼저 시작해 끝나지 않은 기록은 서버가 꺼지며 중단된 것이다 */
    private final Instant bootTime = Instant.now();

    @Autowired
    public JobRunRecorder(JdbcTemplate jdbc, RealtimeHub realtime, MaintenanceMode maintenance, AuditService audit) {
        this.jdbc = jdbc;
        this.realtime = realtime;
        this.maintenance = maintenance;
        this.audit = audit;
    }

    /** 이벤트 로그 없이 쓰는 기록기(단위 테스트) */
    public JobRunRecorder(JdbcTemplate jdbc, RealtimeHub realtime, MaintenanceMode maintenance) {
        this(jdbc, realtime, maintenance, null);
    }

    /** 실행 기록 문구에 넣을 직원 표시. {@link #EMPLOYEE_REF} 와 짝이다. */
    public static String employeeRef(Long employeeId) {
        return "직원 #" + employeeId;
    }

    /**
     * 마지막 실행 결과.
     *
     * @param success 성공 true, 실패 false, 건너뜀(꺼짐·설정 없음) null
     */
    public record Run(String job, Instant startedAt, Instant finishedAt, Boolean success, String message) {
    }

    /**
     * 작업을 실행하고 결과를 남긴다. 실패하면 실패로 남기고 예외는 그대로 던진다.
     * 실패 문구는 {@link #failureMessage}: 우리가 쓴 안내(BusinessException)만 그대로, 나머지는 일반 문구.
     *
     * @param body 작업. 결과 요약 문구를 돌려준다(예: "20명 부여·재계산")
     */
    public void run(String job, Supplier<String> body) {
        run(job, body, true);
    }

    /**
     * 관리자가 버튼으로 돌린 실행. {@link #run} 과 같지만 이벤트 로그에는 남기지 않는다
     * (그 요청이 AuditAspect 로 이미 남는다. 두 줄이 되지 않게).
     */
    public void runManual(String job, Supplier<String> body) {
        run(job, body, false);
    }

    private void run(String job, Supplier<String> body, boolean audited) {
        // 연차 부여·공휴일 동기화는 복원과 동시에 돌지 않는다. 복원 중이면 시작하지 않고(기록도 쓰지 않음, DB 를 바꾸는 중)
        // 수동 실행이면 점검 안내(503)로 돌려준다. 자동 실행은 점검 중이면 먼저 MaintenanceSchedulingAspect 가 건너뛴다
        if (maintenance != null && DATA_JOBS.contains(job)) {
            maintenance.runDataJob(() -> {
                record(job, body, audited);
                return null;
            });
        } else {
            record(job, body, audited);
        }
    }

    /**
     * 끝나지 않은 "실행 중" 기록(before 전에 시작한 것)을 "중단됨"으로 바꾼다. 서버가 작업 도중 꺼졌거나,
     * 자동 백업 파일(백업하는 동안 "실행 중"이 들어 있다)로 복원하면 자동화 탭에 "실행 중"이 계속 남았다(오류 분석 L5).
     *
     * @return 바꾼 기록 수
     */
    public int markInterrupted(Instant before) {
        try {
            return jdbc.update("""
                    update scheduled_job_runs set finished_at = ?, success = false, message = ?
                    where finished_at is null and started_at < ?
                    """, Timestamp.from(Instant.now()), INTERRUPTED, Timestamp.from(before));
        } catch (DataAccessException ex) {
            log.warn("중단된 자동 작업 기록 정리 실패: {}", ex.getMessage());
            return 0;
        }
    }

    /** 서버가 뜨면 지난번에 끝나지 못한 기록을 정리한다. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        int count = markInterrupted(bootTime);
        if (count > 0) {
            log.info("[자동 작업] 끝나지 않은 실행 기록 {}건을 중단됨으로 정리", count);
        }
    }

    private void record(String job, Supplier<String> body, boolean audited) {
        Instant startedAt = Instant.now();
        save(job, startedAt, null, null, "실행 중");
        try {
            String summary = body.get();
            save(job, startedAt, Instant.now(), true, summary);
            if (audited) {
                audit(job, "성공: " + summary, true);
            }
        } catch (RuntimeException ex) {
            if (!(ex instanceof BusinessException)) {
                log.error("[자동 작업] {} 예상하지 못한 오류", job, ex);
            }
            String message = "실패: " + failureMessage(ex);
            save(job, startedAt, Instant.now(), false, message);
            if (audited) {
                audit(job, message, false);
            }
            throw ex;
        } finally {
            if (realtime != null) {
                try {
                    realtime.broadcast(null);
                } catch (RuntimeException ex) {
                    // 종료 중 등 신호를 못 보내도 작업 결과는 그대로 둔다
                    log.debug("실시간 신호를 보내지 못함: {}", ex.getMessage());
                }
            }
        }
    }

    /**
     * 자동화 탭(scheduled_job_runs)에 보일 실패 문구. BusinessException 은 우리가 쓴 사용자용 한국어 문구라 그대로
     * (예: "연차 부여: 18명 부여, 2명 실패(직원 #12, 직원 #34)", "백업에 실패했습니다. …"). 그 밖의 예외(DB 오류·NPE·외부
     * 라이브러리)는 메시지에 SQL·클래스 이름·경로·URL 이 섞일 수 있어 일반 문구로 바꾼다(자동 백업 L13 과 같은 기준, 점검 L23).
     */
    public static String failureMessage(RuntimeException ex) {
        return ex instanceof BusinessException ? ex.getMessage() : UNEXPECTED_FAILURE;
    }

    /** 실행하지 않고 건너뛴 사유를 남긴다(꺼져 있음, API 키 없음 등). */
    public void skipped(String job, String reason) {
        Instant now = Instant.now();
        save(job, now, now, null, reason);
        audit(job, "건너뜀: " + reason, true);
    }

    /**
     * 이벤트 로그에 "예약 작업 실행" 한 줄. 행위자는 SYSTEM, 대상 번호는 작업 키, 상세는 "작업 이름 · 결과 문구".
     * 결과 문구는 scheduled_job_runs 와 같아 직원은 번호("직원 #12")로만 나온다. 건너뜀은 실패가 아니므로 성공으로 둔다.
     * 기록에 실패해도 작업은 막지 않는다.
     */
    private void audit(String job, String result, boolean success) {
        if (audit == null) {
            return;
        }
        try {
            audit.record(null, "SYSTEM", AUDIT_ACTION, AUDIT_ENTITY, job,
                    JOB_NAMES.getOrDefault(job, job) + " · " + result, success);
        } catch (RuntimeException ex) {
            log.warn("자동 작업 이벤트 로그 기록 실패 ({}): {}", job, ex.getMessage());
        }
    }

    public Map<String, Run> lastRuns() {
        try {
            return jdbc.query("select job, started_at, finished_at, success, message from scheduled_job_runs",
                            (rs, i) -> new Run(rs.getString("job"),
                                    toInstant(rs.getTimestamp("started_at")), toInstant(rs.getTimestamp("finished_at")),
                                    (Boolean) rs.getObject("success"), rs.getString("message")))
                    .stream().collect(Collectors.toMap(Run::job, r -> r));
        } catch (DataAccessException ex) {
            log.warn("자동 작업 실행 기록 조회 실패: {}", ex.getMessage());
            return Map.of();
        }
    }

    private void save(String job, Instant startedAt, Instant finishedAt, Boolean success, String message) {
        String text = message != null && message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) : message;
        try {
            jdbc.update("""
                    insert into scheduled_job_runs (job, started_at, finished_at, success, message)
                    values (?, ?, ?, ?, ?)
                    on conflict (job) do update set started_at = excluded.started_at,
                        finished_at = excluded.finished_at, success = excluded.success, message = excluded.message
                    """, job, Timestamp.from(startedAt), finishedAt != null ? Timestamp.from(finishedAt) : null,
                    success, text);
        } catch (DataAccessException ex) {
            log.warn("자동 작업 실행 기록 저장 실패 ({}): {}", job, ex.getMessage());
        }
    }

    private static Instant toInstant(Timestamp t) {
        return t != null ? t.toInstant() : null;
    }
}
