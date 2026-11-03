# OWASP ZAP Active Scan (2026-11-03)

- 날짜: 2026-11-03
- 대상: testenv(http://localhost:8088, prod 프로필 jar)
- 번호(Z1, Z2 …)는 이 문서 안의 번호다
- 확인: 단위 테스트와 testenv 재검사(아래 "검사 기록" 3차)로 확인했다

## 결정·진행

| # | 결정 | 상태 |
|---|---|---|
| Z1 | 한 줄 칸에 줄바꿈·탭 같은 제어 문자를 받지 않는다(400, 칸 이름이 든 안내). 리포트 엑셀은 이미 저장된 옛 값의 제어 문자를 시트 이름에서 빼고 만든다(DB 값은 그대로). 2026-11-03 사용자: 미뤘던 칸도 같이 막는다 | 고침 `0f8036a`, 남은 칸 `fabcbcc` |
| Z2 | 400이어야 할 요청 형식 오류 두 가지(이름 없는 주소 조건, 빈 상태 값)를 500 대신 400·정상 목록으로. 다른 목록 조건의 빈 값도 "조건 없음"으로 | 고침 `a406897`, 남은 목록 조건(c) `e4f46bf` |
| Z3 | 메일 STARTTLS 를 켠 곳(운영 compose)에서는 "꼭" 쓴다: 암호화가 안 되면 평문으로 보내지 않고 발송 실패. 로컬·testenv 는 그대로 끔 | 고침 `9e6fe95` |
| Z4 | CSP 에 `form-action 'self'` 를 더한다(ZAP 중간 "CSP: Failure to Define Directive with No Fallback") | 고침 `0271e8c` |
| Z5 | XSRF-TOKEN 쿠키에 SameSite=Lax(ZAP 낮음 "Cookie without SameSite Attribute"). HttpOnly 는 의도대로 없음 | 고침 `761c556` |
| Z6 | 엑셀 업로드를 5MB 까지 메모리에서만 다뤄 디스크 임시 파일을 만들지 않는다 | 고침 `cc10e25` |
| - | 오탐·의도·운영 항목은 고치지 않는다(아래 "하지 않음") | 안 함 |

## Z1. 한 줄 칸의 제어 문자 → 리포트 엑셀 500

- **상황**: ZAP 이 `PUT /api/employees/{id}` 의 `name` 에 "\r\n" 을 넣었고 그대로 저장됐다. 그 뒤 연차현황표 엑셀
  (`POST /api/reports/leave-usage/export`)이 계속 500 이었다.
  `IllegalStateException: Illegal character (0xd) found in sheet name`(`XSSFWorkbook.setPrintArea` ← `LeaveReportService.page`).
- **원인**: 직원 시트 이름 "이름_팀"을 만드는 POI `WorkbookUtil.createSafeSheetName` 은 `/ \ ? * [ ] :` 만 바꾸고 제어 문자는
  남긴다. 요청 값 검사는 `@NotBlank @Size` 뿐이라 제어 문자를 막지 않았다. 본인 프로필(`PUT /api/employees/me/profile`)도 같아서
  일반 사원이 HR 리포트를 망가뜨릴 수 있었다.
- **조치**
  - `common/validation/SingleLine`(+ `SingleLineValidator`): `Character.isISOControl`(0x00–0x1F, 0x7F–0x9F)이 하나라도 있으면
    거절, null 은 통과. 보이는 역슬래시 "\t" 두 글자·한글·띄어쓰기는 받는다.
    문구 "{칸 이름}에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다."
  - 붙인 칸(모두 화면에서 한 줄 입력): 직원 등록·수정·본인 프로필의 이름·전화번호, 부서명(추가·수정), 직급명, 휴가 종류 이름
    (추가·수정), 일반 포상 항목 이름, 경조사·공가 규정 이름, 일정 제목(단건·여러 날짜), 일정 안내 메일 제목.
  - 붙이지 않은 칸: 여러 줄이 정상인 칸(휴가·포상 사유, 일정 내용, 안내 메일 본문).
  - 2026-11-03 사용자 결정으로 더 붙인 칸(처음에 판단을 미뤘던 것): 금지 기간 명칭(`BlackoutRequest`·`BlackoutsRequest`),
    장기근속 포상 명칭(`AwardRuleRequest`), 휴가 종류 코드(`LeaveTypeDtos.Create.code`), 포상 항목 설명
    (`AwardDtos.ItemRequest.description`). 모두 화면에서 한 줄 입력이다. 선택 칸(장기근속 포상 명칭·포상 항목 설명)은 비워도 된다.
  - `GlobalExceptionHandler`: 이 검사에 걸리면 칸 이름이 든 문장을 `error.message` 로 보인다(화면은 message 만 띄운다).
    다른 검사 오류는 예전처럼 "입력값이 올바르지 않습니다."이고 칸별 문구는 `details` 에 있다.
  - 사용자 엑셀 일괄 등록: 셀 안 줄바꿈(Alt+Enter)·탭은 "2행: 이름에는 줄바꿈이나 탭 같은 … 쓸 수 없습니다."로 알린다
    (전에는 길이 오류와 같은 "이름이 비어 있거나 100자를 넘습니다"로 나올 뻔했다).
  - `LeaveReportService.uniqueSheetName`: `createSafeSheetName` 전에 제어 문자를 지운다. 이미 DB 에 든 옛 값이 있어도 파일이
    만들어진다. DB 값은 바꾸지 않는다.
- **함께 살펴본 곳**
  - 엑셀 시트 이름: 직원 이름·부서명이 들어가는 곳은 리포트 직원 시트뿐이다(요약 시트는 연도, 사용자 엑셀은 "사용자").
  - 내려받기 파일 이름(Content-Disposition): 리포트·사용자 엑셀은 고정 이름+연도, 백업은 이름 규칙(정규식)을 통과한 파일만.
    사용자 값이 들어가지 않는다.
  - 메일 제목·머리글: 받는 사람은 이메일 주소만(이름을 표시 이름으로 넣지 않음). 휴가·일정 메일 제목은 한글 머리말이 붙어
    Jakarta Mail 이 통째로 인코딩한다(CR·LF 가 `=0D=0A` 로). 영문만 쓴 일정 안내 메일 제목도 Jakarta Mail 2.1 이 줄바꿈 뒤에
    빈칸을 넣어 머리글 이어 쓰기로 만들어 새 머리글(Bcc 등)이 생기지 않았다(scratchpad 에서 MimeMessage 로 확인). 그래도 이상한
    제목이 나가지 않게 일정 안내 메일 제목에도 검사를 붙였다.

## Z2. 400이어야 할 요청이 500

- **상황**: ZAP 이 보낸 요청 중 두 가지가 `GlobalExceptionHandler.handleUnexpected`("Unhandled exception")로 가 500 이었다.
- **(a) 이름 없는 주소 조건 `?=abc`(25건)**
  - 원인: Tomcat 11 은 조건을 못 읽으면 `request.getParameter*` 를 처음 부를 때
    `org.apache.tomcat.util.http.InvalidParameterException`(IllegalStateException 의 하위)을 감싸지 않고 던진다.
    Spring 의 `@RequestParam` 처리도 그대로 넘겨서 전체 처리기로 갔다.
  - 조치: `handleBadRequest`(400 `INVALID_INPUT`, "요청 값이 올바르지 않습니다. 입력을 확인해 주세요.")가 이 예외를 받는다.
    다른 예외에 싸여 오면 `handleUnexpected` 가 원인을 따라가 같은 400 으로 보낸다. 새 ErrorCode 는 만들지 않았다.
- **(b) `GET /api/awards?status=`(빈 값)**
  - 원인: 빈 값이 null 로 바뀌어 `Set<AwardStatus>` 에 들어가고, `AwardService.list` 의 `EnumSet.copyOf` 가 NPE.
  - 조치: null 을 걸러 내고, 남는 것이 없으면 전부(`EnumSet.allOf`).
  - 같은 꼴: `GET /api/leave/promotion/targets?departmentIds=` 도 `LeavePromotionService.targets` 의 `Set.copyOf` 에서 NPE 라
    null 을 걸러 냈다(남는 부서가 없으면 부서 조건 없음).
  - 덧붙임: MockMvc 로 같은 요청을 보내 보니 하나뿐인 `?status=` 는 Spring 이 빈 집합으로 바꿔 원래부터 "전부"였다. NPE 는
    `?status=PENDING&status=`(→ [PENDING, null])나 `?status=,`(→ [null])처럼 빈 값이 섞일 때 났다.
- **(c) 다른 목록 조건의 빈 값(열린 항목이던 것)**
  - 확인한 동작(고치기 전, MockMvc 로 서비스에 넘어간 값을 잡아 봄): `GET /api/leave-requests` 는
    `?statuses=PENDING&statuses=&departmentIds=3&departmentIds=` → 상태 [PENDING, null]·부서 [3, null],
    `?statuses=,&departmentIds=,` → [null]·[null, null]. `GET /api/employees?departmentIds=,` 도 [null]. 이 값이 그대로 `IN` 조건이
    되어 [null] 은 아무것도 맞지 않는 빈 목록(조건이 없을 때의 "전부"와 다름)이었다. 500 이 날 자리는 없었다.
  - 조치: `common/web/RequestParams` 로 두 컨트롤러가 null 을 빼고 넘긴다. 남는 것이 없으면 빈 목록 = 조건 없음(전부)으로,
    주소에 조건이 없을 때와 같다(`LeaveRequestSearch`·`EmployeeRepositoryImpl` 은 원래 빈 목록을 조건 없음으로 읽는다).
    `RequestParamsTest` 가 실제 컨트롤러로 확인한다.

## Z3. 메일 STARTTLS 가 "켬"이지만 "꼭"은 아님

- **상황**: ZAP 은 웹만 검사해 메일 구간은 보지 못한다. 법·규정 점검(2026-10-30)에서 따로 남긴 항목이다. `application.yml` 기본은
  `MAIL_STARTTLS:false`(로컬 개발용), 운영 `docker-compose.prod.yml` 은 `MAIL_STARTTLS:-true` 라 운영은 이미 켜져 있었다.
- **문제**: `mail.smtp.starttls.enable=true` 는 "서버가 주면 쓴다"는 뜻이다. 서버가 STARTTLS 를 안 주거나 중간에서 그 응답을
  지우면(다운그레이드) 경고 없이 평문으로 보낸다. 메일에는 엑셀 비밀번호·비밀번호 재설정 링크·직원 이름이 들어 있다.
- **조치**: `mail.smtp.starttls.required: ${MAIL_STARTTLS_REQUIRED:${MAIL_STARTTLS:false}}`. 따로 정하지 않으면 켬을 따라가
  운영은 "꼭", 로컬·testenv(mailpit 은 STARTTLS 미지원)는 지금과 같다. 운영 compose 는 `.env` 로 바꿀 수 있게
  `MAIL_STARTTLS_REQUIRED` 를 넘긴다(비우면 `MAIL_STARTTLS`). DEPLOY.md 6-1-1 에 변수와 "회사 SMTP 가 STARTTLS 를 지원하는지
  배포 전 확인" 안내를 넣었다. 설정 해석은 `MailStartTlsSettingTest`, compose 해석은 `docker compose config` 로 확인했다.
- ❓ 회사 SMTP 가 STARTTLS 를 지원하는지는 배포 전에 메일 담당자에게 확인한다(지원하지 않으면 메일이 나가지 않는다).

## Z4. CSP 에 form-action 이 없음

- **상황**: ZAP 중간 "CSP: Failure to Define Directive with No Fallback". CSP 는 있었지만 `form-action` 이 없었다.
- **문제**: `form-action` 은 `default-src 'self'` 가 대신 정해 주지 않는 지시어다. 화면에 form 이 끼워 넣어지면 입력(비밀번호 등)을
  다른 사이트로 보낼 수 있다.
- **조치**: `SecurityConfig.CONTENT_SECURITY_POLICY` 끝에 `form-action 'self'`. 화면의 `<form>`(로그인·비밀번호·검색·직급
  추가(PositionTab)·팀원 검색(TeamMembersTab) 등)은 모두 `action` 없이 `onSubmit` 에서 `preventDefault`(react-hook-form 은
  `handleSubmit`)로 막고 API 를 부르는 것을 확인했다. 같은 출처라 막혀도 깨지지 않는다. `SecurityConfigHeadersTest` 가
  지시어를 확인한다. SECURITY.md 6장에 CSP 지시어를 적었다.

## Z5. XSRF-TOKEN 쿠키에 SameSite 없음

- **상황**: ZAP 낮음 "Cookie without SameSite Attribute"(XSRF-TOKEN). 세션 쿠키 `SESSION` 은 이미 SameSite=Lax 였다.
- **조치**: `SecurityConfig.xsrfCookieRepository()` 가 `CookieCsrfTokenRepository.withHttpOnlyFalse()` 에
  `setCookieCustomizer(c -> c.sameSite("Lax"))` 를 더한다. Secure 는 예전처럼 HTTPS 요청일 때만(운영은 Caddy 뒤 HTTPS 로 보임).
  `SecurityConfigHeadersTest` 는 Tomcat 쿠키 처리기(`Rfc6265CookieProcessor`)가 실제로 쓰는 Set-Cookie 글자로
  SameSite=Lax·HttpOnly 없음·Secure 를 확인한다(MockHttpServletResponse 의 머리글은 SameSite 를 빼고 적는다).
- 함께 나온 ZAP "Cookie No HttpOnly Flag"(XSRF-TOKEN)는 고치지 않는다(아래 "하지 않음").

## Z6. 엑셀 업로드 임시 파일

- **상황**: `spring.servlet.multipart.file-size-threshold` 가 기본 0 이라 올린 파일은 모두 디스크 임시 폴더(Tomcat 작업 폴더)에
  쓰였다가 요청이 끝나면 지워진다. 직원 엑셀 업로드에는 이름·이메일·전화번호가 들어 있어, 처리 중 서버가 갑자기 꺼지면 남을 수 있다.
- **조치**: `file-size-threshold: 5MB`(파일 한도 `max-file-size` 와 같음). 받을 수 있는 파일은 메모리에서만 다룬다. 엑셀을 읽는
  POI(`new XSSFWorkbook(InputStream)`)도 메모리에서 풀고 임시 파일을 만들지 않는다. 5MB 를 넘는 파일은 원래대로 거절된다
  (거절되기 전 넘는 부분은 잠깐 디스크에 쓰일 수 있다). `MultipartTempFileSettingTest` 가 두 값이 같은지 확인한다.
  SECURITY.md 6장(요청 크기 제한)에 적었다. DEPLOY.md 에는 업로드 설정 설명이 없어 고치지 않았다.

## 하지 않음 (오탐·의도·운영 항목)

| ZAP 알림 | 판단 | 이유 |
|---|---|---|
| 경로 추적(Path Traversal), `PUT /api/employees/{id}` | 오탐 | `{id}` 는 숫자(Long)로만 받아 파일 경로에 쓰이지 않는다. 응답이 달라진 것은 다른 id·형식 오류 때문 |
| JSON 응답의 XSS(Reflected/Persistent) | 오탐 | 응답은 `application/json` 이고, 화면(React)은 글자를 이스케이프해 그린다. 프론트에 `innerHTML`·`dangerouslySetInnerHTML` 이 없다. 메일 HTML 은 `MailLayout` 이 이스케이프한다 |
| XSRF-TOKEN 쿠키에 HttpOnly 없음 | 의도 | SPA 방식 CSRF: 화면(axios)이 쿠키 값을 읽어 `X-XSRF-TOKEN` 헤더로 보내야 한다. 다른 사이트의 스크립트는 이 쿠키를 읽을 수 없어 헤더를 만들 수 없다. 세션 쿠키 `SESSION` 은 HttpOnly |
| CSP `style-src 'unsafe-inline'` | 그대로 | UI 라이브러리(Radix·shadcn)가 위치·크기를 인라인 style 로 쓴다. 스크립트는 `script-src 'self'` 로 막혀 있어 인라인 style 만으로는 스크립트를 실행할 수 없다 |
| Private IP Disclosure | 의도·testenv | 이벤트 로그가 접속 IP 를 보여 주는 기능이다(인사관리자·시스템 관리자만). testenv 에서는 도커 망 IP(172.x)가 보인다 |
| Spring Actuator `/actuator/health` 공개 | 그대로 | `{"status":"UP"}` 만 준다(세부 정보 끔). 컨테이너 상태 확인(healthcheck)용. `info` 는 빈 값 |
| HTTP Only Site(HTTPS 없음) | 운영 항목 | testenv 는 DEPLOY.md 방식 B(평문 HTTP)다. 배포 때 HTTPS(Caddy 자동 인증서 또는 회사 인증서)로 연다. 운영 항목은 2026-10-13 부터 보류 중 |
| SQL 인젝션(부울), `GET /api/audit-logs` 의 `order` | 오탐 | `order` 는 SQL 에 들어가지 않는다: `"asc".equalsIgnoreCase(order)` 로 참/거짓만 만들고 정렬은 JPA `Sort.by(방향, "createdAt")` 가 한다(asc 가 아니면 모두 최신순). 검사 중에는 ZAP 요청마다 이벤트 로그가 새로 쌓여 두 번 조회한 결과가 달랐을 뿐이다. 검사 뒤 `desc`·`desc AND 1=1 -- `·`desc OR 1=1 -- ` 세 응답이 같음을 확인했다(3차) |
| 참고(Informational) 항목 | 그대로 | 현대 웹앱(SPA) 감지, 사용자 입력 반영 가능성, 캐시 지시어, 세션 관리 응답 확인 등. 위험 판단 없음 |

## 검사 기록

| 차수 | 시각 | 결과 |
|---|---|---|
| 1차 | 2026-11-03 10:15 | Default Policy, 요청 7,392건. 알림 높음 1·중간 4·낮음 7·참고 6 종류, 서버 500 33건(제어 문자 7, 이름 없는 주소 조건 25, 빈 상태 값 1). Z1~Z6 의 출발점 |
| 2차 | 2026-11-03 11:20 | 무효: 로그인 세션이 붙지 않은 채 돌았다(익명 세션 106개, 변경 요청 0건). 고치지 않은 항목까지 사라져 비교에 쓰지 않는다 |
| 3차 | 2026-11-03 11:34 | Z1~Z6 반영 jar(main 78eb3ec), testenv 는 ZAP 전 덤프로 되돌린 뒤 재빌드. 로그인 상태 유지 확인(admin 세션 11:28~11:32, PUT 162·POST 141·엑셀 내보내기 301건 처리). 서버 ERROR 0건. "CSP: Failure to Define Directive" 사라짐, SameSite 는 응답 머리글로 직접 확인(`XSRF-TOKEN=…; Path=/; SameSite=Lax`). 남은 알림은 위 "하지 않음" 표뿐이고 새로 나온 SQL 인젝션은 오탐 |

- ZAP 이 다시 볼 기회가 없어 3차에 나오지 않은 알림(CSP style-src, 쿠키 HttpOnly, Private IP)은 고쳐진 것이 아니다. 브라우저가 첫
  화면과 쿠키를 이미 갖고 있어 해당 응답이 다시 오지 않았다. 설정은 위 표 그대로다.
- 다시 돌릴 때: ZAP HTTP Sessions 에서 예전 세션을 지우고 새로 로그인한 세션 하나만 Set Active 한다. 로그인 화면 창은 닫는다
  (10분 무입력 자동 로그아웃이 검사 세션까지 끝낸다).

## ZAP 이 보지 못하는 것 (따로 점검)

- ❓ 로그인 주소(`/api/auth/login`·비밀번호 찾기)는 로그인 차단(5번 실패 시 15분) 때문에 검사에서 뺐다. 로그인 쪽 점검은 따로
  남아 있다.
- ❓ 접속기록: 누가 언제 무엇을 봤는지(조회 기록)와 보관 기간은 ZAP 이 판단하지 못한다. 지금 이벤트 로그는 변경·로그인·엑셀
  내려받기·메일 발송을 남기고 단순 조회는 남기지 않는다. 회사(개인정보 담당)가 정할 일이라 확인이 필요하다.

## ❓ 열린 항목

- 해결(2026-11-03 사용자: 같이 막는다): 검사를 미뤘던 칸(금지 기간 명칭, 장기근속 포상 명칭, 휴가 종류 코드, 포상 항목 설명)에도
  붙였다. Z1 조치 참고.
- 해결: 다른 목록 조건의 빈 값(`GET /api/leave-requests?statuses=`·`departmentIds=`, `GET /api/employees?departmentIds=`).
  Z2 (c) 참고.
- 해결: ZAP 이 testenv 에 넣은 제어 문자 이름은 3차 전에 ZAP 전 덤프(2026-11-02 10:51)로 되돌려 지웠다(-Reset 없이). 운영에는
  이런 값이 없다.
