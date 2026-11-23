-- 이벤트 로그(audit_logs)를 한국 시간 연도별 칸으로 나눈다(2026-11-23 결정, 설계 docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계).
-- 조회는 늘 기간이 붙으므로(1단계) 그 기간이 걸친 연도 칸만 읽는다.
-- - 칸: audit_logs_y2026 = 2026-01-01 00:00:00+09 이상 2027-01-01 00:00:00+09 미만. 이름·경계는 앱의 audit/AuditLogPartitions 와 같은 꼴이다
-- - 기본키 (id, created_at): 파티션 표의 PK 에는 나누는 칸이 들어가야 한다(PostgreSQL 규칙)
-- - id 는 GENERATED ALWAYS AS IDENTITY: 사람이 번호를 직접 넣지 못한다(OVERRIDING SYSTEM VALUE 를 일부러 쓰지 않으면).
--   칸 사이 번호 중복은 PK 가 막지 못하므로 번호는 DB 만 매기게 한다. 기존 번호 다음부터 이어진다
-- - DEFAULT 칸은 두지 않는다. 내년 칸은 서버 시작 때와 매일 00:20 작업(AuditPartitionScheduler)이 미리 만든다
-- 칸 모양(V1 + V33: actor_name·detail 은 암호문이라 TEXT)은 그대로 옮긴다.

-- 1. 옛 표를 옆으로 치운다(새 표가 원래 이름·PK 이름·시퀀스 이름을 쓰게)
ALTER TABLE audit_logs RENAME TO audit_logs_old;
ALTER INDEX audit_logs_pkey RENAME TO audit_logs_old_pkey;
ALTER INDEX idx_audit_created RENAME TO idx_audit_created_old;
DO $$
DECLARE
    seq TEXT := pg_get_serial_sequence('audit_logs_old', 'id');
BEGIN
    IF seq IS NOT NULL THEN
        EXECUTE format('ALTER SEQUENCE %s RENAME TO audit_logs_old_id_seq', seq);
    END IF;
END $$;

-- 2. 새 부모 표
CREATE TABLE audit_logs (
    id           BIGINT        GENERATED ALWAYS AS IDENTITY,
    actor_id     BIGINT,
    actor_name   TEXT,
    action       VARCHAR(60)   NOT NULL,
    entity_type  VARCHAR(60),
    entity_id    VARCHAR(60),
    detail       TEXT,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    success      BOOLEAN       NOT NULL DEFAULT TRUE,
    CONSTRAINT audit_logs_pkey PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

-- 3. 칸: 기존 기록의 가장 이른 한국 연도(없으면 올해)부터 내년까지. 기록이 내년보다 뒤에 있으면(서버 시계 오류) 그해까지
DO $$
DECLARE
    this_year  INT := EXTRACT(YEAR FROM now() AT TIME ZONE 'Asia/Seoul')::INT;
    first_year INT;
    last_year  INT;
BEGIN
    SELECT LEAST(COALESCE(MIN(EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Seoul'))::INT, this_year), this_year),
           GREATEST(COALESCE(MAX(EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Seoul'))::INT, this_year), this_year + 1)
      INTO first_year, last_year
      FROM audit_logs_old;
    FOR y IN first_year..last_year LOOP
        EXECUTE format('CREATE TABLE audit_logs_y%s PARTITION OF audit_logs FOR VALUES FROM (%L) TO (%L)',
                       y, y || '-01-01 00:00:00+09', (y + 1) || '-01-01 00:00:00+09');
    END LOOP;
END $$;

-- 4. 기존 기록을 번호 그대로 옮긴다(GENERATED ALWAYS 라 OVERRIDING SYSTEM VALUE 가 있어야 번호를 넣을 수 있다)
INSERT INTO audit_logs (id, actor_id, actor_name, action, entity_type, entity_id, detail, created_at, success)
OVERRIDING SYSTEM VALUE
SELECT id, actor_id, actor_name, action, entity_type, entity_id, detail, created_at, success
  FROM audit_logs_old;

-- 5. 새 번호는 옛 시퀀스가 마지막으로 준 번호·가장 큰 번호 중 큰 것 다음부터(지운 기록·되돌린 INSERT 의 번호도 다시 쓰지 않게)
DO $$
DECLARE
    last_given BIGINT := 0;
    max_id     BIGINT;
BEGIN
    IF to_regclass('audit_logs_old_id_seq') IS NOT NULL THEN
        SELECT CASE WHEN is_called THEN last_value ELSE last_value - 1 END INTO last_given FROM audit_logs_old_id_seq;
    END IF;
    SELECT COALESCE(MAX(id), 0) INTO max_id FROM audit_logs;
    PERFORM setval(pg_get_serial_sequence('audit_logs', 'id'), GREATEST(last_given, max_id) + 1, false);
END $$;

DROP TABLE audit_logs_old;

-- 6. 조회 기간(created_at) 인덱스. 부모에 만들면 칸마다 생기고, 나중에 만드는 칸에도 자동으로 생긴다
CREATE INDEX idx_audit_created ON audit_logs (created_at);
