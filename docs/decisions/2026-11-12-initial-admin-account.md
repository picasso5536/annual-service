# 처음 관리 계정: V1 에서 만들고, 첫 로그인 때 아이디·비밀번호를 함께 바꾼다 (2026-11-12)

- 작성: 2026-11-12
- 출처: 선임 지시(2026-11-11 피드백 "admin 하드코딩 제거 + 아이디 변경"), 리드 세션 작업 [A-2]
- 브랜치: `feat/initial-admin-account`

## 1. 정한 것

1. **처음 관리 계정은 마이그레이션 V1 이 만든다.**
   - `V1__baseline.sql` 끝에 평범한 INSERT 세 줄: 최상위 부서 "전체", 관리 전용 계정(`admin` / `admin1234!` 의 BCrypt 해시, 이름 "시스템관리자", 입사일 = 설치한 날, `system_account`·`password_change_required` TRUE), 권한 `SYSTEM_ADMIN`.
   - 이미 적용된 V1 을 고친 것은 예외다(선임 지시, 아직 운영 DB 없음). V37 은 만들지 않았다.
   - 앱이 켜질 때 계정과 "본사"를 만들던 `CoreDataInitializer` 와 설정 `app.admin.initial-password`(로컬에서 비밀번호 변경 강제를 끄던 값)는 지웠다. 정책·휴가 종류·경조사 규정·공휴일 시드(`LeaveDataInitializer`)는 그대로다.
2. **"아이디를 바꿔야 함"은 DB 칸이 아니다.** 관리 전용 계정(`system_account`)이면서 아이디가 아직 `admin`(대소문자·앞뒤 공백 무시)인 상태를 말한다(`Employee.isLoginIdChangeRequired`).
3. **그 상태에서는 다른 API 를 쓸 수 없다.** `AccountStateFilter` 가 로그인·CSRF·내 정보·로그아웃(일반·자동)·라이선스 상태·`POST /api/auth/initial-account` 말고는 403 `INITIAL_ACCOUNT_CHANGE_REQUIRED`("처음 관리 계정의 아이디와 비밀번호를 바꾼 뒤 이용할 수 있습니다.")로 막는다. 일반 비밀번호 변경(`PATCH /api/employees/me/password`)도 막힌다.
4. **바꾸는 API**: `POST /api/auth/initial-account` (`SYSTEM_ADMIN` 만, 본문 `currentPassword`, `newLoginId`, `newPassword`).
   - 새 아이디: 앞뒤 공백을 지워 저장, 비어 있으면 안 됨, 255자까지, 줄바꿈 등 제어 문자 금지(`@SingleLine`), `admin` 금지(대소문자·공백 무시), `@` 금지("아이디에는 @ 를 쓸 수 없습니다.", 3장 결정), 다른 사용자가 쓰는 아이디와 겹치면 안 됨(`findByEmail`, email_hash).
   - 새 비밀번호: 일반 규칙(`PasswordPolicy`, 바꾸지 않음) + 지금 비밀번호와 달라야 함. 아이디 포함 검사는 새 아이디로 한다.
   - 지금 비밀번호 확인과 시도 제한(5번 틀리면 10분)은 내 비밀번호 변경과 같은 코드(`EmployeeService.verifyCurrentPassword`).
   - 저장: 아이디(`email`·`email_hash`)·비밀번호를 바꾸고 `password_change_required` 를 끈다. 쓰지 않은 비밀번호 재설정 링크는 지운다.
   - BCrypt 는 트랜잭션 밖에서, 저장만 짧은 `TransactionTemplate` 안에서 한다(보안 점검 M1·M2 와 같은 이유). 저장은 그 사이 비밀번호가 바뀌지 않았을 때만 한다(`changeOwnPassword`).
   - 끝나면 그 계정의 모든 세션을 끝낸다(`SessionTerminator.terminateAll`). 화면은 로그인으로 간다.
   - 감사 기록: `/api/auth/**` 는 `AuditAspect` 가 건너뛰므로 서비스가 직접 남긴다. 성공은 "처음 관리 계정 아이디·비밀번호 변경: 아이디 admin → 새아이디 · 모든 기기 로그아웃", 실패는 이유만(새 아이디는 남기지 않음). 비밀번호는 어디에도 남기지 않는다. 라벨 `initial_account` = "처음 관리 계정 변경".
5. **한 번 바꾼 뒤에는 이 API 를 쓸 수 없다**(403). 사용자 관리에서 관리 전용 계정의 아이디를 바꿀 수 없다는 기존 규칙(`EmployeeService.update`)도 그대로다.
6. **화면**: 강제 비밀번호 변경 창의 제목·안내 문구·동작은 그대로 두고, 이 상태일 때만 "새 아이디" 칸을 더한다. 바꾸면 로그인 화면으로 가서 "아이디와 비밀번호를 변경했습니다. 새 아이디로 다시 로그인하세요."를 보여 준다. 로그인 화면이 기억한 아이디가 `admin` 이면 새 아이디로 바꿔 둔다.
7. **`admin` 이라는 글자를 코드에서 판단에 쓰지 않는다.** 관리 전용 계정 판단(라이선스 인원, 퇴사·권한 변경 막기, 엑셀 제외)은 이미 `system_account` 로 한다. 남은 `admin` 은 "처음 아이디" 상수(`Employee.INITIAL_SYSTEM_LOGIN_ID`, 프론트 `passwordSchema.ts`) 하나다.
8. **바뀐 규칙(2026-11-23 UI 테스트 피드백, 사용자 결정)**: 새 아이디와 새 비밀번호 모두 `admin` 이 **들어가면**(대소문자 무시, 예 `sysAdmin`, `admin2`, `Admin5678!`) 거절한다("아이디에는 admin 을 넣을 수 없습니다. 다른 아이디를 입력하세요." / "비밀번호에는 admin 을 넣을 수 없습니다. 다른 비밀번호를 입력하세요."). 비밀번호 쪽은 이 변경에만 있는 규칙이라 `PasswordPolicy`·`passwordSchema.ts` 공통 규칙은 그대로다(`InitialAccountService.requireNoInitialIdInPassword`, 화면 `initialPasswordProblem`·체크리스트 한 줄). 확인 창 문구는 "변경하면 로그아웃됩니다. 새 아이디와 새 비밀번호로 다시 로그인하세요."(새 아이디를 보여 주지 않음). 이벤트 로그 동작 이름은 "초기 계정 설정"이고, 상세는 "초기 계정 설정: 아이디 admin → sy*** · 모든 기기 로그아웃"처럼 새 아이디를 앞 두 글자 + `***` 로 가린다. 실패 상세("초기 계정 설정 실패 · 이유")에는 새 아이디를 넣지 않는다. 위 4번의 문구·라벨은 이 줄로 바뀌었다.

## 2. 확인한 것

- **V1 의 줄이 V36 까지 올바르게 바뀌는지**: 마이그레이션 파일을 읽어 대조했다(V11 `employee_roles` → `employees.role`, V20 최상위 부서가 있으면 "본사"를 만들지 않고 `employee_department_roles` 로, V33·V34 암호화와 `email_hash`, V35 입사일 암호화, V36 표 이름). V1 이 쓰는 칸 이름(`email`, `hire_date`, `employee_roles`)은 V1 당시 이름 그대로이고, 뒤 마이그레이션이 바꾸는 칸은 V11·V20(`role`), V33(형식), V35(형식), V36(표 이름)뿐이다.
- 확인 테스트: `InitialAdminBaselineSqlTest`(Docker 없음, V1 의 해시가 `admin1234!` 와 맞고 강도 10), `InitialAdminAccountMigrationTest`(Docker 필요, V36 까지 올린 뒤 암호문·email_hash·권한 줄·`findByEmail(" ADMIN ")`). 두 번째는 작성만 하고 돌리지 않았다.
- V1 시드와 겹치는 기존 통합 테스트 4개(`SingleRoleMigrationTest`, `DepartmentRoleMigrationTest`, `MailCcRepositoryIntegrationTest`, `PersonalDataEncryptionMigrationIntegrationTest`)는 마이그레이션 뒤 시드를 지우도록 고쳤다(`common/InitialAccountSeed`). 이것도 돌리지 않았다.
- 아이디 사본: 다른 표에 아이디(이메일) 사본이 있는지 찾았다.
  - `audit_logs.actor_name` 은 이름이다(로그인 실패 줄의 "이름 (아이디)"는 지난 기록이라 바꾸지 않는다).
  - `spring_session.principal_name` 은 직원 id 이고, 바꾸면 세션을 모두 지운다.
  - `promotion_notices.email` 은 보낸 기록이고, `@` 가 없는 `admin` 에게는 보낸 적이 없다.
  - `password_reset_tokens` 는 직원 id 로 묶이며, 쓰지 않은 것은 지운다.

## 3. 열린 항목

- **결정(2026-11-12, 사용자): 새 아이디에 `@` 를 쓸 수 없다(②).**
  - 문제: 메일 발송 코드는 `@` 가 있으면 메일 주소로 본다(`Employee.hasMailAddress`). 새 아이디가 메일 주소 모양이면 엑셀 비밀번호 메일, 공지·휴가 메일, 비밀번호 찾기 링크가 그 주소로 간다.
  - 검토한 선택지: ① 그대로 받게 둔다 ② 새 아이디에 `@` 를 막는다 ③ 관리 전용 계정은 메일을 늘 받지 않게 한다. ③ 은 기존 동작(`AnnouncementMessengerTest`: 관리 전용 계정도 주소가 있으면 공지 메일을 받는다)을 바꾼다.
  - 결과: 서버(`InitialAccountService.checkedLoginId`, 400 `INVALID_INPUT` "아이디에는 @ 를 쓸 수 없습니다.")와 화면(`passwordSchema.ts` `loginIdProblem`)이 같이 막는다. 관리 전용 계정은 늘 주소가 없고, 메일 발송 코드는 바꾸지 않았다.
- **결정: 이 변경 전에 만든 백업은 복원할 수 없고, 복원 전 확인에서 거절한다(2026-11-12).** 복원은 스키마를 다시 만든 뒤 Flyway migrate 를 돌리는데, 백업 안의 V1 체크섬이 지금 V1 과 달라 확인(`validate-on-migrate`, 기본 켜짐)에서 멈춘다. 그대로 두면 덤프를 넣은 뒤에 실패해 DB 는 옛 데이터로 바뀐 채 "복원에 실패했습니다"만 나간다(Fable 점검 M7).
  - 사용자 결정: 옛 백업은 복원 불가로 둔다(`repair` 로 체크섬을 맞춰 주지 않는다).
  - 구현(`fix/review-1112-m3-m7`): `RestoreService` 의 복원 전 확인(파일 체크섬·`pg_restore --list`·DB 버전 확인 다음)이 백업 안의 `flyway_schema_history` 체크섬(`pg_restore --data-only --table=flyway_schema_history -f -`)을 지금 jar 의 마이그레이션 파일 체크섬(Flyway `MigrationInfo.getResolvedChecksum`)과 맞춰 본다. V1 이 다르면 "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다(DB 기준 구조가 바뀜). DB 는 그대로입니다." 로 거절한다(`BACKUP_INVALID_FILE`, 400). 점검 모드·복원 전 백업·덤프 적용은 하지 않는다. 확인 창(`GET /api/backups/{파일}/check`)에도 같은 문구가 보인다.
  - V1 이 아닌 버전이 다르면 "이 앱과 DB 구조 기록(마이그레이션 V…)이 달라 복원할 수 없습니다" 로 거절한다. 체크섬이 없는 줄(Baseline·자바 마이그레이션 V34·V35)과 이 앱에 없는 버전은 맞춰 보지 않는다.
  - 서버에서 psql 로 직접 복원하는 절차(DEPLOY.md 13장)는 이 확인을 거치지 않는다. 옛 백업을 넣으면 앱이 켜지지 않으므로 문서에 적었다.
- ❓ **V20 의 "본사" 문장.** V20 은 최상위 부서가 없을 때 "본사"를 만드는 줄과 "CoreDataInitializer 와 같은 이름" 주석을 갖고 있다. V1 이 "전체"를 먼저 만들므로 새 설치에서는 실행되지 않는다. 고치면 V20 체크섬도 바뀌어 그대로 두었다.
- ❓ **기능 체크리스트.** `docs/testing/functional-test-checklist.md` 는 사용자 파일이라 고치지 않았다. 넣을 만한 항목:
  - 새 DB 에서 `admin` / `admin1234!` 로 로그인하면 "새 아이디" 칸이 있는 변경 창이 뜨고, 다른 메뉴·API 는 막힌다
  - 새 아이디에 `Admin`, ` admin `, 이미 있는 직원 아이디, `@` 가 들어간 아이디를 넣으면 거부된다
  - 지금 비밀번호와 같은 새 비밀번호, 새 아이디가 들어간 비밀번호는 거부된다
  - 바꾸면 로그인 화면으로 가고, 다른 브라우저의 로그인도 끝나 있다. 새 아이디로만 로그인된다
  - 로그인 화면에 기억된 아이디가 새 아이디로 바뀌어 있다
  - 이벤트 로그에 "처음 관리 계정 변경" 줄이 아이디 변경 내용과 함께 남고, 비밀번호는 없다
