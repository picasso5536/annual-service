# 2026-11-20 전체 재점검: 취약점·업무 규칙 허점·배포 설정, 문서와 코드 대조

- 기준 코드: `SystemReview` `939966fb` (로컬 `main` `7c825f19` 이후 커밋 56개 포함: 휴직 기능 `absence/`·`V38`, 팀 최소 보류 인원, 화면 변경). 2026-11-19 점검 수정 병합(`7c825f19`) 뒤 처음 하는 재점검이다.
- 범위: 백엔드 `backend/src/main`(Java 284개, 마이그레이션 V1~V38), 프론트엔드 `frontend/src`(ts/tsx 149개)와 `vite.config.ts`·`Caddyfile`, Dockerfile 2개, compose 3개(운영·개발·testenv), 설치 스크립트(`install.sh`·`setup.sh`·`install-common.sh`·`scripts/package-deploy.ps1`·`testenv/setup.ps1`), 운영·보안·정책 문서. 뺀 것: `_notUse/`, `docs/user/` 안내서, 결정 기록의 과거 내용, `developer-reference.html` 깊은 대조(문서 세션 담당).
- 방법: 영역별 Opus 5.5 에이전트 7개(① 로그인·세션·필터 ② 권한 범위·IDOR ③ 휴직·휴가 업무 규칙 ④ 개인정보·비밀값 ⑤ 입력·파일·백업 ⑥ 프론트·배포 ⑦ 문서 대조)가 코드를 읽어 후보를 올리고, lead 세션이 M 3건과 L1~L4·L6~L10 의 코드 줄을 직접 열어 다시 확인했다. 두 영역에서 같은 뿌리로 올라온 것은 하나로 합쳤다. 실행(앱·테스트·Docker·서버 요청·PoC)은 하지 않았다. 도구는 `npm audit` 과 `gradlew :backend:dependencies` 만 돌렸다(5장).
- 앞 점검(10-08 SonarQube, 10-13·10-14·10-28 보안, 11-03 ZAP, 11-10·11-19 Fable)에 이미 있는 항목과 사용자가 결정한 항목은 새로 올리지 않고 7장에 모았다.
- 표시: **확인** = 코드 줄을 읽어 입력 → 처리 → 출력 흐름이 맞음을 확인, **가능성** = 코드상 그렇게 읽히지만 실행해 보지 않아 단정하지 않음. 심각도 H/M/L 은 이 문서 안의 번호다.

## 1. 요약

| 구분 | 높음 | 중간 | 낮음 | 참고 |
|---|---|---|---|---|
| 코드·설정·배포 | 0 | 3 | 10 | 6 |
| 의존성(npm audit) | — | — | — | 6건 모두 실제 영향 낮음·없음(5장) |

- 권한 범위(IDOR): 컨트롤러 27개·매핑 149개를 모두 대조했고, 경로·쿼리·본문의 id 로 남의 데이터를 읽거나 바꾸는 길은 없었다(부록 A).
- 개인정보가 권한 없는 사람에게 읽히거나 암호화가 깨지는 경로, SQL·명령 주입, XSS 는 없었다.
- 새 항목의 대부분은 **휴직 기능**(11-17~11-19 추가, 앞 점검 이후 코드)과 **설치 묶음·문서 명령**에서 나왔다.
- 문서: 따라 하면 틀리는 곳 2, 값·조건이 다른 곳 5, 빠졌거나 낡은 곳 9(8장).

## 2. 중간(M)

### M1. 부서 자동 승인·본인 결재로 "출근 인정" 휴직이 결재 없이 확정된다: 연차 차감 없이 쉬고, 오늘 시작한 승인 휴가를 결재 없이 되돌린다 (확인)

- CWE-841(업무 흐름 강제 미흡), CWE-840
- 위치: `absence/LeaveOfAbsenceService.java:174-180`(신청 즉시 자동 승인), `:434-439`(확정 → 겹치는 휴가 처리), `leave/LeaveRequestService.java:1359-1365`(오늘 시작한 승인 휴가는 취소 쪽), `:1395-1405`(취소·환원), 비교 `:1054-1055`(본인은 시작한 휴가를 취소할 수 없음), `leave/ApprovalRouting.java:172-178`(본인 결재 대상은 알림 받는 사람 없음), `db/migration/V38__leave_of_absence.sql:37,39`(기본 종류)
- 상황: 휴직은 부서의 "신청 자동 승인" 스위치와 본인 결재(최상위 부서 팀장·인사관리자)를 휴가와 똑같이 따른다(휴직 결정 3). 기본 종류 중 "업무상 재해 휴직"은 출근 인정·최대 기간 없음·사유 선택, "육아휴직"은 출근 인정·18개월·사유 선택이다. 출근 인정 종류는 연차 재계산을 하지 않는다(`AbsenceAccrualEffects.java:95`). 확정되면 겹치는 승인 휴가 중 시작일이 오늘 이후(오늘 포함)인 것은 신청 건 통째로 강제 취소되고 연차가 돌아온다.

  ```java
  // LeaveOfAbsenceService.java:174-179
  AutoApproval auto = routing.autoApprovalOf(employee);
  if (auto.requests()) {
      absence.approve(auto.approver(), clock.instant(), true);
      ...
      onConfirmedRangeChanged(absence, null, auto.approver());
  // LeaveRequestService.java:1361-1365
  } else if (r.getStartDate().isBefore(today)) { kept.add(r); }
  else { cancel.add(r); }   // 오늘 시작한 승인 휴가도 취소·환원
  ```
- 흐름: `POST /api/absences {typeId: 업무상 재해 휴직, startDate: 오늘, endDate: 오늘}` → `autoApprovalOf` 가 requests=true → 승인 → `resolveAbsenceConflicts` 가 오늘 시작한 여러 날짜의 승인 연차를 `restoreAndClearCalendar` 뒤 `forceCancel` → 휴직 1일 확정, 연차 전부 환원, 다음 연차 변화 없음.
- 문제(시나리오, 설명만): "신청 자동 승인은 켜고 취소 자동 승인은 끈" 부서의 사원이 오늘 시작한 5일짜리 연차를 쓰는 아침에 하루짜리 업무상 재해 휴직을 신청하면, 원래는 시작했으므로 취소할 수 없고 취소 결재도 필요한 휴가가 결재 없이 취소되고 연차 5일이 돌아온다. 겹치는 휴가가 없어도 자동 승인 대상이면 아무 날이나 차감 없는 휴직 날을 결재 없이 만들 수 있다. 최상위 부서 팀장·인사관리자의 본인 신청은 알림이 아무에게도 가지 않는다.
- 완화: 이벤트 로그에 `auto_approve`·`absence_cancel` 이 남고, 결재 팀장이 있으면 "휴직 자동 승인" 알림이 가며, 오늘을 덮으면 본인 로그인이 바로 끊긴다.
- 권장(사용자 결정 필요): 아래 중 하나. 2026-11-12 M5("자동 승인이 경조사·공가도 포함, 기록에 남으니 그대로")와 성격이 같지만, 휴직에는 일수·횟수 상한이 없고 시작한 휴가 취소 규칙까지 건너뛴다는 점이 다르다.
  - 휴직은 자동 승인·본인 결재를 쓰지 않고 늘 사람이(또는 인사관리자가) 결재한다.
  - 최소한 출근 인정 종류, 또는 겹치는 승인 휴가가 있는 신청은 자동 승인에서 뺀다(`planAbsenceConflicts(...).cancel()` 이 비어 있지 않으면 결재 대기).
  - 본인 결재 휴직은 인사관리자 전원에게 알린다.

### M2. 일반 직원이 직원 엑셀 가져오기 주소로 큰 업로드를 보내면, 권한 검사 전에 요청마다 최대 8MB 를 메모리에 올린다 (순서는 확인, 실제 메모리 고갈 규모는 가능성)

- CWE-770(자원 할당에 한도 없음), CWE-400
- 위치: `common/web/RequestBodyLimitFilter.java:66-69`, `config/SecurityConfig.java:107-108`, `employee/EmployeeController.java:174-178`, `resources/application.yml:18-25`
- 상황: 2026-11-12 점검 M2(`d5938275`)는 "CSRF 헤더가 없는 업로드"만 1MB 로 묶었다. 헤더가 있으면 업로드 경로는 1MB 제한을 건너뛴다. URL 단계 규칙은 `/api/**` 의 `authenticated()` 뿐이고, 인사관리자 검사는 메서드의 `@PreAuthorize` 에만 있다.

  ```java
  // RequestBodyLimitFilter.java:66-69
  if (multipart && isUploadPath(request) && hasCsrfHeader(request)) {
      filterChain.doFilter(request, response);
      return;
  }
  // SecurityConfig.java:108
  .requestMatchers("/api/**").authenticated()
  ```
- 흐름: 사원이 자기 세션과 자기 `X-XSRF-TOKEN` 으로 `POST /api/employees/import` 에 multipart 8MB → 본문 제한 건너뜀 → CSRF·URL 규칙 통과 → `DispatcherServlet` 이 컨트롤러 호출 전에 multipart 를 해석(`resolve-lazily` 설정 없음, 파트당 5MB 까지 메모리, `file-size-threshold: 5MB`) → 그다음 `@PreAuthorize` 가 403. 메모리는 요청이 끝나야 풀린다. Spring MVC 의 처리 순서는 프레임워크 동작 지식으로 판단했고 실행하지 않았다.
- 문제(시나리오, 설명만): 사원 한 명이 연결 수십~100개를 열어 8MB 가까이 보낸 뒤 마지막 경계를 천천히 보내면, 1GB 컨테이너(`docker-compose.prod.yml:98`)의 힙 약 768MB(`backend/Dockerfile:29` `MaxRAMPercentage=75`)가 부족해져 모든 사용자의 요청이 실패할 수 있다. 데이터 유출·변경은 없고, 요청마다 감사 로그에 실패로 남아 누구인지는 드러난다. Caddy 의 10MB 상한(`frontend/Caddyfile:12-13`)은 8MB 를 막지 못한다.
- 권장: 업로드 경로의 권한 검사를 URL 단계로 올린다. 메서드의 `@PreAuthorize` 는 그대로 둔다.
  ```java
  .requestMatchers(HttpMethod.POST, RequestBodyLimitFilter.UPLOAD_PATH).hasRole(Role.HR_ADMIN.name())
  .requestMatchers("/api/**").authenticated()
  ```
  `;x=1` 같은 꼴도 같은 규칙에 걸리는지 필터 테스트로 확인한다.

### M3. 설치 묶음이 "누구나 쓰기" 권한으로 풀려, 서버의 일반 계정이 root 가 실행할 스크립트·compose·이미지를 바꿀 수 있다 (묶음 권한은 확인, 서버에서 풀린 권한은 가능성)

- CWE-732(중요 자원에 잘못된 권한), CWE-276
- 위치: `scripts/package-deploy.ps1:141`(Windows `tar.exe -cf`), `docs/operations/DEPLOY.md:204`(설치 때 `tar xf`), `:605`(업데이트 때 `tar xf`), `setup.sh:29-30`(root 가 `install-common.sh` 를 불러 실행), `install-common.sh:235-241`(`secrets/` 만 좁힘)
- 상황: Windows 의 tar 는 유닉스 권한을 모르므로 폴더 0777, 파일 0666, 주인 0 으로 적는다. 2026-11-17 에 만든 실제 묶음 `annual-leave-release.tar` 의 목록을 Windows `tar.exe -tvf` 로 읽어 확인했다.
  ```
  drwxrwxrwx  0 0  annual-leave/
  -rw-rw-rw-  0 0  annual-leave/docker-compose.prod.yml
  -rw-rw-rw-  0 0  annual-leave/images.tar
  -rw-rw-rw-  0 0  annual-leave/install-common.sh
  -rw-rw-rw-  0 0  annual-leave/install.sh
  -rw-rw-rw-  0 0  annual-leave/setup.sh
  ```
  GNU tar 는 root 가 풀 때 묶음의 권한을 umask 없이 그대로 쓴다(기본 `--same-permissions`). 그래서 서버의 `/home/annual-leave/annual-leave/` 가 0777, 스크립트·compose·`images.tar` 가 0666 이 되고, 업데이트 때마다 다시 그렇게 된다. 서버에서 직접 보지는 않았다.
- 문제(시나리오, 설명만): 서버의 일반 계정이나 침해된 일반 서비스가 `install-common.sh` 에 명령을 넣거나, compose 의 backend 에 `/:/host` 볼륨·`privileged` 를 넣거나, `images.tar` 를 바꿔치기하거나, `install.sh` 첫 실행 전에 자기 소유의 `secrets/`·`.env` 를 먼저 만들어 둔다. 운영자가 다음에 `bash setup.sh` 를 실행하면 그 코드가 root 로 돈다. 마스터 키(`secrets/master_key`), 모든 개인정보 칸, 백업, 서버 전체가 넘어간다. 서버에 root 말고 다른 계정·서비스가 없으면 영향이 없다.
- 권장:
  - 묶을 때 권한을 정한다(예: 패키징에서 리눅스 컨테이너의 GNU tar 로 `--owner=0 --group=0 --mode=go-w`).
  - DEPLOY 6장·12장의 풀기 명령을 `tar --no-same-permissions --no-same-owner -xf …` 로 바꾸거나, 풀자마자 `chmod -R go-w annual-leave` 를 하게 한다. 6장 확인 명령에 `ls -ld annual-leave` 를 더한다.
  - `install.sh`/`setup.sh` 가 시작할 때 설치 폴더와 스크립트를 다른 사람이 쓸 수 있으면 멈추게 한다.
  - 이미 배포한 테스트 서버는 `ls -ld /home/annual-leave/annual-leave; ls -l /home/annual-leave/annual-leave` 로 지금 권한을 본다.

## 3. 낮음(L)

### L1. 휴직 시작일에 위쪽 한도가 없다: 아주 먼 연도면 500, 먼 미래 결재 대기를 끝없이 만들 수 있다 (500 은 확인, 쿼리 값 경로는 가능성)

- CWE-1284, CWE-770
- 위치: `absence/LeaveOfAbsenceService.java:681-691`(`checkPeriod` 는 "오늘부터"만 봄), `:714-718`(`requireWithinAbsoluteMax` 의 `start.plusYears(10)`), `:553-562`(미리보기), `common/exception/GlobalExceptionHandler.java:191-200`(`DateTimeException` 처리 없음 → 500)
- 문제: `startDate=+999999995-01-01` 이면 `plusYears(10)` 이 `DateTimeException` 을 던져 500 과 스택 로그가 남는다. 로그인한 사원이면 `GET /api/absences/impact/me`(데이터 변경 없음)·`POST /api/absences` 로 만들 수 있다. 또 겹치지 않는 1일짜리 결재 대기를 2027~9999년에 끝없이 신청할 수 있고, 건마다 결재자에게 알림·메일이 간다(`:189`). 휴가 쪽은 2026-10-28 L1 과 `validateDateRange` 로 막혀 있어, 같은 종류가 휴직에 새로 생긴 것이다.
- 권장: 시작일 위쪽 끝을 둔다(예: 신청은 오늘+2년, 직접 등록은 입사일~오늘+2년). 함께 `GlobalExceptionHandler` 에서 `DateTimeException` 을 400 `INVALID_INPUT` 으로 바꾼다.

### L2. 휴직 중 허용 목록에 비밀번호 재설정 세 경로가 빠져 있어, 같은 브라우저에서 재설정이 막히고 다른 사람의 휴직 기간이 보일 수 있다 (확인, 생기는 조건은 좁음)

- CWE-359, 기능 장애
- 위치: `security/AccountStateFilter.java:72-76, 131-137`, `absence/AbsenceStatusLookup.blockedMessage`, `frontend/src/api/client.ts:133-137`
- 상황: 2026-11-19 L1 수정(`16116c5c`)이 재설정 `request`·`check`·`confirm` 을 비밀번호 변경 전·처음 관리 계정 목록(`:40-65`)에 넣었는데, 같은 날 먼저 만든 `ALLOWED_DURING_ABSENCE` 에는 들어가지 않았다.
- 문제: 휴직 직원 A 의 세션이 남은 브라우저에서 누군가 재설정 링크를 열면 403 `ABSENCE_LOGIN_BLOCKED` 가 나고, 안내에 A 의 휴직 기간이 전체 화면으로 뜬다. 오늘을 덮는 휴직은 승인 때 세션을 지우므로(`LeaveOfAbsenceService.java:440-441`), 미리 승인된 휴직의 시작일 자정을 세션이 넘긴 경우만 해당한다.
- 권장: 재설정 세 경로를 `ALLOWED_DURING_ABSENCE` 에도 넣는다.

### L3. 다른 마스터 키로 만든 백업을 복원 전에 막지 않는다: 복원 뒤 아무도 로그인하지 못한다 (확인)

- CWE-754
- 위치: `backup/RestoreService.java:229-260`(`verify`), `backup/BackupInfo.java:12`(키 지문 칸 없음), `employee/repository/EmployeeRepositoryImpl.java:59-67`(이메일 지문으로 찾기)
- 문제: 사전 확인은 체크섬·`pg_restore --list`·DB 버전·Flyway 체크섬까지만 본다. testenv·예전 서버의 덤프가 `import/` 에 들어와 시스템 관리자가 복원하면 검사를 모두 통과하고, 복원 뒤에는 이메일 지문이 맞지 않고 칸 복호화가 실패해 시스템 계정을 포함해 누구도 로그인하지 못한다. 화면으로 되돌릴 수 없어 서버에서 직접 복원해야 한다. 데이터 유출은 없다. `DEPLOY.md:649` 에 "키가 다르면 로그인할 수 없다"고만 적혀 있다.
- 권장: 백업 정보 파일에 키 지문(고정 라벨 HMAC 앞부분, 키 자체 아님)을 남기고 `verify` 에서 다르면 거부한다. 정보 파일이 없는 `import` 백업은 확인을 한 번 더 받는다.

### L4. 감사 로그의 실패 사유에 예외 원문(SQL·제약 이름 등)이 들어간다 (흐름은 확인, 원문 내용은 가능성)

- CWE-209
- 위치: `audit/AuditAspect.java:127-133, 234-240`, 비교 `common/exception/GlobalExceptionHandler.java:110-117`
- 문제: 사용자 응답은 DB 제약 위반을 일반 문구로 바꾸지만, 감사 aspect 가 먼저 예외를 받아 업무 예외가 아니면 `예외클래스: 원문` 300자를 이벤트 로그 상세에 넣는다. 인사·시스템 관리자에게 테이블·칸·제약 이름과 SQL 일부가 보일 수 있다. 개인정보 칸은 암호문이라 평문 개인정보는 나오지 않는다.
- 권장: 업무 예외가 아니면 예외 종류(또는 `ErrorCode`)만 남기고 원문은 서버 로그에만 둔다(자동화 탭 작업 실패 문구를 정리했을 때와 같은 기준).

### L5. 휴직 결재가 늦어지는 동안 시간차 1시간을 넣어 입사 첫해 월차 한 달 몫을 지킬 수 있다 (가능성)

- CWE-840
- 위치: `leave/accrual/AbsenceAccrualReduction.java:254-266, 288-299`, `leave/LeaveRequestService.java:373`(확정 휴직만 휴가 신청을 막음), `:1361`
- 문제: 연차를 차감하는 휴가를 쓴 날은 반차·시간차라도 하루 전체를 휴직 근로일에서 빼고(2026-11-19 결정), 월차는 휴직 근로일이 하루라도 낀 달이면 1일이 없어진다. 결재 대기 휴직은 휴가 신청을 막지 않으므로, 휴직 시작일이 지나도록 승인이 늦으면 사원이 그 사이 근무일마다 시간차 1시간(0.125일)을 넣을 수 있고 그 휴가는 승인 때 그대로 남는다. 그 달의 휴직 근로일이 그런 날뿐이면 0.125 × k 일로 월차 1일을 지킨다. 입사 1년 미만, 늦은 승인, 그 달 휴직 근로일이 며칠뿐일 때로 한정된다.
- 권장(사용자 결정): 월차 판단에서만 반차·시간차 날을 휴직 근로일로 남기거나, 결재 대기 휴직 기간에는 휴가 신청에 경고·차단을 둔다. 그대로 두어도 된다.

### L6. DEPLOY 13장의 수동 백업 명령이 살아 있는 세션 ID 를 담은 덤프를 누구나 읽을 수 있게 만든다 (확인)

- CWE-532, CWE-276
- 위치: `docs/operations/DEPLOY.md:642`, 비교 앱 백업 `backup/BackupService.java:65`(세션 표 제외), `DEPLOY.md:688-689`(직접 복원은 세션 표 제외), `V1__baseline.sql:64-66`
- 문제: `pg_dump … | gzip > leave_$(date +%F).sql.gz` 는 세션 표를 빼지 않고 root umask 로 644 파일을 만든다. 세션 내용은 암호화되지만 `spring_session.session_id` 는 평문이고 그 값이 곧 `SESSION` 쿠키 원문이다. 덤프를 읽은 사람이 덤프 직후 자동 로그아웃 시간(기본 10분) 안에 쿠키로 넣으면 그 사람으로 접속할 수 있다. 권한 부분은 11-10 L12 와 같고 아직 고쳐지지 않았다. 세션 ID 가 들어간다는 점이 새로 찾은 것이다.
- 권장: 명령에 `--exclude-table-data=spring_session --exclude-table-data=spring_session_attributes` 를 넣고, `(umask 077; …)` 로 만든다(16장 `:808` 과 같게).

### L7. `setup.sh init-db` 가 SSH 끊김 등으로 중간에 끝나면 평문 DB 이름·사용자·비밀번호 임시 파일이 남을 수 있다 (가능성)

- CWE-459
- 위치: `setup.sh:135`(`trap cleanup_init EXIT` 만), `:136-143`(임시 폴더에 평문 세 파일)
- 문제: 비대화형 bash 는 잡지 않은 SIGHUP·SIGTERM 으로 끝날 때 EXIT trap 을 실행하지 않을 수 있다. 최대 3분 대기 중 끊기면 `secrets/.init.XXXXXX/password` 가 남고, 이름이 무작위라 다음 실행 때도 지워지지 않는다. `secrets/` 가 700 이라 root 만 읽지만 "평문은 남기지 않는다"(2026-11-12 설정 암호화 결정)가 깨지고, `secrets/` 를 통째로 복사하면 함께 나간다.
- 권장: `trap cleanup_init EXIT HUP INT TERM`, 그리고 `prepare_secrets` 에서 남은 `secrets/.init.*` 를 지우거나 경고한다.

### L8. 운영 compose 에 네트워크 분리와 권한 축소(`cap_drop`·`read_only`)가 없다 (확인, 방어 보강)

- CWE-250, CWE-653
- 위치: `docker-compose.prod.yml` 전체(`networks:`·`cap_drop:`·`read_only:` 없음). `no-new-privileges` 는 세 컨테이너 모두 있다(`:33, :94, :120`).
- 문제: 세 컨테이너가 기본 네트워크 하나에 있어 web(Caddy)에서 `postgres:5432` 에 바로 닿는다. Caddy 가 침해되면 DB 까지 한 단계가 줄어든다(비밀번호는 여전히 필요).
- 권장: web·backend 망과 backend·postgres 망(`internal: true`) 둘로 나누고, backend·web 에 `cap_drop: [ALL]`(web 은 `NET_BIND_SERVICE` 만 다시)을 둔다. 운영 보강 보류 결정(2026-10-13)에 묶을지 사용자가 정한다.

### L9. 백업 폴더를 서버 uid 10001 에 넘기므로, 서버에 같은 uid 계정이 있으면 전체 백업을 읽고 복원용 파일을 넣을 수 있다 (가능성)

- CWE-283
- 위치: `install-common.sh:319-321`, `backend/Dockerfile:19`
- 문제: 컨테이너의 uid 10001 은 서버에서도 같은 숫자다. 사내 LDAP/AD 연동 서버처럼 큰 uid 를 쓰는 계정이 있으면 그 계정이 백업(아이디·BCrypt 해시·휴가·조직은 평문, 개인정보 칸은 암호문)을 읽고 `import/` 에 덤프를 넣을 수 있다.
- 권장: `prepare_backup_dir` 에서 `getent passwd 10001` 이 있으면 경고하거나 멈춘다. 또는 DEPLOY 점검 항목에 넣는다.

### L10. 백엔드 이미지가 PostgreSQL 저장소 서명 키를 지문 확인 없이 받는다 (가능성, 빌드 단계 공급망)

- CWE-494
- 위치: `backend/Dockerfile:13-14`
- 문제: 빌드 PC 가 HTTPS 로 받은 키를 그대로 믿고 그 키로 `postgresql-client-16` 을 검증한다. 이 클라이언트는 백업·복원에 쓰이고 DB 비밀번호를 받는다. 실제 위험은 낮다.
- 권장: 받은 키의 지문(`gpg --show-keys`)을 알려진 값과 비교하고 다르면 빌드를 멈춘다.

## 4. 참고 (항목으로 올리지 않음)

- 휴직 승인 때 기간 검사는 지금 종류의 최대 기간을, 연차 계산은 신청 때 남긴 출근 인정 값을 쓴다. 신청 뒤 인사관리자가 종류를 "비율 차감"으로 고쳐도 결재 대기 건은 출근 인정으로 확정된다. 결정 8 "신청 시점 값"과 맞고 결재 창에 그 값이 보인다.
- 휴가 메일 참조자에게 가는 휴직 일정 공유 메일에 "업무상 재해 휴직" 같은 종류 이름이 그대로 들어간다(휴직 결정의 임시 결정). 사유는 들어가지 않는다(`AbsenceMailTemplates.java:126-141`).
- 휴가 결재함에서 대기 건마다 팀 최소 인원 계산이 휴직 조회를 한 번 더 한다(N+1, 성능만).
- `/actuator/health/{구성요소}` 도 공개다(`anyRequest().permitAll()`). 상세는 기본값 never 라 UP/DOWN 만 나간다.
- 보안 체인 앞 필터들(인코딩 경로 거부, 라이선스, 점검, 본문 제한)이 직접 쓰는 오류 응답에는 CSP·nosniff 헤더가 없다. 내용은 고정 문구다.
- `HolidayApiClient.java:74-75` 주석은 "예외 원문에 API 키가 섞일 수 있다"고 하지만, Spring 7.0.9 `DefaultRestClient` 는 쿼리를 잘라 낸다(라이브러리 소스로 확인). 주석만 예전 내용이다.

## 5. 도구와 의존성

### 실행한 것

- **`npm audit`** (`frontend/package-lock.json` 기준, 2026-11-20): Moderate 5, High 1.

  | 패키지(설치 버전) | 권고 | 이 앱에서의 영향 |
  |---|---|---|
  | `zod` 3.25.76 (직접) | High, GHSA-mrhx-c7xc-m3w5 큰 컬렉션 검증 시 메모리 소모 | 브라우저 폼 검증에만 쓴다. 입력하는 사람 본인 브라우저만 영향, 서버 무관. 해결은 4.x(큰 버전 변경) |
  | `react-router`/`react-router-dom` 6.30.6 (직접) | Moderate, GHSA-wrjc-x8rr-h8h6 `<Link>`·`useNavigate` 의 `\` 열린 리다이렉트 | 서버 값·주소의 경로는 모두 `safeReturnPath`(`frontend/src/api/client.ts:62-71`)를 거치고, 이 함수가 `\`·제어문자를 거부하고 같은 출처만 돌려준다. 영향 낮음. 해결은 7.18 이상(큰 버전 변경) |
  | 〃 | Moderate, GHSA-337j-9hxr-rhxg SSR 하이드레이션 | 서버 렌더링을 쓰지 않아 해당 없음 |
  | `glob` 11.1.0, `minimatch`, `workbox-build` 7.4.1 (개발용) | Moderate | 빌드할 때만 쓰고 배포물에 들어가지 않는다. `npm audit fix`(큰 버전 변경 없음)로 풀린다고 나오지만 실제로는 `workbox-build` 가 `glob ^11` 을 고정해 풀리지 않았다. `package.json` `overrides` 로 `glob ^14.0.6` 을 넣어 고침(11장) |

  `npm audit` 은 패키지 목록을 npm 레지스트리에 보낸다(사용자 허락).
- **`gradlew :backend:dependencies --configuration runtimeClasspath`**: 실제 쓰는 버전 확인. Spring Boot 4.1.1, spring-core 7.0.9, spring-security-core 7.1.1, spring-session-jdbc 4.1.1, tomcat-embed-core 11.0.26(덮어씀), jackson-databind 3.1.7 / 2.21.7(덮어씀), hibernate-core 7.4.5.Final, flyway-core 12.4.0, postgresql 42.7.13, poi·poi-ooxml 5.4.0, xmlbeans 5.3.0, commons-compress 1.27.1, commons-io 2.18.0, commons-lang3 3.20.0, snakeyaml 2.6, logback-core 1.5.38, angus-mail 2.0.5, springdoc 3.1.1(swagger-ui 5.32.14, 운영에서 꺼짐). **CVE 데이터베이스와 대조하지 못했다**(아래 도구 없음).

### 실행하지 못한 것

| 도구 | 이유 |
|---|---|
| Semgrep(p/owasp-top-ten, p/java, p/typescript) | 설치되어 있지 않음. 설치하지 않기로 함 |
| SpotBugs + FindSecBugs, PMD | 설치되어 있지 않음. Gradle 플러그인 추가는 의존성 변경이라 하지 않음 |
| OWASP Dependency-Check(백엔드 CVE 대조) | 설치되어 있지 않음 |
| gitleaks, trufflehog(시크릿 탐지) | 설치되어 있지 않음. 대신 에이전트가 저장소의 키·비밀번호 하드코딩을 수동으로 봤다(7장: testenv 라이선스 키, `application-local.yml` 개발 값은 기존 결정) |
| ESLint + eslint-plugin-security | 2026-11-04 에 일부러 지움 |

## 6. 코드에서 확인했고 맞던 것 (대표)

- **로그인·세션**: 접속 IP 는 `getRemoteAddr()` 이고 Caddy 가 `X-Forwarded-For` 를 다시 쓰며 `Forwarded` 를 지워 헤더로 속일 수 없음(`frontend/Caddyfile:15-18`, `application.yml:79-81`). 횟수는 비밀번호 비교 전에 셈. 없는 아이디·틀린 비밀번호·퇴사 계정이 같은 문장. 휴직 안내는 비밀번호가 맞을 때만. 로그인 때 세션·CSRF 토큰 교체. 퇴사·비밀번호 변경·재설정·오늘을 덮는 휴직 승인 때 세션 종료.
- **재설정**: 토큰 32바이트, DB 에는 SHA-256 만, 30분, 조건부 UPDATE 로 한 번만. 이메일당 30분 1회, IP 당 1시간 20회.
- **처음 관리 계정**: 아이디가 `admin` 인 동안 허용 목록 밖은 403. 변경 API 의 검사(현재 비밀번호, `admin`·`@` 금지, 중복, 모든 세션 종료) 완비.
- **CSRF·CORS·헤더**: CSRF 예외 경로 없음, CORS 는 환경변수 출처만·쿠키 허용 안 함, CSP·Referrer-Policy·Permissions-Policy, request cache 꺼짐. Swagger 는 prod 에서 꺼짐(`application-prod.yml:31-35`).
- **경로 판단**: `getRequestURI()` 는 `EncodedPathRejectFilter` 에서만 의도적으로 쓰고, 나머지 필터는 모두 `RequestPaths.of`. 10-14 H1 재발 없음.
- **권한 범위**: 부록 A. 휴직 결재도 휴가와 같은 `ApprovalRouting.canDecide`·LeadScope. 휴직 사유는 본인·결재 가능자·인사관리자만. 관리 전용 계정·퇴사자는 휴직 대상 아님. Mass assignment 로 `status`·`approverId`·`roles` 를 끼워 넣을 칸 없음.
- **휴직 동시 처리**: 직원 advisory lock(신청·철회·승인·반려·등록·연장·취소·스위치 자동 승인)과 휴가 신청·등록·승인이 같은 잠금. `@Version`. 확정되는 모든 경로가 `resolveAbsenceConflicts` 를 거쳐 겹친 결재 대기 휴가가 남지 않음. 비례 계산은 0 이하·100% 초과 없음, 10년 상한으로 미리보기 반복 많아야 11회.
- **암호화**: 암호화마다 SecureRandom 12바이트 nonce, GCM 128비트 태그, 용도별 HMAC 파생 키, 오류에 값 없음. 휴직 사유 3칸도 변환기 적용(`LeaveOfAbsence.java:80, 104, 115`). native SQL·JdbcTemplate 이 암호화 칸을 우회하는 곳 없음. `ENC` 설정은 이름만 로그.
- **로그·작업 기록**: 직원은 번호로만, 메일 로그는 인원 수와 예외 종류만, 공휴일 키는 가림.
- **주입**: native 쿼리는 상수·바인딩만, 사용자 정렬 없음, LIKE 이스케이프. 외부 명령은 인자 목록(셸 없음), 비밀번호는 환경변수, 백업 파일 이름 규칙과 폴더 확인. 엑셀 내보내기는 글자 칸이라 수식 주입 없음. XXE·역직렬화 경로 없음.
- **엑셀 내보내기**: 비밀번호 SecureRandom 12자(약 70비트), POI Agile AES-256, 감사에 비밀번호 없음.
- **메일**: 모든 값 이스케이프, 시스템 관리자 거르기는 세 발송 경로 모두.
- **프론트엔드**: `dangerouslySetInnerHTML`·`innerHTML`·`eval`·`window.open` 0건. 알림 링크·로그인 뒤 주소는 `safeReturnPath`. 브라우저 저장소에 비밀번호·토큰·이름·이메일 없음. PWA 가 API 응답을 캐시하지 않음(`frontend/vite.config.ts:12-18`).
- **배포**: postgres 포트 비공개, 외부는 80·443 만. 백엔드는 uid 10001(`backend/Dockerfile:19,22`). 비밀값은 `--network none --log-driver none` 컨테이너에 표준 입력으로만. `set -euo pipefail`, `.env` 를 `source` 하지 않음. `BACKUP_DIR` 검사. 묶음에 `backups/`·`secrets/`·`.env` 가 들어가면 만들지 않음.

## 7. 이전 점검에 있음 · 기존 결정 · 오탐

### 이전 점검에 있음

- **아직 열림**: 11-10 L5 직원 엑셀 가져오기의 풀린 전체 크기(`EmployeeExcelService.java:228-231` 은 항목당 크기와 압축 비율만 봄. 고친 커밋 없음), 11-10 L12 운영 문서 명령의 덤프 기본 권한(L6 에 세션 ID 측면을 더함).
- **고쳐진 것을 이번에 다시 확인**: 10-14 H1 경로 우회, 10-14 M2·10-28 L3·11-12 M2 요청 크기(남은 빈틈이 M2), 10-14 M5 휴가 기간 상한, 10-28 L1 휴가 미리보기 날짜 넘침(휴직판이 L1), 10-14 M6 실시간 연결 수, 11-10 L6 검색어 상한, 11-10 L7 리포트 `[null]`, 11-19 L1(남은 목록이 L2), 11-19 L3, 11-19 휴직 미리보기 9999년 종료일(10년 상한).
- **그 밖에 같은 것**: 휴직 id 로 상태 엿보기(404·409·403 구분)는 11-10 5장 "팀장이 휴가 id 결재 대기 여부를 알 수 있음"과 같다. HR 이 다른 HR 에게 휴직을 등록해 로그인을 막는 것은 11-10 참고 "같은 급 설계". 떨어진 가지 부서를 함께 맡은 팀장은 11-10 L2. 휴직 시작 자정 뒤 실시간 연결 최대 30분은 11-10 5장. 응답 시간으로 계정 짐작은 11-10 L8. 서버 안에서 8080 직접 접속 IP 위조는 11-10 L10. 세션 최대 수명 없음은 10-14 L9. 현재 비밀번호 5회 제한의 동시 요청 빈틈은 10-14·11-10 L7. 마스터 키가 바뀐 뒤 세션 500 은 11-19 L2(보류). 암호문에 행 묶음(AAD) 없음은 11-10(범위 밖). 복원 중 평문 SQL 임시 파일은 11-10 참고. 개발 Vite 의 `host: true`·`Origin` 바꾸기는 10-14 L19.

### 기존 결정 (다시 제안하지 않음)

- 운영 보강 보류(2026-10-13): HTTP 평문(모드 B, `SESSION_COOKIE_SECURE=false`), DB 슈퍼유저 접속, admin 초기 비밀번호, 조작된 덤프 안의 SQL·psql 메타 명령.
- root 설치·운영과 docker 그룹 없음(11-17), `.env` 644(11-19 B6), `secrets/` 평문은 사내 키 관리 전 임시(11-05), `postgres:16-alpine` 유지(11-19), 이미지는 태그 고정, Caddy 컨테이너 root.
- 라이선스 빈틈 무시, 난독화 안 함, ESLint 제거, CSP `style-src 'unsafe-inline'`, XSRF-TOKEN 은 HttpOnly 아님(axios 가 읽음).
- 자동 승인이 경조사·공가도 포함(11-12 M5, M1 의 배경), 휴직 중 맞는 비밀번호도 실패 횟수로 셈, 입사 1년 미만 이중 반영, 반차·시간차 날은 하루 전체를 휴직 근로일에서 뺌(11-19, L5 의 배경), 오늘 전에 시작한 휴가는 그대로 둠(휴직 결정 7).
- 당겨쓰기 허용, 이월 없음, 신청 때 기간 고정, 병가 소멸 없음, 연속 한도 예외, 팀장 리포트 엑셀 허용, 이벤트 로그에 지운 대상 이름 안 남김, admin(메일 없음)의 엑셀 비밀번호를 재직자에게 보냄, 시스템 관리자에게 메일 안 보냄, 캘린더 조회 기간 상한 없음(10-14 L3), 백업으로 디스크 채우기(10-14 L12), 넓은 금지 기간(10-14 L17), 같은 IP 함께 차단(M7 보류), 로그인 아이디 localStorage 저장.

### 오탐

- 휴가 승인이 휴직 겹침을 다시 보지 않음: 확정되는 모든 휴직 경로가 겹치는 결재 대기 휴가를 반려하고, 같은 직원 잠금으로 한 줄로 처리되어 남지 않는다.
- `MailCcService` 의 이메일 null: `canReceive` 로 거르고 `employees.email` 이 NOT NULL.
- 휴직 참조 메일에 종류가 보임: 휴가도 직원이 고른 참조자에게는 실제 종류를 보인다(설계).
- `LoginRequest.password`·재설정 `token` 길이 상한 없음: BCrypt 비교·해시 비용이 길이와 무관하고 본문 1MB 상한이 있다.
- 허용 목록을 HEAD·끝 슬래시·대소문자로 바꿔 부르기: 목록에 맞지 않아 오히려 막힌다.
- 비로그인 사용자가 CSRF 헤더를 실은 업로드: URL 단계에서 401 이라 본문을 해석하지 않는다(로그인한 사원은 M2).
- 엑셀 내보내기 수식 주입, `import/` 파일 이름이 `-` 로 시작할 때 옵션 주입, `@Valid` 없는 `@RequestBody` 4곳(검사할 제약이 없거나 서비스가 확인), 리포트 내보내기 목록 길이 상한 없음(메모리 안에서만 거름).
- Caddy 압축으로 BREACH: CSRF 토큰은 응답 본문이 아니라 쿠키에 있다.
- 칸 암호문을 세션 바이트로 옮겨 역직렬화: 평문이 UTF-8 문자열이라 직렬화 스트림 시작 바이트(0xAC)가 나올 수 없다.

## 8. 문서와 코드 대조

### A. 따라 하면 틀리는 곳

- **A1. 지웠다는 문서 두 개가 아직 git 에 있다.** `CLAUDE.md` 는 `docs/security/todoList.md` 를 노션으로 옮겨 지웠다, `docs/developer/developer-handbook.html` 을 사용자가 지웠다고 적고 있고 `docs/SESSION.md:94-95` 는 "추적 안 함/스테이징된 삭제"라고 적는다. 그런데 두 파일 모두 `git ls-files` 에 나오고 `git show HEAD:<path>`·`git show main:<path>` 가 내용을 보여 주며, `git log --all --diff-filter=D -- <path>` 는 비어 있다(삭제가 커밋된 적 없음). 옛 `docs/developer/developer-guide.md:99` 가 handbook 을 아직 가리킨다. 사용자에게 확인한 뒤 `git rm` 커밋을 하거나 문구를 고친다.
- **A2. `docs/security/SECURITY.md:22-28` 의 SSH 잠금(`PermitRootLogin no`)과 `DEPLOY.md:6, 58, 163` 의 root scp 가 충돌한다 (가능성).** SECURITY 대로 잠근 서버에서는 DEPLOY 4장의 `scp … root@<서버>:` 가 실패한다(ssh 는 `sudo -i` 대안이 있지만 scp 에는 없음). DEPLOY 4장에 "root 접속이 막혀 있으면 일반 계정으로 옮긴 뒤 root 가 `mv`"를 더한다.

### B. 값·조건이 다른 곳

- **B1. `CLAUDE.md` 처음 관리 계정 허용 목록**: "login, csrf, me, logout and POST /api/auth/initial-account". 코드(`AccountStateFilter.java:55-65`)는 `idle-logout`, 재설정 세 경로, `GET /api/license` 도 허용한다.
- **B2. `SECURITY.md:105` 비밀번호 변경 전 허용 목록**: 재설정 세 경로(11-19 L1 로 추가, `AccountStateFilter.java:40-53`)가 빠졌다.
- **B3. `CLAUDE.md` 감사 로그 대상 "plus GET `.../export`"**: 엑셀 내보내기는 2026-10-30 부터 POST 이고, GET 중 기록하는 것은 백업 내려받기(`GET …/download`)다(`AuditAspect.java:23-24, 81-82, 112-115`). 같은 CLAUDE.md 의 "POST …/export" 문장과도 어긋난다.
- **B4. `DEPLOY.md:664`, `docs/policy/policy-overview.md:739` 자동 백업 실패 메일**: "시스템 관리자·인사관리자에게 알림과 메일". 시스템 관리자 주소는 `SystemAdminRecipientFilter` 가 빼므로 메일은 인사관리자에게만, 시스템 관리자는 알림만 받는다.
- **B5. `DEPLOY.md:441` 휴직 종류 5종**: "DB 를 처음 만들 때 들어간다". V38 이 적용될 때(새 DB 와 업그레이드한 DB 모두) 한 번 들어간다(`V38__leave_of_absence.sql` 주석과 INSERT).

### C. 빠졌거나 낡은 곳

- **C1. 마이그레이션 번호**: `CLAUDE.md`("new changes start at V38"), `README.md:171`("V2~V37 … 다음 V38"), `backend/src/main/resources/db/migration/README.md:39`. V38 이 이미 있으므로 "V2~V38, 다음은 V39".
- **C2. `CLAUDE.md` 에 휴직(`absence/`)이 없다**: 휴직 중 로그인 차단(`AccountStateFilter.java:72-76, 131-137`, 403 `ABSENCE_LOGIN_BLOCKED`), 로그인 거부와 감사(`AuthService.java:190-201`), 오늘을 덮는 확정 때 세션 종료(`LeaveOfAbsenceService.java:633-648`), 연차 재부여가 `MaintenanceMode.runDataJob` 을 거침(`AbsenceAccrualEffects.java:113`, "Jobs that change leave data" 목록에 없음).
- **C3. 암호화 칸 수 "16"**: `CLAUDE.md`, `SECURITY.md:120`. 휴직 사유 3칸(`LeaveOfAbsence.java:80, 104, 115`)이 더해져 문자열 칸은 19개다.
- **C4. `docs/decisions/2026-10-29-personal-data-encryption.md:43-72` 분류 결과 표에 V38 이 없다**: 결정 문서(`:33`)는 새 칸을 만들 때 표에 한 줄 넣기로 했다. 휴직 사유 3칸(암호화)과 `leave_of_absences.type_name`·`absence_types`(평문, 경조사 이름 사본과 같은 이유)를 넣는다. (결정 기록이지만 "표에 추가한다"는 규칙이 있는 살아 있는 표라 올림.)
- **C5. `SECURITY.md:103`**: 휴직은 "시작일부터 필터가 막는다"까지만 있고, 확정·연장으로 오늘을 덮으면 그 자리에서 모든 세션을 끊는다는 내용이 없다.
- **C6. `README.md:63-66` 프로젝트 구조**: `absence/` 가 없다.
- **C7. `README.md:137` 자동 작업 목록**: 비밀번호 재설정 토큰 정리(04:30, `ResetTokenCleanupScheduler.java:49`)가 없다.
- **C8. `README.md:40` 공휴일 시작 동기화 조건**: "올해 공휴일이 없을 때"만 적혀 있다. 키가 없고 고정 공휴일이 빠졌을 때도 돈다(CLAUDE.md·DEPLOY.md:340 은 맞음).
- **C9. `CLAUDE.md` 포상 결재 위치**: "결재함 › 포상 결재". 2026-11-19 메뉴 개편 뒤 "관리 › 결재 › 포상 결재"(`frontend/src/lib/pageSections.ts:97-98`). 보안과는 무관.

### 개발자 문서 세션에 전할 것 (`docs/developer/developer-reference.html`)

- 휴직·보안 부분을 grep 으로 대조한 범위에서는 허용 목록 세 개와 검사 순서, `ABSENCE_*` 오류 코드, 휴직 사유 암호화, 10년 상한, 세션 끊기, 백업 실패 메일 대상이 코드와 맞다.
- 다른 점은 하나: ERD 그림(`:2210` 부근)에 V38 휴직 표 두 개가 없다(캡션에는 적혀 있음).
- 이 점검 항목을 고치면 함께 전할 것: M3(묶음 풀기 명령·권한 확인), L6(수동 백업 명령), M2(업로드 권한 검사 위치), L2(휴직 중 허용 목록).
- 고친 뒤 코드·문서 대조(2026-11-20)에서 개발자 문서에 남았던 것. 사용자 요청으로 이 세션이 직접 고침(아래 11장 "개발자 문서 대조 반영" 행, L8 은 6-13 장):
  - M3: 3-5 ①·3-10 ④·3-10 되돌리기의 `tar xf` → `tar --no-same-owner --no-same-permissions -xf`, 3-5 에 `ls -ld annual-leave` 확인과 옵션 없이 푼 서버 바로잡기, 3-2 ② 5단계에 `Write-ReleaseTar`(755·644·0:0, 다시 읽어 검사), 3-3 에 root 로그인이 막힌 서버의 옮기기.
  - M3·L7·L9: 3-13 문제 해결에 `check_install_perms` 멈춤, 설치 폴더 상위 폴더 경고, uid 10001 경고, 끊긴 DB 만들기 정리 경고(DEPLOY 18장과 같게).
  - L3: 10-2 복원 검증 목록에 `rejectOtherMasterKey`(화면 복원만, 서버 명령 복원에는 없음).
  - L10: 이미지 빌드의 PGDG 키 지문 확인과 키가 바뀌었을 때 고칠 곳(`PGDG_KEY_FINGERPRINT`).
  - M2: 6-6 `authorizeHttpRequests` 에 `POST /api/employees/import`(하위 경로 포함) HR_ADMIN 줄.
  - L2: 6-7 `ALLOWED_DURING_ABSENCE` 에 재설정 세 경로.
  - L1: 휴직 종류 "비우면 제한 없음" → "비우면 10년"(표 설명·기본 종류 표), 기간 규칙 표에 9999-12-31·시작일 오늘 + 10년 줄, 종류 상한을 절대 상한보다 먼저 보는 순서, 승인 때 다시 보기에 시작일 상한, 연장 순서(지금 종류(비면 10년) → 한 건 10년 → 겹침), "시작일 + 10년 − 1일" → "120개월(10년 뒤 같은 날의 전날)", `ABSENCE_INVALID_PERIOD` 설명, 400 형식 오류 목록에 `DateTimeException`.
  - L4: 이벤트 로그 실패 사유는 업무 예외 문장만, 그 밖은 예외 종류 이름만.
  - L5: "결재 대기 휴직은 보지 않는다" → 결재 대기 휴직 기간도 휴가 신청·직접 등록을 막음과 그 안내 문구.

## 9. 확인하지 못한 것

- 실행 재현 전부. testenv(8088)에서 확인할 수 있는 방법:
  - M1: 신청 자동 승인 켬·취소 자동 승인 끈 부서의 사원이 오늘 시작한 승인 연차를 가진 채 오늘 하루 "업무상 재해 휴직"을 신청 → 휴가 CANCELLED, 잔액 환원 여부.
  - M2: 사원 세션으로 `POST /api/employees/import` 에 8MB multipart → 403 이 오기까지의 메모리 사용(부하 시험은 PC 메모리가 적어 권하지 않음).
  - L1: 사원으로 `GET /api/absences/impact/me?startDate=%2B999999995-01-01&endDate=%2B999999995-01-02` (데이터 변경 없음).
  - 모두 Docker 를 쓰므로 사용자 허락이 필요하다.
- M3: 테스트 서버에서 실제로 풀린 권한(`ls -ld`)과 그 서버의 tar 가 GNU tar 인지.
- 백엔드 라이브러리의 알려진 CVE(Dependency-Check 없음), Caddy 2.8 기본 타임아웃.
- 프론트엔드 휴직 화면(`features/absence`)의 세부, `AwardService`·`DashboardService`·`CalendarService` 는 11-19 뒤 바뀌지 않아 권한 분기만 봤다.
- `DEPLOY.md:845-847` 의 V1 Flyway 체크섬 숫자(계산을 실행해야 함), `testenv/seed.ps1` 앞 60줄 뒤.

## 10. 우선순위를 매긴 조치 목록

1. **M1 휴직 자동 승인 범위 결정**: 일반 사원이 조건부로 연차 차감·취소 결재를 건너뛸 수 있다. 사용자가 세 방안 중 고른다.
2. **M3 설치 묶음 권한**: 다음 묶음을 만들기 전에 고치고, 이미 설치한 테스트 서버는 `chmod -R go-w` 로 바로잡는다.
3. **M2 업로드 권한 검사를 URL 단계로**: `SecurityConfig` 한 줄과 테스트.
4. **L2 휴직 중 허용 목록에 재설정 세 경로**: 한 줄, 11-19 L1 의 빠진 곳.
5. **L1 휴직 시작일 상한 + `DateTimeException` 400**.
6. **11-10 L5 엑셀 가져오기 전체 크기 상한**(이전 점검, 아직 열림).
7. **L6·L7 운영 명령·스크립트**: 수동 백업에서 세션 표 제외·600, `init-db` 의 trap 신호 추가.
8. **L3 백업 키 지문, L4 감사 실패 사유 원문 제거**.
9. **L5(사용자 결정), L8·L9·L10(방어 보강)**.
10. **문서**: A1(사용자 확인), A2, B1~B5, C1~C9, 개발자 문서 세션 전달.

## 11. 결정·진행

| 날짜 | 항목 | 결정 | 커밋 |
|---|---|---|---|
| 2026-11-20 | M1 휴직 자동 승인·본인 결재로 출근 인정 휴직 확정, 오늘 시작 휴가 취소 | 그대로: 의도된 동작(사용자 확인). 휴직도 휴가와 같은 자동 승인을 따른다(휴직 결정 3) | — |
| 2026-11-20 | M2 엑셀 가져오기 업로드가 권한 검사 전에 메모리로 | 고침: `SecurityConfig` URL 단계에서 `POST /api/employees/import`(하위 경로 포함)는 HR_ADMIN 이상, 다른 권한은 본문을 읽기 전 403 | bbe4ab92 |
| 2026-11-20 | M3 설치 묶음 777/666 | 고침: `package-deploy.ps1` 이 묶음을 직접 써서 폴더 755·파일 644·주인 0:0, 다시 읽어 검사. DEPLOY 풀기 명령 `--no-same-owner --no-same-permissions`, `install.sh`·`setup.sh` 시작 때 주인·권한 검사(`check_install_perms`). 이미 푼 서버는 사용자가 서버에 접근할 수 있을 때 `ls -ld` 로 확인 | 29bb2c5c |
| 2026-11-20 | L1 휴직 시작일 상한·날짜 넘침 500 | 고침(사용자 결정): 최대 기간 비운 종류는 한 건 10년, 종류에 정할 수 있는 최대는 100년(일 36500·개월 1200, V39), 한 건 절대 상한 100년, 날짜는 9999-12-31 까지, `DateTimeException` 400. 먼 미래 결재 대기를 계속 만드는 것(시작일 위쪽 끝)은 미결 ❓ → 같은 날 사용자 결정으로 모두 10년·시작일 오늘+10년, V39 삭제(아래 줄) | 61f1a856, 864d31da |
| 2026-11-20 | L2 휴직 중 허용 목록에 재설정 세 경로 없음 | 고침: `AccountStateFilter.ALLOWED_DURING_ABSENCE` 에 `POST /api/auth/password-reset/request·check·confirm` 추가(다른 두 허용 목록과 같게) | 0d5c7f92 |
| 2026-11-20 | L3 다른 키로 만든 백업 복원 사전 거부 없음 | 처음엔 보류로 기록(복원 화면에 옛 키를 붙여 넣어 바꾸는 방식은 모드 B 평문 HTTP 로 마스터 키가 오가고 전체를 다시 암호화해야 해서 하지 않음). 같은 날 사용자 결정으로 고침: 복원 전 확인이 백업 안 직원 표의 암호화된 이름 하나(시스템 계정 먼저)를 지금 키로 풀어 보고, 안 풀리면 DB 를 건드리기 전에 거절("그 서버의 secrets/master_key 가 있어야 합니다"). 정보 파일이 없는 `import` 백업에도 걸린다. 꺼낼 값이 없으면 막지 않는다. 키 교체 기능을 만들면 옛 키로도 풀어 봐야 한다. DEPLOY 13장 안내 추가 | bf4d32db |
| 2026-11-20 | L4 감사 로그 실패 사유 원문 | 고침: 업무 예외가 아니면 예외 종류 이름만, 원문은 서버 로그에만 | 37a45446 |
| 2026-11-20 | L5 결재 대기 휴직 기간의 시간차로 월차 지키기 | 고침(사용자 결정: 같은 날은 반차·시간차 조합만 허용하는 휴가 규칙을 휴직에도, 휴직은 하루 단위라 모두 막음): `LeaveRequestService.plan` 이 결재 대기 휴직과 겹치는 휴가 신청·미리보기·인사 직접 등록을 "결재 대기 중인 휴직 기간(…)에는 휴가를 신청할 수 없습니다. 휴직이 반려되거나 취소되면 신청할 수 있습니다." 로 막음. 휴가가 있는 날의 휴직 신청은 그대로 받고 확정 때 정리(휴직 결정 7, M1 과 같음) | 1e2d452f |
| 2026-11-20 | L6 DEPLOY 13장 수동 백업 | 고침: 세션 표 데이터 제외, umask 077, pipefail | 29bb2c5c |
| 2026-11-20 | L7 init-db 평문 임시 파일 | 고침: HUP·INT·TERM 에서도 정리, 다음 실행 때 남은 `secrets/.init.*`·임시 컨테이너 정리 | 29bb2c5c |
| 2026-11-20 | L8 compose 네트워크 분리·cap_drop | 처음엔 보안 보강 목록으로 따로 뺐다가, 같은 날 고침(사용자 결정: 보안 요소라 한다, 개발자 문서에 기록). `docker-compose.prod.yml` 을 망 둘로 나눔: web ─`front`─ backend ─`back`(internal: 인터넷으로 나가는 길 없음)─ postgres. web 은 DB 에 닿지 못하고, 메일·공휴일 API 는 backend 가 `front` 로 나간다. backend·web 은 `cap_drop: [ALL]`, web 만 `NET_BIND_SERVICE`(80·443) 다시. postgres 는 진입 스크립트가 root 로 폴더 주인을 맞춘 뒤 계정을 바꾸므로 cap 을 줄이지 않음. `read_only` 는 하지 않음(Caddy `/data`·앱 임시 파일 등 쓰는 곳을 모두 따져야 해 이번 범위 밖). testenv 도 같은 모양이되 `back` 은 internal 아님(DB 프로그램용 127.0.0.1:15432 를 열어야 함). 실제 동작은 testenv 재빌드·서버 업데이트 때 확인 | 62f04f27 |
| 2026-11-20 | L9 uid 10001 계정 | 고침: 서버에 uid 10001 계정이 있으면 이름만 경고(멈추지 않음), DEPLOY 13·18장 안내 | 29bb2c5c |
| 2026-11-20 | L10 PGDG 서명 키 지문 확인 없음 | 고침: `backend/Dockerfile`(과 옛 `Dockerfile.source`)이 받은 키를 `gpg --show-keys` 로 읽어, 키가 하나이고 지문이 `B97B0AFCAA1A47F044F244A07FCC7D46ACCC4CF8`(postgresql.org Ubuntu 내려받기 페이지 값, 받은 키와 대조함)일 때만 계속. 진짜 키·가짜 키·섞은 키로 확인 명령을 PC 에서 돌려 봄. 이미지 빌드 확인은 다음 묶음 만들 때 | c6c2c9e0 |
| 2026-11-20 | 문서 C1 마이그레이션 번호, README 풀기 명령 | 문서만: CLAUDE.md·README·migration README 를 V39/다음 V40 으로, CLAUDE.md 에 M2·M3·L1 규칙 추가, README 풀기 명령 옵션. 그 뒤 같은 날 V39 를 삭제해 다시 V38/다음 V39(아래 L1 다시 줄) | 61ac1e49 |
| 2026-11-20 | 문서 A1 지웠다는 두 파일이 git 에 남음 | 고침(사용자 확인): `docs/security/todoList.md`·`docs/developer/developer-handbook.html` 삭제 커밋. 옛 `developer-guide.md:99` 의 handbook 링크는 그 문서가 더는 갱신하지 않는 옛 판이라 그대로 | c1a0cf34 |
| 2026-11-20 | 문서 A2, B1~B5, C2~C9 | 문서만, 코드와 대조해 고침: DEPLOY 4장 root 접속이 막힌 서버의 옮기기(일반 계정 → `sudo -i` → `mv`·`chown root:root`), 허용 목록(CLAUDE.md·SECURITY.md), 감사 GET 대상, 백업 실패 메일은 인사관리자만(DEPLOY·policy-overview), 휴직 종류 5종은 V38 적용 때, CLAUDE.md 휴직 묶음·작업 목록, 암호화 19칸(CLAUDE.md·SECURITY.md)과 분류 표 V38 줄, SECURITY 휴직 세션 끊기, README 구조·자동 작업·공휴일 조건, 포상 결재 메뉴 위치 | 793739b5 |
| 2026-11-20 | L1 다시: 휴직 상한 모두 10년, 시작일 위쪽 끝 | 고침(사용자 결정): 한 건 절대 상한은 어떤 종류든 10년, 종류 최대 기간은 다시 일 1~3650·개월 1~120(비우면 10년). 시작일은 오늘 + 10년까지(직원 신청·인사 직접 등록·승인 때 다시 보기·새 신청 미리보기, "휴직 시작일은 YYYY-MM-DD까지(오늘부터 10년) 입력할 수 있습니다."): 겹치지 않는 1일짜리 결재 대기를 9999년까지 끝없이 만들어 결재자에게 알림·메일을 쏟는 것(위 L1 의 ❓)을 막는다. 날짜 9999-12-31 까지·날짜 넘침 400 은 그대로. V39 는 어디에도 적용된 적이 없어 삭제(V38 제약 1~3650 이 맞음), 다음 마이그레이션은 다시 V39. 정책·휴직 결정 기록·확인서·체크리스트·CLAUDE.md·README 반영 | 69f7259a |
| 2026-11-20 | 의존성: 개발용 `glob`·`minimatch`·`workbox-build` (npm audit Moderate 3) | 고침(사용자 결정: 업데이트 해도 됨): `npm audit fix` 는 `workbox-build` 가 `glob ^11` 을 고정해 풀지 못해, `frontend/package.json` 에 `overrides: { glob: ^14.0.6 }`(minimatch 11.0.9 가 따라옴). `workbox-build` 는 `globSync(패턴, {cwd, follow, ignore})` 만 써서 glob 14 와 맞고, 빌드 전후 서비스 워커 미리 받기 목록 7개가 같다. 남은 `zod` 3→4·`react-router` 6→7 은 큰 버전 변경이라 따로(5장 판단 그대로) | 92be6ef6 |
| 2026-11-20 | 고친 뒤 코드·문서 대조 | 문서만: 영역별 두 갈래로 코드와 대조해 고침. 사용 안내서(사원·인사·팀장)의 휴직 상한 인용 문구·"제한 없음"·시작일 오늘 + 10년·결재 대기 휴직의 휴가 막기, 정책 요약·확인서의 같은 내용과 2월 29일 경계, 복원의 다른 키 거절(정책 요약·DEPLOY·체크리스트 S-06), SECURITY(M3·L4·L6·L9·L10·npm), CLAUDE.md(L4·L9·L10), README. 개발자 문서에 남은 것은 위 "개발자 문서 세션에 전할 것" | 7f95e8f7 |
| 2026-11-20 | 개발자 문서 대조 반영 | 문서만(사용자 요청: 개발자 문서는 이 세션이, 사용 안내서는 다른 세션이): `developer-reference.html` 의 M3(3-2·3-3·3-5·3-10 풀기 명령·권한 확인·옛 묶음 바로잡기), L10(1-4), L1(종류 칸·기본 종류·기간 규칙 표와 순서·승인·연장·오류 코드·`DateTimeException`), L5(8 장 `plan`), L2(6-7), M2(6-6), L4(이벤트 로그), L3(10-2), 3-13-48~51(권한 멈춤·상위 폴더·uid 10001·끊긴 DB 만들기) | de11f6f1 |

## 부록 A. 엔드포인트 권한 요약

줄임말: **HR** = `HR_ADMIN`·`SYSTEM_ADMIN`, **팀장+** = `TEAM_LEAD` 이상, **SYS** = 시스템 관리자만, **로그인** = `/api/**` authenticated 만. 위치는 `backend/src/main/java/com/company/leave/` 아래.

| 영역 | 경로(요약) | 권한 | 범위 검사 |
|---|---|---|---|
| 휴직(신규) | GET `/api/absences/me`, `/impact/me`, POST `/` | 로그인 | 본인 id 만, DTO 에 직원 id 칸 없음(`absence/LeaveOfAbsenceController.java:49,55,65`) |
| | POST `/{id}/withdraw` | 로그인 | 소유자(`LeaveOfAbsenceService.java:197`) |
| | GET `/pending`, `/pending/count`, `/{id}/impact`, POST `/{id}/approve`·`reject`, GET `/` | 팀장+ | `canDecide`·LeadScope(`:243, :269, :321-332, :500, :881-894`) |
| | GET `/impact`, POST `/register`, `/{id}/end-date`, `/{id}/cancel` | HR | 서비스 `requireHr` 재확인, 관리 계정·퇴사자 제외(`:774-781`) |
| 휴직 종류(신규) | GET / 쓰기 | 로그인 / HR | — |
| 휴가 신청 | 신청·묶음·미리보기·내 목록·내 잔액 | 로그인 | 본인(요청에 직원 id 칸 없음) |
| | `/register`, `/batch/register` | HR | `isHrApprover` 재확인(`LeaveRequestService.java:269`) |
| | 목록·대기·승인·반려·취소 결재 | 팀장+ | LeadScope, `requireApprover` → `canDecide` |
| | `/{id}/cancel` | 로그인 | 소유자 또는 HR, `force` 는 HR 만 |
| | `/balances/{employeeId}` | 팀장+ | `assertCanViewEmployeeData`(`:872-883`) |
| 휴가 관리·촉진·종류·정책·규정 | 조회 / 쓰기 | 로그인 / HR | — |
| 사용자 | 목록·상세 | 팀장+ | LeadScope, 범위 밖 404 |
| | 등록·수정·퇴사·복직·비밀번호·내보내기·가져오기 | HR | SYSTEM_ADMIN 부여 금지, 관리 계정 권한 고정, 본인 권한 변경·퇴사 금지 |
| | `me/profile`, `me/password`, `me/mail-cc` | 로그인 | 본인 |
| 부서·팀 | 부서 조회 / 쓰기·팀장 지정 | 로그인 / HR | 팀장 지정 검사 |
| | 팀 구성원·설정 / 동료 | 팀장+ / 로그인 | 맡은 부서 / 소속 부서 |
| 캘린더·공휴일 | 일정 조회 / 쓰기, 공휴일 조회 / 동기화 | 로그인 / 팀장+, 로그인 / HR | `isVisible`, `canEdit` |
| 대시보드·리포트 | 내 대시보드 / 관리 대시보드·리포트 엑셀 | 로그인 / 팀장+ | `ReportScopeService` |
| 포상 | 항목·설정 조회, 신청·내 목록·철회 / 나머지 | 로그인 / HR | 소유자 |
| 백업 | 목록·생성·설정 / 삭제·확인·복원·내려받기 | HR / SYS | 파일 이름 규칙 |
| 자동화·직급·이벤트 로그 | 전부 | HR | — |
| 인증 | 로그인·csrf·재설정 / 로그아웃·me / 처음 계정 | 공개 / 로그인 / SYS | IP 제한, 토큰 |
| 알림·실시간·라이선스 | 알림·실시간 / 라이선스 | 로그인 / 공개 | 본인(id 를 받는 경로 없음), 직원당 연결 10개 |

`@PreAuthorize` 가 없는 경로는 모두 본인 id 만 쓰는 경로이거나 공용 설정 조회다.
