package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 이벤트 로그 연도 칸({@link AuditLogPartitions}, V39 연도별 파티셔닝). 칸은 한국 시간 연도로 나뉘고 DEFAULT 칸이 없어,
 * 칸이 없는 연도의 기록은 저장되지 않는다. 그래서 칸 이름·경계가 V39 와 같아야 하고, 올해·내년 칸을 빠짐없이 만들어야 한다.
 * 근거: docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계. 실제 DB 동작은
 * {@code AuditLogPartitionMigrationTest}(Docker 필요)가 본다.
 */
@DisplayName("이벤트 로그 연도 칸")
class AuditLogPartitionsTest {

    /** 서울 2026-12-31 23:59:59 (UTC 로는 같은 날 14:59:59) */
    private static final Instant LAST_SECOND_OF_2026_KST = Instant.parse("2026-12-31T14:59:59Z");
    /** 서울 2027-01-01 00:00:00 (UTC 로는 아직 2026-12-31) */
    private static final Instant NEW_YEAR_2027_KST = Instant.parse("2026-12-31T15:00:00Z");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    // 칸 경계가 UTC 로 잡히면 한국 시간 1월 1일 0시~9시 기록이 지난해 칸에 들어가 연도 조회에서 빠진다.
    @Test
    @DisplayName("칸 경계는 한국 시간 1월 1일 0시다")
    void yearBoundaryIsMidnightKst() {
        // when & then: 2027년 칸은 UTC 2026-12-31 15:00 부터, 한국 12월 31일 마지막 초는 2026년 칸, 새해 0시는 2027년 칸
        assertThat(AuditLogPartitions.yearStart(2027)).isEqualTo(NEW_YEAR_2027_KST);
        assertThat(AuditLogPartitions.yearOf(LAST_SECOND_OF_2026_KST)).isEqualTo(2026);
        assertThat(AuditLogPartitions.yearOf(NEW_YEAR_2027_KST)).isEqualTo(2027);
    }

    // 이름·경계 글자가 V39 가 만든 칸과 다르면 같은 연도에 칸이 겹쳐 CREATE 가 실패한다.
    @Test
    @DisplayName("칸 이름과 만드는 SQL 은 V39 와 같은 꼴이다")
    void partitionNameAndSqlMatchMigration() {
        // when & then: audit_logs_y2027, 경계는 '+09' 를 붙인 한국 시각, 이미 있으면 건너뛰는 CREATE
        assertThat(AuditLogPartitions.partitionName(2027)).isEqualTo("audit_logs_y2027");
        assertThat(AuditLogPartitions.createSql(2027)).isEqualTo("CREATE TABLE IF NOT EXISTS audit_logs_y2027 "
                + "PARTITION OF audit_logs FOR VALUES FROM ('2027-01-01 00:00:00+09') TO ('2028-01-01 00:00:00+09')");
    }

    // 연도는 SQL 에 그대로 들어가므로 네 자리 범위 밖은 만들지 않는다(다음 해 경계가 다섯 자리가 되는 9999 포함).
    @Test
    @DisplayName("범위 밖 연도로는 칸을 만들지 않는다")
    void rejectsYearOutOfRange() {
        // when & then: 1899·9999 는 거절, 9998 은 다음 해 경계 9999 까지 네 자리라 허용
        assertThatThrownBy(() -> AuditLogPartitions.createSql(1899)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AuditLogPartitions.createSql(9999)).isInstanceOf(IllegalArgumentException.class);
        assertThat(AuditLogPartitions.createSql(9998)).endsWith("TO ('9999-01-01 00:00:00+09')");
    }

    // 서버 시계가 UTC 여도 한국 날짜로 올해를 정해야 한다. 한국 새해 0시~9시에 지난해로 보면 새해 칸을 늦게 만든다.
    @Test
    @DisplayName("올해는 한국 날짜로 정하고 올해와 내년 칸이 필요하다")
    void requiredYearsFollowKoreanDate() {
        // given: UTC 시계로 2026-12-31 15:00(한국 2027-01-01 0시)
        AuditLogPartitions partitions = new AuditLogPartitions(jdbc, Clock.fixed(NEW_YEAR_2027_KST, ZoneOffset.UTC));

        // when & then: 2027·2028
        assertThat(partitions.requiredYears()).containsExactly(2027, 2028);
    }

    // 매일 도는 작업이라 이미 있는 칸은 건드리지 않고 없는 칸만 만들어야 한다. 결과 문구는 자동화 탭에 그대로 나온다.
    @Test
    @DisplayName("올해 칸이 있고 내년 칸이 없으면 내년 칸만 만든다")
    void createsOnlyMissingNextYear() {
        // given: 한국 2026-12-31, 2025·2026 칸과 이름 꼴이 다른 표가 붙어 있음
        AuditLogPartitions partitions = new AuditLogPartitions(jdbc, Clock.fixed(LAST_SECOND_OF_2026_KST, ZoneOffset.UTC));
        when(jdbc.queryForList(AuditLogPartitions.LIST_SQL, String.class))
                .thenReturn(List.of("audit_logs_y2025", "audit_logs_y2026", "audit_logs_old"));

        // when: 칸 준비
        AuditLogPartitions.Result result = partitions.ensure();

        // then: 2027년 칸 SQL 만 실행했고, 문구는 "2027년 칸 만듦, 2026년 칸 있음"
        verify(jdbc).execute(AuditLogPartitions.createSql(2027));
        verify(jdbc, never()).execute(AuditLogPartitions.createSql(2026));
        assertThat(result.created()).containsExactly(2027);
        assertThat(result.summary()).isEqualTo("2027년 칸 만듦, 2026년 칸 있음");
    }

    // 둘 다 있으면 DDL 을 하나도 실행하지 않는다(매일 표 잠금을 잡지 않게).
    @Test
    @DisplayName("올해와 내년 칸이 모두 있으면 아무것도 만들지 않는다")
    void doesNothingWhenBothExist() {
        // given: 한국 2026-11-23, 2026·2027 칸이 있음
        AuditLogPartitions partitions = new AuditLogPartitions(jdbc,
                Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC));
        when(jdbc.queryForList(AuditLogPartitions.LIST_SQL, String.class))
                .thenReturn(List.of("audit_logs_y2026", "audit_logs_y2027"));

        // when: 칸 준비
        AuditLogPartitions.Result result = partitions.ensure();

        // then: CREATE 없음, 문구는 "2026년·2027년 칸 있음"
        verify(jdbc, never()).execute(anyString());
        assertThat(partitions.missingYears()).isEmpty();
        assertThat(result.summary()).isEqualTo("2026년·2027년 칸 있음");
    }

    // 복원 직후에는 칸 만들기가 실패해도 복원 자체를 실패로 돌리지 않는다(매일 00:20 작업이 다시 만든다).
    @Test
    @DisplayName("조용히 만들기는 DB 오류를 던지지 않고 빈 결과를 돌려준다")
    void ensureQuietlySwallowsFailure() {
        // given: 칸 목록을 읽다가 DB 오류
        AuditLogPartitions partitions = new AuditLogPartitions(jdbc,
                Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC));
        doThrow(new DataAccessResourceFailureException("연결 끊김"))
                .when(jdbc).queryForList(AuditLogPartitions.LIST_SQL, String.class);

        // when & then: 예외 없이 null
        assertThat(partitions.ensureQuietly()).isNull();
    }
}
