# 개발자 문서 — 전체 구조

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 0. 전체 그림

**구성 = 서버 한 대에서 Caddy·앱·DB 컨테이너가 도는 사내망 전용 웹 앱이다.**

| 층 | 기술 |
|---|---|
| 화면 | React 18 + TypeScript + Vite, TanStack Query(서버 데이터), zustand(로그인 사용자) |
| 앱 | Spring Boot 4.1 / Java 21, Spring Security + Spring Session JDBC, JPA + QueryDSL, Flyway |
| DB | PostgreSQL 16 |
| 앞단 | Caddy 2.8(HTTPS 종단, 요청 본문 10MB 제한, 압축) |

- **배포 형태**(`docker-compose.prod.yml`, 절차는 `docs/operations/DEPLOY.md`):
  - 브라우저 → Caddy(80/443) → 앱(`backend:8080`, 도커 내부망에만 열림) → PostgreSQL.
  - 화면은 빌드해서 앱 jar 안에 넣는다(`bootJar` 가 `npm run build` 를 부른다). 화면용 웹 서버를 따로 띄우지 않는다.
  - 백업 파일은 서버 폴더(`/var/backups/annual-leave`)를 앱 컨테이너에 붙여 쓴다(8장).
  - 서버는 한 대로 가정한다. 이 가정에 기대는 곳은 18장에 모았다.
- **요청 한 건의 흐름**:
  1. 앞단 필터: 인코딩한 경로 거절(1장), 요청 크기(4-1장), 라이선스(14장), 점검 모드(8장), 세션·CSRF·역할 재확인(1장).
  2. 컨트롤러: `@PreAuthorize` 로 역할을 검사한다. 응답은 늘 `ApiResponse {success, data, error}` 다. 실패는 `BusinessException(ErrorCode)` 로 던지고, `GlobalExceptionHandler` 가 상태 코드와 사용자용 한국어 문구로 바꾼다. 화면은 이 문구를 그대로 보여 준다.
  3. 처리 뒤: 이벤트 로그(13장), 실시간 신호(6장), 커밋 뒤 메일(12장).
- **백엔드 패키지**(`backend/src/main/java/com/company/leave/`):

  | 패키지 | 맡은 일 | 장 |
  |---|---|---|
  | `auth`, `security` | 로그인·세션·비밀번호, CSRF·계정 상태 확인, 권한 검사 | 1~5, 19-1 |
  | `leave` | 신청·결재·잔액. 중심은 `LeaveRequestService`(검증은 `plan` 한 곳), 부여는 `LeaveGrantService`, 일수·기간 계산은 `leave/accrual` | 10~11-8 |
  | `policy` | 연차 정책(한 행), 경조사 규정, 연차 사용 금지 기간 | 10, 11-8 |
  | `department`(하위 `department/team`), `employee` | 부서 트리·팀장 지정, 팀 메뉴(팀원 현황·자동 승인 설정, 부서를 팀장 시점에서 다룸), 직원 | 11-3, 17 |
  | `calendar` | 일정, 공휴일 동기화 | 9 |
  | `notification`, `mail` | 화면 알림, 커밋 뒤 메일 | 12 |
  | `realtime` | SSE 신호 | 6 |
  | `audit` | 이벤트 로그 | 13 |
  | `batch`, `backup` | 예약 작업·실행 기록, 백업·복원·점검 모드 | 7, 8 |
  | `license` | 라이선스 검사 | 14 |
- **화면**(`frontend/src/`): `api/`(도메인별 axios, CSRF·401·503 처리), `features/<도메인>/`(화면), `lib/`(실시간 갱신·입력 보호·자동 로그아웃 같은 공통 훅), `types/index.ts`(백엔드 DTO 와 같은 모양, 함께 고친다).

## 0-1. API 응답과 오류 규약

**API 응답 = 모든 엔드포인트가 같은 봉투 `{success, data, error}` 로 답하고, 실패는 `ErrorCode` 하나가 HTTP 상태·코드 이름·기본 문구를 함께 정하는 방식이다.**

- **봉투**(`common/dto/ApiResponse`): 성공 `{"success":true,"data":…}`, 실패 `{"success":false,"error":{"code":"LEAVE_BLACKOUT","message":"…","details":…}}`. `null` 칸은 빼고 보낸다. 화면의 `unwrap()` 이 `data` 만 꺼내고, 오류는 `extractErrorMessage`(문구)·`extractErrorCode`(코드)로 읽는다.
- **실패를 던지는 법**: 서비스가 `BusinessException(ErrorCode, 문구?)` 를 던진다. 문구를 주지 않으면 `ErrorCode` 의 기본 문구다. 화면은 `error.message` 를 그대로 보여 주므로 문구는 사용자에게 보이는 한국어 문장이어야 한다. `ErrorCode` 는 60개쯤이고 `common/exception/ErrorCode` 가 상태를 정한다(400 입력·규칙 위반, 401 로그인, 403 권한, 404 없음, 409 상태 충돌·잔액 부족·겹침·금지 기간, 413 크기, 429 로그인 제한, 502 공휴일 API, 503 점검).
- **`GlobalExceptionHandler` 가 바꾸는 예외**:
  - `BusinessException` → 그 코드의 상태와 문구.
  - `@Valid` 실패(`MethodArgumentNotValidException`) → 400 `INVALID_INPUT`, `details` 에 칸 이름 → 문구.
  - 그 밖의 요청 형식 오류(JSON 깨짐, 타입 불일치, 필수 값·헤더 누락, 깨진 업로드, `@Min` 같은 제약) → 400 `INVALID_INPUT` "요청 값이 올바르지 않습니다…"(BUG-M7: 예전에는 500).
  - `OptimisticLockingFailureException`(`@Version` 충돌) → 409 `CONFLICT`. 휴가 신청이면 "이미 처리된 신청입니다. 목록을 새로고침해 주세요.", 그 밖은 "다른 요청과 동시에 처리되어 충돌했습니다…".
  - `DataIntegrityViolationException`(DB 제약) → 409 `CONFLICT`, 원인은 서버 로그만.
  - `AccessDeniedException`(`@PreAuthorize`) → 403 `FORBIDDEN`. 로그인 전은 `RestAuthEntryPoints` 가 401 `UNAUTHORIZED`.
  - 본문 1MB 초과 → 413 `REQUEST_TOO_LARGE`, 업로드 초과 → 413 `INVALID_INPUT`(4-1장). 없는 주소 404, 방식 405, 형식 406·415.
  - 브라우저가 먼저 끊은 요청(`AsyncRequestNotUsableException`, SSE 탭 닫기)은 오류로 남기지 않는다.
  - 나머지 → 500 `INTERNAL_ERROR` "서버 내부 오류가 발생했습니다." 원문은 로그에만(SEC-L23 과 같은 기준).
- **화면 쪽 공통 처리**(`api/client.ts`): 401 `UNAUTHORIZED` 는 세션이 끝난 것으로 보고 로그인으로(돌아올 주소를 `?from=` 에, 같은 사이트 경로만), 403 `FORBIDDEN` 은 권한이 바뀐 것으로 보고 내 정보를 다시 받으며, 503 `MAINTENANCE` 는 점검 안내 전체 화면이다. 로그인 실패 401(`INVALID_CREDENTIALS`)은 입력 오류라 보내지 않는다.
- **새 오류를 만들 때**: `ErrorCode` 에 상태와 기본 문구를 넣고, 화면이 코드로 분기해야 하면 `extractErrorCode` 로 읽는다(예: `LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED` → 확인 창).

관련 코드: `common/dto/ApiResponse`, `common/exception/ErrorCode`, `common/exception/BusinessException`, `common/exception/GlobalExceptionHandler`, `security/RestAuthEntryPoints`, `frontend/src/api/client.ts`

## 0-2. 기동 순서

**기동 = Flyway 로 DB 를 맞춘 뒤 기본 데이터 → 공휴일 → 본인 결재 정리 순서로 `ApplicationRunner` 가 돌고, 그다음 "준비됨" 이벤트에서 예약 작업을 등록하는 방식이다.**

| 순서 | 무엇 | 하는 일 |
|---|---|---|
| 1 | Flyway | `db/migration` 의 새 `V{n}` 적용(15장). 실패하면 앱이 뜨지 않는다 |
| 2 | JPA `ddl-auto: validate` | 엔티티와 표가 다르면 앱이 뜨지 않는다 |
| 3 | `LicenseService` `@PostConstruct` | 라이선스 검증. 무효여도 뜨되 API 를 막는다(14장) |
| 4 | `RealtimeHub`(`SmartLifecycle`) | SSE 허브 시작. 끌 때는 가장 먼저 연결을 닫는다(6장) |
| 5 | `CoreDataInitializer` `@Order(1)` | 직원이 없으면 최상위 부서 "본사"와 관리 전용 계정 `admin` 을 만든다. 운영(초기 비밀번호 미설정)은 첫 로그인 때 변경 강제, 로컬은 `app.admin.initial-password` 로 강제 없음 |
| 6 | `LeaveDataInitializer` `@Order(2)` | 정책 한 행 보장. 휴가 종류가 없을 때만(첫 설치) 기본 종류 7개(11-9장)와 경조사·공가 규정 6개를 넣는다. 공휴일 API 키가 없고 공휴일이 없으면 2026년 공휴일을 코드 값으로 넣는다 |
| 7 | `HolidayStartupSync` `@Order(3)` | 올해 공휴일이 없으면 API 로 한 번 받는다(9장). 실패해도 계속 |
| 8 | `OwnApprovalStartup` `@Order(4)` | 본인 결재 규칙 전에 남은 본인 결재 대기·취소 요청을 건마다 처리(11-3장) |
| 9 | `ApplicationReadyEvent` | `LeaveAccrualScheduler`·`AutoBackupScheduler` 가 정책·설정값 시각으로 예약 작업을 등록, `JobRunRecorder` 가 기동 전에 시작한 "실행 중" 기록을 "중단됨"으로 바꾼다(7장) |
| 10 | 고정 `@Scheduled` | 공휴일 00:10, 촉진 09:00 은 cron 시각에 처음 돈다 |

- **시간대**: `main` 이 기본 시간대를 Asia/Seoul 로 고정한 뒤 Spring 을 띄운다(10장).
- **재시작해도 되살리지 않는 것**: 관리자가 지운 휴가 종류·규정(첫 설치 때만 넣는다), 장기근속 포상 규칙(기본값 없음).
- **복원 뒤**: 복원은 재시작 없이 7장의 "복원 끝" 이벤트로 예약 작업 재등록·"실행 중" 정리·연차 재계산을 다시 한다(8장).
- 테스트: `HolidayStartupSyncTest`, `OwnApprovalStartup` 은 `LeaveRequestServiceAutoApprovalTest`

관련 코드: `config/init/CoreDataInitializer`, `config/init/LeaveDataInitializer`, `calendar/holiday/HolidayStartupSync`, `leave/OwnApprovalStartup`, `batch/JobRunRecorder`, `LeaveManagementApplication`

## 18. 서버를 늘릴 때 바꿀 것 (서버 한 대 전제)

**배포 = 앱 서버 한 대를 전제로 한 방식이다.** 아래는 서버 메모리에 상태를 두어서, 앱 서버를 두 대 이상으로 늘리면 서버마다 따로 놀게 되는 곳이다. 지금 규모(약 50명)에서는 바꿀 필요가 없다.

| 무엇 | 메모리에 있는 것 | 두 대가 되면 | 바꿀 방법 | 장 |
|---|---|---|---|---|
| 로그인 시도 제한 | IP별 틀린 횟수(`LoginAttemptService`) | 서버마다 5번씩 틀려 볼 수 있다 | DB 표 또는 Redis 같은 공유 저장소 | 4 |
| 비밀번호 찾기 횟수 | 이메일·IP별 요청 시각(`ResetRequestLimiter`) | 서버마다 3회·20회 | 공유 저장소 | 5 |
| 현재 비밀번호 확인 제한 | 직원별 틀린 횟수(`EmployeeService`) | 서버마다 5번씩 | 공유 저장소 | 5 |
| 실시간 신호 | SSE 연결 목록(`RealtimeHub`) | 다른 서버에 붙은 화면에 신호가 가지 않는다. 직원당 10개도 서버마다 센다 | PostgreSQL `LISTEN/NOTIFY` 나 메시지 브로커로 서버 사이에 신호 전달 | 6 |
| 점검 모드·처리 중 요청 수 | `MaintenanceMode` 의 표시와 숫자 | 복원하는 서버만 점검 중이고, 다른 서버는 계속 요청을 받아 복원 중인 DB 에 쓴다 | 점검 상태를 DB 에 두거나 복원 전에 다른 서버를 내린다 | 8 |
| 연차 데이터 작업 "실행 중" 숫자 | `MaintenanceMode` | 다른 서버의 작업을 기다리지 않고 복원한다 | DB advisory lock | 7 |
| 연차 부여 한 번에 하나 | `LeaveGrantService` 의 `ReentrantLock` | 두 서버의 부여가 같은 잔액 행을 함께 고친다 | DB advisory lock | 7 |
| 공휴일 동기화 한 번에 하나 | `HolidaySyncService` 의 `ReentrantLock` | 같은 날짜를 함께 넣다 충돌한다 | DB advisory lock | 9 |
| 백업·복원 실행 중 표시 | `BackupService`·`RestoreService` 의 실행 중 표시 | 두 서버에서 동시에 백업·복원할 수 있다 | DB advisory lock | 8 |
| 예약 작업 | 서버마다 스케줄러가 돈다 | 같은 작업이 서버 수만큼 돈다(메일도 두 번) | 한 서버에서만 돌게(ShedLock 같은 DB 잠금) | 7 |
| 백업 파일 | 서버 폴더 `/var/backups/annual-leave` | 서버마다 다른 파일 목록 | 공유 저장소 | 8 |

이미 서버 여러 대에서도 맞는 것: 로그인 세션(Spring Session JDBC, DB), 휴가 신청·승인 직원 잠금과 부서 구조 잠금(PostgreSQL advisory lock), 잔액·신청 버전 번호(`@Version`).

---
