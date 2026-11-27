# DB 마이그레이션(Flyway)

마지막 정리: 2026-11-23

이 폴더의 `V{n}__*.sql` 을 Flyway 가 번호 순서로 적용한다(`spring.flyway.locations: classpath:db/migration`). 적용한 파일은 고치지 않고, 바꿀 것은 다음 번호의 새 파일로 넣는다.

## 이 폴더에 없는 번호: V34, V35 (자바 마이그레이션)

V34·V35 는 개인정보 암호화 키(`app.crypto.key`)가 있어야 해서 SQL 이 아니라 자바 클래스다. 이 폴더에는 파일이 없다.

- V34 `com.company.leave.common.crypto.PersonalDataEncryptionMigration`
  (`backend/src/main/java/com/company/leave/common/crypto/PersonalDataEncryptionMigration.java`)
  - V33 이 넓힌 개인정보 칸의 기존 평문을 AES-256-GCM 암호문으로 바꾸고 `employees.email_hash`(대소문자·앞뒤 공백 무시 HMAC)를 채운다.
- V35 `com.company.leave.common.crypto.EmployeeDateEncryptionMigration`
  (`backend/src/main/java/com/company/leave/common/crypto/EmployeeDateEncryptionMigration.java`)
  - 입사일·퇴사일(`hire_date`, `resigned_date`)을 TEXT 로 바꾸고 암호문으로 채운다.
- 등록 방법
  - 앱: 둘 다 `@Component` 인 `org.flywaydb.core.api.migration.JavaMigration` 빈이라 Spring Boot 의 Flyway 자동 설정이 이 폴더의 SQL 과 함께 번호 순서로 실행한다.
  - 테스트: Testcontainers 테스트는 `backend/src/test/java/com/company/leave/common/crypto/TestCrypto.flyway(...)` 가 같은 두 클래스를 넣은 Flyway 를 만든다. 이 폴더의 SQL 만으로 Flyway 를 돌리면 V34·V35 가 빠진다.
- 기준: `docs/decisions/2026-10-29-personal-data-encryption.md`

## V1 을 고친 예외(2026-11-12)

"적용한 마이그레이션은 고치지 않는다"의 예외가 한 번 있다.

- 무엇을: `V1__baseline.sql` 끝에 처음 관리 계정과 최상위 부서를 넣는 INSERT 세 줄을 더했다.
  - 최상위 부서 "전체"(`parent_id` NULL)
  - 관리 전용 계정: 아이디 `admin`, 비밀번호 `admin1234!` 의 BCrypt 해시(강도 10, 고정값), 이름 "시스템관리자", 입사일은 설치한 날(`CURRENT_DATE`), `system_account`·`password_change_required` TRUE
  - 권한 `SYSTEM_ADMIN`(`employee_roles` 한 줄)
- 왜: 선임 지시(2026-11-12). 예전에는 앱의 `CoreDataInitializer` 가 켜질 때 만들었다(비밀번호는 설정 `app.admin.initial-password`). 아직 운영 DB 가 없어(2026-10-06 V1 로 합칠 때와 같은 이유) 새 번호 대신 V1 에 넣었다. 그 클래스와 설정은 지웠다.
- 뒤의 마이그레이션이 이 줄을 지금 모양으로 바꾼다. 그래서 V1 은 V1 당시의 칸 이름(`email`, `hire_date` DATE, `employee_roles`)을 쓴다.
  - V11: `employee_roles` 의 가장 높은 권한을 `employees.role` 로 옮기고 표를 지운다 → `role = SYSTEM_ADMIN`
  - V20: 최상위 부서가 이미 있으니 "본사"를 만들지 않고, 인사관리자·시스템 관리자를 최상위 부서("전체")의 `employee_department_roles` 줄로 옮긴 뒤 `employees.role` 을 지운다
  - V33·V34: `email`·`name` 을 암호문으로 바꾸고 `email_hash` 를 채운다(평문 `admin` 의 해시라 로그인할 때 그대로 찾힌다)
  - V35: `hire_date` 를 암호문으로 바꾼다
  - V36: 표 이름만 `role_assignments` 로 바뀐다
  - 확인 테스트: `employee/InitialAdminAccountMigrationTest`(Docker 필요), `employee/InitialAdminBaselineSqlTest`(해시가 `admin1234!` 와 맞는지, Docker 없음)
- 결과: V1 의 체크섬이 바뀌었다. 그 전에 V1 을 적용한 DB(개발 DB, testenv, 다른 작업 폴더의 DB)와 그 DB 의 백업은 앱이 켜지거나 복원할 때 Flyway 확인에서 멈춘다. DB 를 새로 만들어야 한다.
- 다시 하지 않는다. 새 변경은 다음 번호의 새 파일로 넣는다(V37 은 쓰지 않는 옛 칸 삭제, V38 은 휴직 표, V39 는 이벤트 로그 연도별 파티셔닝, V40 은 휴가 직접 등록 표시 칸). 다음 번호는 `V41` 이다.
- 기준: `docs/decisions/2026-11-12-initial-admin-account.md`

## V39: 이벤트 로그 연도별 파티셔닝(2026-11-23)

- `audit_logs` 를 한국 시간 연도별 칸(`audit_logs_y2026` 등)으로 나눈 파티션 부모 테이블로 다시 만든다. 기본키 `(id, created_at)`, `id` 는 `GENERATED ALWAYS AS IDENTITY`(번호를 넣는 INSERT 는 거절된다), DEFAULT 칸 없음.
- V39 다음 해의 칸은 마이그레이션이 아니라 앱이 만든다: 서버 시작·매일 00:20·복원 직후 올해·내년 칸(`audit/AuditLogPartitions`, `batch/AuditPartitionScheduler`). 칸 이름·경계 꼴은 V39 와 같다.
- 기준: `docs/decisions/2026-11-23-audit-log-period-and-partitioning.md` 2단계. 확인 테스트: `audit/AuditLogPartitionMigrationTest`(Docker 필요)
