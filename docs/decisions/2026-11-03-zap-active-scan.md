# OWASP ZAP Active Scan (2026-11-03)

- 날짜: 2026-11-03
- 대상: testenv(http://localhost:8088, prod 프로필 jar)
- 번호(Z1, Z2 …)는 이 문서 안의 번호다
- 확인: Docker 없는 단위 테스트로만 확인했다. testenv 에서 ZAP 을 다시 돌려 보지는 않았다

## 결정·진행

| # | 결정 | 상태 |
|---|---|---|
| Z1 | 한 줄 칸에 줄바꿈·탭 같은 제어 문자를 받지 않는다(400, 칸 이름이 든 안내). 리포트 엑셀은 이미 저장된 옛 값의 제어 문자를 시트 이름에서 빼고 만든다(DB 값은 그대로) | 고침 `0f8036a` |
| Z2 | 400이어야 할 요청 형식 오류 두 가지(이름 없는 주소 조건, 빈 상태 값)를 500 대신 400·정상 목록으로 | 고침 `a406897`, 남은 목록 조건(c)은 `fix/zap-remaining` |
| Z3 | 메일 STARTTLS 를 켠 곳(운영 compose)에서는 "꼭" 쓴다: 암호화가 안 되면 평문으로 보내지 않고 발송 실패. 로컬·testenv 는 그대로 끔 | 고침(이 문서와 같은 커밋) |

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

## ❓ 열린 항목

- 해결(2026-11-03 사용자: 같이 막는다): 검사를 미뤘던 칸(금지 기간 명칭, 장기근속 포상 명칭, 휴가 종류 코드, 포상 항목 설명)에도
  붙였다. Z1 조치 참고.
- 해결: 다른 목록 조건의 빈 값(`GET /api/leave-requests?statuses=`·`departmentIds=`, `GET /api/employees?departmentIds=`).
  Z2 (c) 참고.
- ❓ 이미 DB 에 제어 문자가 든 값(ZAP 이 넣은 testenv 직원 이름 등)은 그대로다. 화면에서 그 직원을 수정하려면 이름을 고쳐야
  저장된다. testenv 는 -Reset 으로 지울지, 그대로 둘지.
