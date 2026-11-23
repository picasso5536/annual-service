# 이벤트 로그: 조회 기간 제한과 연도별 파티셔닝 (설계 초안, 2026-11-23)

상태: **1단계 구현(브랜치 feat/audit-log-period), 2단계 구현(브랜치 feat/audit-log-partition, main 병합 전)**. ❓ 표시는 정할 것.

## 배경

- `audit_logs` 는 한 테이블이고 `created_at` 인덱스 하나만 있다. 보관 기간·삭제 기능은 없다(영구 보관).
- 연도별 파티셔닝(`PARTITION BY RANGE (created_at)`)을 검토했다. 파티셔닝은 **조회 조건에 `created_at` 범위가 있을 때만** 해당 연도 칸만 읽는다(partition pruning).
- 지금 화면 검색은 날짜 키워드(`2026`, `2026-03`, `2026-03-02`)를 쓸 때만 범위 조건이 생긴다. 사용자·동작·대상·결과 검색, 연도 없는 날짜(`11-03`), 시각(`13:01`) 검색과 전체 건수 세기는 모든 칸을 읽는다.
- 개발자 의견(2026-11-23): 날짜가 아닌 조건으로 검색할 때가 문제이므로, 화면에서 **최근 6개월 이내만 조회**하거나 **날짜를 지정해서 조회**하게 한다.

## 결정 방향

검색에 늘 기간이 붙게 만든다. 그러면 어떤 검색어를 넣어도 그 기간의 칸만 읽는다. 저장 구조(파티셔닝)는 그 위에 얹는다.

### 1단계: 조회 기간 (DB 변경 없음)

구현: 브랜치 feat/audit-log-period (커밋 fed6843f). 서버 `audit/AuditLogPeriod`·`AuditLogSearch`·`AuditService.years`, 화면 `features/audit/AuditLogPage.tsx`·`auditPeriod.ts`.

**화면** (`features/audit/AuditLogPage.tsx`)
- 검색창 앞에 기간 입력 두 칸(시작일 ~ 종료일)과 빠른 단추(최근 1개월 · 3개월 · 6개월 · 1년)를 둔다.
- ✅6 연도 고르기(예: 2026 · 2025 · 2024): 고르면 그해 1월 1일 ~ 12월 31일이 기간 칸에 채워진다. 1년보다 오래된 기록을 볼 때 쓴다. 목록은 가장 오래된 기록의 연도부터 올해까지다(서버가 `min(created_at)` 으로 알려 준다).
- 처음 값은 최근 6개월이다. 기준은 한국 날짜이고 오늘을 포함한다(예: 오늘이 2026-11-23 이면 2026-05-24 ~ 2026-11-23).
- 기간을 바꾸면 1페이지부터 다시 보여 준다. 빈 목록 문구는 "이 기간에 맞는 기록이 없습니다."로 한다.
- 검색어는 지금처럼 쓴다. 날짜 키워드(`2026-03`)는 기간 안에서 더 좁힌다.

**API** (`GET /api/audit-logs`)
- `from`, `to`(YYYY-MM-DD, 한국 날짜, 양끝 포함)를 추가한다.
- 값이 없으면 서버가 최근 6개월로 정한다. 화면을 거치지 않은 요청도 기간 없이 전체를 읽지 못하게 하기 위해서다.
- 검사는 다음과 같고, 어기면 400 `INVALID_INPUT` 에 한글 문장을 돌려준다.
  - `from` ≤ `to`
  - 두 날짜 사이는 최대 1년(`from` ≥ `to` − 1년 + 1일, 1월 1일 ~ 12월 31일은 윤년이어도 통과). 너무 적다는 의견이 오면 늘린다
    - ❓ 구현할 때 처음 안(`to` ≤ `from` + 1년 − 1일)에서 바꿨다(확인 필요). 처음 안은 2028-02-29 + 1년이 2029-02-28 로 당겨져, 화면의 "최근 1년"(2028-02-29 ~ 2029-02-28)을 그날만 거절한다. 두 식은 2월 29일이 걸릴 때 하루만 다르다
  - 연도는 1900~9999 (`AuditLogSearch.MIN_YEAR`·`MAX_YEAR` 와 같음)
- `AuditLogSearch.of(keyword, employees, period)`(`period` 는 `AuditLogPeriod.resolve` 로 검사한 from·to): 기간 조건 `created_at >= from 00:00(KST) AND created_at < to+1 00:00(KST)` 을 늘 넣는다.
- 전체 건수도 이 기간 안에서만 센다.

**효과**
- 파티셔닝 없이도 `idx_audit_created` 로 기간만큼만 읽는다.
- 2단계 뒤에는 기간에 걸친 연도 칸만 읽는다. 최대 1년이면 많아야 2칸이다.

### 2단계: 연도별 파티셔닝 (V39, 2026-11-23 사용자 허락)

구현: 브랜치 feat/audit-log-partition (커밋 237d56f6, main 병합 전). 마이그레이션 `V39__audit_logs_partition.sql`, 서버 `audit/AuditLogPartitions`·`batch/AuditPartitionScheduler`, 복원 `backup/RestoreService`.

**구조**
- `audit_logs` 를 `PARTITION BY RANGE (created_at)` 부모 테이블로 바꾼다.
- 칸은 한국 시간 연도로 나눈다. 예: `audit_logs_y2026` = `FOR VALUES FROM ('2026-01-01 00:00:00+09') TO ('2027-01-01 00:00:00+09')`.
- 기본키는 `(id, created_at)` 이다. 파티션 테이블의 PK·UNIQUE 에는 PostgreSQL 규칙상 칸을 나누는 열이 들어가야 한다.
  - ✅5 `id` 는 `GENERATED ALWAYS AS IDENTITY` 다. 칸이 달라도 번호가 이어지고, 번호를 넣는 INSERT 는 DB 가 거절한다(SQLSTATE 428C9). 칸 사이 중복은 기본키가 막지 못하므로 번호는 DB 만 매긴다.
  - 번호를 넣어야 하는 곳은 V39 의 옮기기(`INSERT … OVERRIDING SYSTEM VALUE SELECT …`)뿐이다. 앱·테스트에서 번호를 넣는 INSERT 는 없다(찾아봄).
  - pg_dump 는 identity 를 `ALTER TABLE … ADD GENERATED ALWAYS AS IDENTITY` 로 담고 칸에는 COPY 로 넣으므로 복원에 영향이 없다(PostgreSQL 16 에서 덤프·`psql --single-transaction` 복원으로 확인).
- `created_at` 인덱스(`idx_audit_created`)는 부모에 있어 칸마다, 나중에 만드는 칸에도 생긴다.
- 엔티티(`AuditLog`)는 `@Id id`(`GenerationType.IDENTITY`) 그대로 둔다. Hibernate 7.4 `PostgreSQLDialect` 는 "PARTITIONED TABLE" 을 테이블 형식으로 인식하므로 `validate` 가 부모 테이블을 찾는다. 실제 기동 확인은 `AuditLogPartitionMigrationTest`(Docker 필요)가 한다.

**마이그레이션** (V39)
1. 옛 표·기본키 인덱스·`idx_audit_created`·시퀀스 이름을 `*_old` 로 바꾼다(새 표가 원래 이름을 쓰게).
2. 새 부모 테이블을 만든다. 칸 모양은 V1 + V33 그대로(`actor_name`·`detail` TEXT, 나머지 VARCHAR(60)·BIGINT·TIMESTAMPTZ·BOOLEAN, 기본값 `now()`·`TRUE`).
3. 기존 기록의 가장 이른 한국 연도(없으면 올해)부터 내년까지 칸을 만든다(DO 블록). 기록이 내년보다 뒤에 있으면(시계 오류) 그해까지 만든다.
4. 기록을 번호 그대로 옮긴다(`OVERRIDING SYSTEM VALUE`).
5. 새 번호를 "옛 시퀀스가 마지막으로 준 번호"와 "가장 큰 번호" 중 큰 것 다음으로 맞춘다(`setval`). 되돌린 INSERT 가 쓴 번호도 다시 쓰지 않는다.
6. 옛 표를 지우고(시퀀스도 함께 지워진다) 부모에 `idx_audit_created` 를 만든다.
- 로컬 PostgreSQL 16 에서 확인: 한국 시간 2024-12-31 23:59:59 기록은 2024년 칸, 2025-01-01 0시 기록은 2025년 칸, 옛 시퀀스가 5까지 썼으면 새 번호는 6, 번호 직접 입력은 거절, 기록이 없을 때는 올해·내년 칸만.

**다음 해 칸 만들기** (`batch/AuditPartitionScheduler`, 작업 키 `audit-log-partition`, 자동화 탭 이름 "이벤트 로그 연도 칸 준비")
- 매일 00:20(서울) `@Scheduled`: 올해·내년 칸이 없으면 `CREATE TABLE IF NOT EXISTS audit_logs_yYYYY PARTITION OF audit_logs FOR VALUES FROM (…) TO (…)`. 연도는 int 로만 끼워 넣는다. 00:20 은 공휴일 동기화(00:10)와 연차 부여 기본 시각(01:00) 사이이고, 1월 1일 0시에는 그해 칸이 1년 전에 이미 만들어져 있어 빈틈이 없다. 결과 문구는 연도뿐("2027년 칸 만듦, 2026년 칸 있음").
- 서버 시작: `ApplicationRunner`, `@Order(1)` 로 다른 시작 작업보다 먼저. 없는 칸이 있을 때만 만들고 기록한다(재시작마다 이벤트 로그에 한 줄씩 쌓이지 않게). 실패해도 기동은 계속한다.
- 복원 직후: `RestoreService` 가 Flyway 뒤에 `AuditLogPartitions.ensureQuietly()` 를 부른다. 지난해에 만든 백업(V39 뒤)에는 올해 칸이 없을 수 있고, 그대로면 복원 기록부터 저장되지 않는다. 실패해도 복원은 성공으로 둔다.
- `JobRunRecorder` 로 기록하고 자동화 탭(`AutomationService`)에 올렸다. 복원 중에는 돌지 않는다: 예약 실행은 `MaintenanceSchedulingAspect` 가 건너뛰고(끝난 뒤 "건너뜀" 기록), 표 구조를 바꾸는 일이라 `JobRunRecorder.DATA_JOBS` 에 넣어 복원이 이 작업이 끝나기를 기다린다. `BackupSchedule.FIXED_JOBS` 에 00:20 을 넣어 연차 부여·자동 백업 시각 겹침 안내에도 나온다.
- ✅4 DEFAULT 칸은 두지 않는다. 칸이 없는 연도의 기록은 "no partition of relation found for row"(SQLSTATE 23514)로 저장되지 않고 서버 로그에 기록 실패가 찍힌다.
- 이벤트 로그 화면 라벨(`AuditLabels`)은 바꿀 필요가 없다. 자동 실행은 기존 "예약 작업 실행"(`job_run`/`jobs`) 줄로 남고 상세에 작업 이름이 들어간다.

**영향을 확인할 곳**
- 백업·복원: pg_dump/pg_restore 는 파티션 테이블을 그대로 다룬다(부모·칸·`ATTACH PARTITION`·identity 값, 로컬 PostgreSQL 16 으로 확인).
  - 2단계 이전 백업을 복원하면 Flyway 가 V39 를 돌려 바꾼다. `RestoreService` 는 `audit_logs` 를 직접 다루는 SQL 이 없다(감사 기록은 엔티티로 쓴다).
  - `RestoreService.verify` 의 체크섬 비교(`flyway_schema_history`)와 마스터 키 확인(`employees`)은 그대로다.
  - 앱이 켜지지 않을 때 서버에서 직접 복원한 경우는 앱이 시작하면서 칸을 만든다.
- 개인정보 키 교체·`PersonalDataEncryptionMigration`(V34): V34 는 V39 보다 먼저 평범한 표에서 돈다. 나중의 `UPDATE audit_logs … WHERE id = ?` 는 칸마다 PK 인덱스로 찾는다.
- 테스트(Docker 필요, 작성만): `audit/AuditLogPartitionMigrationTest`(칸 생성, 기존 행 이동·번호 유지, 새 번호 이어짐, 번호 직접 입력 거절, validate 통과, 칸 준비·칸 없는 연도 거절), `RestoreIntegrationTest.restoreCreatesMissingAuditLogPartitions`. Docker 없이: `AuditLogPartitionsTest`, `AuditPartitionSchedulerTest`, `AutomationServiceTest`, `RestoreServiceTest`.
- 위·변조 방지(수정·삭제 금지 트리거)는 이 설계에 넣지 않는다. 넣는다면 키 교체 UPDATE 가 지나갈 길이 필요하다.

### 나중에 가능해지는 것 (지금 하지 않음)

- 보관 기간을 정하면 오래된 연도 칸을 `DETACH` 해서 따로 보관하거나 지운다. 지금 결정은 영구 보관이다.
- 법 기준: 접속기록은 1년 이상 보관하고, 민감·고유식별정보를 처리하면 2년 이상이다.

## 정할 것

| ❓ | 질문 | 권장 |
|---|---|---|
| 1 | 한 번에 볼 수 있는 최대 기간 | ✅ **1년**(2026-11-23 결정). 너무 적다는 의견이 오면 늘린다 |
| 2 | 처음 값 | ✅ **최근 6개월**(2026-11-23 결정) |
| 3 | 2단계를 언제 할지 | ✅ **1단계 뒤 바로**(2026-11-23 사용자가 V39 를 허락, 브랜치 feat/audit-log-partition). 연 25만 건(≈250MB) 규모에서는 1단계만으로도 검색 비용이 기간만큼으로 줄어든다 |
| 4 | DEFAULT 칸 | ✅ **두지 않음**(2026-11-23 결정, 시작·매일 작업으로 내년 칸을 미리 만듦) |
| 5 | id 직접 입력 막기(`GENERATED ALWAYS`) | ✅ **`GENERATED ALWAYS AS IDENTITY`**(2026-11-23 결정, V39). 사람이 번호를 넣지 못하게 한다. 옮길 때만 `OVERRIDING SYSTEM VALUE` |
| 6 | 연도 고르기 | ✅ **둔다**(2026-11-23 결정, 1단계와 함께 구현). 기간 칸만으로도 오래된 기록을 볼 수 있지만, 연도를 고르면 한 칸(그해)만 정확히 읽고 날짜를 두 번 입력하지 않아도 된다 |

## 고칠 문서 (구현할 때)

- 개발자 문서 15장(로그와 기록): 조회 기간, 2단계 구조, 칸 만들기 작업
- 인사관리자 안내서: 이벤트 로그 기간 입력
- 기능 점검표: 기간 처음 값, 1년 넘는 기간 거절, 기간 안 검색
