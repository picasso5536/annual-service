# 문서 대조와 취약점 점검 (2026-11-10)

- 작성: 2026-11-10
- 기준 코드: `main` `b6ebc8d4` (커밋된 것만 봤다)
- 한 일: ① 문서가 말하는 것과 코드가 맞는지 대조 ② 코드·설정·배포 파일의 취약점 점검
- 방법: 코드와 문서를 읽기만 했다. 테스트·도커·서버 요청은 하지 않았고, 비밀 파일은 열지 않았다. 고친 것은 없다.
- 번호(D·M·L)는 이 문서 안에서만 쓰는 번호다. 예전 점검 문서의 H1·M1 과는 다른 것이다.
- 나눠 본 방식: 9갈래(문서 5, 취약점 4)로 나눠 읽은 뒤, 올라온 항목 가운데 M 3건 전부와 D·L 의 주요 항목을 코드 줄로 다시 확인했다.
  항목마다 "확인"에 쓴 방법을 적었다. 다시 확인하지 못한 것은 "아마"·"추측"으로 표시했다.

## 1. 요약

| 종류 | 건수 | 한 줄 |
|---|---|---|
| 문서 어긋남 (D) | 29 | 규칙·권한 숫자가 틀린 곳은 적고, 화면 위치·문구가 옛것으로 남은 곳이 대부분 |
| 취약점 높음 (H) | 0 | 없음 |
| 취약점 중간 (M) | 3 | 아래 "가장 급한 3건" |
| 취약점 낮음 (L) | 16 | 그중 4건은 "추측"(실제로 보내 봐야 확인됨) |

**가장 급한 3건**

1. **M1 팀장이 "전 직원 공지"를 보낼 수 있다.** 팀장이 화면이 아니라 API 를 직접 불러 일정을 등록하면서 "안내(notice)" 칸을 빼면,
   참석 대상은 팀원 1명인데 알림과 메일은 재직자 전원에게 간다. 10월 28일에 "팀장은 맡은 팀에게만"으로 정한 규칙의 빈틈이다.
2. **M2 내 비밀번호 변경이 서버를 느리게 만들 수 있다.** 비밀번호를 비교하는 무거운 계산을 하는 동안 DB 연결을 붙잡고 있다.
   사원 한 명이 같은 요청을 한꺼번에 많이 보내면 다른 사람의 요청이 밀린다. 로그인에서 고쳤던 문제(10월 14일 M1)와 같은 꼴이 여기 남아 있다.
3. **M3 시크릿 암호화 스크립트를 다시 돌리면 개인정보 키가 새 값으로 덮인다.** 배포 문서대로 평문을 지운 뒤 `secrets-encrypt.sh` 를 한 번 더
   돌리면, 묻지도 않고 새 키를 만들어 암호문을 덮어쓴다. 옛 키가 사라지면 DB 의 개인정보를 다시는 풀 수 없다. 지금은 이 스크립트를 쓰지 않지만
   문서에 "권장" 절차로 적혀 있다.

---

## 2. 1부: 문서 어긋남

"맞아 보이는 쪽"이 코드인 항목은 문서를 고치면 되고, 판단이 필요한 항목은 따로 적었다.

### 2-1. 개발자 문서 `docs/developer/developer-reference.html`

이 문서는 "개발자 문서 작성" 세션이 맡는다. 아래는 그 세션에 전달할 내용이다.

| # | 문서가 말하는 것 | 코드의 실제 |
|---|---|---|
| D1 | 3512줄(14장 13번): 공휴일 동기화와 촉진 서비스가 한국 시각 `Clock` 대신 JVM 기본 시간대의 `LocalDate.now()` 를 쓴다 | 둘 다 이미 한국 시각 `Clock` 을 쓴다. `HolidaySyncService.java:51,60,131-134`, `LeavePromotionService.java:73,82,149`. 인자 없는 `LocalDate.now()` 는 0건. 이 주의 항목은 지워야 한다 |
| D2 | 2076줄: 기본 데이터(관리자·정책·휴가 종류·공휴일)를 모두 `CoreDataInitializer` 가 넣는다 | `CoreDataInitializer.java:44-73` 은 최상위 부서와 admin 만 만든다. 정책·휴가 종류·규정·공휴일은 `LeaveDataInitializer.java:43-85`. 같은 문서 865~870줄은 맞게 적혀 있다 |
| D3 | 1737줄 칸 표: `spring_session.session_id` 에 "중복 불가(UQ)" 표시가 없다. 1587줄 그림에는 있다 | `V1__baseline.sql` 에 고유 인덱스 `spring_session_ix1` 이 있다. 그림 쪽이 맞다 |
| D4 | 1203줄: DB 구조를 바꾼 뒤 옛 jar 만 되돌리면 "기동에 실패한다" | 칸·표를 추가만 한 경우에는 옛 jar 가 검사를 통과해 켜질 수 있다(`application.yml:29` `ddl-auto: validate` 는 "엔티티에 있는 칸이 DB 에 없을 때"만 멈춘다). 같은 문서 1104줄의 "켜지지 않거나, 켜져도 저장할 때 오류" 가 더 정확하다. 확신도: 아마(실행 안 함) |

- 확인: D1 은 두 파일에서 `now(` 를 검색하고 생성자를 읽었다. D2 는 두 초기화 클래스 전체를 읽었다. D3 은 마이그레이션 DDL 과 문서 두 곳을 비교했다.
- 덧붙임: 2161·2199·2223·2270·2285·2290줄의 로그인 차단 안내는 "15분" 숫자만 다른 것이 아니다. 문서는
  "너무 많은 로그인 요청이 들어왔습니다 … (15분)"처럼 **남은 시간을 알려 준다**고 적었는데, 지금 코드의 문장은
  "로그인 시도가 너무 많습니다. 나중에 다시 시도해주세요."이고 시간을 보여 주지 않는다(`AuthService.java:190-192`).
  이미 아는 어긋남(6장)이지만, 숫자만 바꾸면 안 되고 문장과 설명을 함께 바꿔야 한다.
- 조심: 2241줄 "내 비밀번호 변경 5회 뒤 **15분** 잠금"은 코드와 맞다(`EmployeeService.java` `PASSWORD_LOCK`). 로그인 차단과 다른 값이니
  15→10 으로 한꺼번에 바꿀 때 건드리면 안 된다.
- 맞았던 것(큰 주제): 필터 순서와 응답 코드, CSP 문자열 전체, 암호화 대상 칸 18개(글자 16 + 날짜 2), 마이그레이션 V1~V36 과 표 25개·칸 247개,
  오류 코드 63개, 9장 API 표의 주소·권한 전부, 백업·복원 8단계, 환경변수 이름과 기본값, 설치 스크립트 설명.
- 옛 판: `developer-guide.md` 와 `topics/*.md` 는 대조하지 않았다.

### 2-2. 사용자 안내서 `docs/user/`

| # | 안내서가 말하는 것 | 코드의 실제 |
|---|---|---|
| D5 | `hr-admin-guide.html:809-812` (12-2 자동화): 자동화 탭에서 "자동 발송 켜기"와 발송 시기를 정한다 | 그 스위치는 "촉진 · 미사용" 탭의 "자동 설정" 칸에 있다(`PromotionAutoSettings.tsx:122`). 자동화 탭에는 작업 목록과 링크만 있다(`AutomationTab.tsx:41-57`). 11월 6일에 옮겼다 |
| D6 | `hr-admin-guide.html:383`: 인사관리자가 "내 휴가"에서 자기 휴가를 취소하면 "사원과 같이 취소 요청이 된다" | 인사관리자는 본인 결재 대상이라 시작 전 취소가 **바로 확정**된다(`LeaveRequestService.java:984-986`, `:1442-1445`). 강제 취소 창과의 진짜 차이는 "시작한 휴가도 되는지"와 "사유 필수"다 |
| D7 | `team-lead-guide.html:308,316` (1-3): "보이는 범위"에 캘린더를 넣고, 아래 팀장에게는 위 부서 사람의 휴가가 "보이지 않는다" | 결재함·팀·리포트는 맞다. **캘린더는 다르다.** 승인된 휴가는 전 직원에게 보인다(`LeaveRequestService.java:2182-2199` 가 휴가 일정을 "전체" 범위로 저장, `CalendarService.java:573-584`). 사원 안내서 8-1·8-2(`employee-guide.html:680,696`)는 "모든 휴가가 보인다"고 적어 두 안내서가 서로 다르다 |
| D8 | `hr-admin-guide.html:299`: 인사관리자의 신청 창에는 "결재 담당: 본인 승인 가능(자가 승인)"으로 나온다 | 인사관리자 소속 부서(나 그 위)에 다른 팀장이 있으면 "결재 담당: 팀장 ○○○님"으로 나온다(`LeaveRequestService.java:466-474`). 실제 처리는 그래도 바로 승인이다. 화면 문구와 실제 처리가 다른 것이라 코드 쪽도 살펴볼 만하다. 확신도: 아마(화면은 못 봄) |
| D9 | `hr-admin-guide.html:531` "팀장을 바꿀까요?", `:688` 카드 제목 "금지 기간과 겹치는 휴가 처리" | 기존 팀장을 다른 사람으로 바꿀 때는 "팀장을 교체할까요?"(`DepartmentPage.tsx:690`). 카드 제목은 "사용 금지 기간을 등록할 때 겹치는 기존 휴가"(`PolicyPage.tsx:406`). 작은 문구 차이 |

- 확인: 안내서 줄을 직접 읽고(태그를 벗겨), 화면 문구는 `frontend/src` 검색, 규칙은 서비스 코드와 테스트 이름
  (`LeaveRequestServiceCancelTest` "인사관리자 본인의 승인 휴가 취소는 … 바로 확정된다")으로 봤다.
- 맞았던 것: 팀장 안내서 1-3 의 나머지 줄(결재 요청, 결재 가능, 내 휴가 결재자), 겹침·취소·병가·경조사 규칙, 로그인 5회, 비밀번호 규칙,
  엑셀 비밀번호, 메뉴와 권한, 화면 문구 약 200개.

### 2-3. 휴가 규칙 `docs/policy/policy-overview.md`

| # | 문서가 말하는 것 | 코드의 실제 |
|---|---|---|
| D10 | 167줄: 예시와 오류 문구가 "오전 반차(09:00~14:00)" 기준 | 반차는 정오로만 나눈다(`LeaveTimes.java:33`). 문구도 "오전 반차(12:00 전)". 같은 문서 101줄은 정오 기준으로 맞게 적혀 있다. 실제 차이: 오전 반차 + 12:00~14:00 시간차는 문서 예시로는 겹치지만 코드는 허용한다 |
| D11 | 156줄·301줄: 참조 메일 제목이 "휴가 승인 안내", "휴가 등록 안내" | 참조 메일 제목은 늘 "[연차관리] ○○님의 일정 (날짜)"(`LeaveMailTemplates.java:447-468`). 같은 문서 323줄이 지금 것이다 |
| D12 | 269줄: 자동 승인 묶음은 "메일은 묶음 한 통" | 날짜마다 한 통이고 둘째부터 "RE:" 답장(`LeaveMailTemplates.java:472-474` 주석). 같은 문서 154~156줄과 서로 다르다. 확신도: 아마(발송 경로를 끝까지는 안 따라감) |
| D13 | 332줄: 촉진 자동 발송은 "자동화 탭에서 끄고 켠다" | D5 와 같다. 촉진 · 미사용 › 자동 설정 |
| D14 | 302줄: 강제 등록은 "겹침·잔액 … 신청과 같다" | 잔액이 모자라도 막지 않고 확인 문구만 돌려준다(`LeaveRequestService.java:369-380`). 같은 문서 84~86줄과 서로 다르다 |
| D15 | 24줄 "바꿀 수 없음"(1년 미만 월 1일), 180줄 "스위치 없앰"(다음 기간 예약) | 화면에는 칸이 없지만 **서버는 그 칸을 받는다**(`PolicyDtos.java:103,120`). 인사관리자가 API 로 직접 보내면 바뀐다. 문서를 "화면에 없음"으로 고칠지, 서버가 그 칸을 무시하게 할지 결정이 필요하다 |
| D16 | 35줄에 없는 규칙, 132줄 "생일 반차는 1년에 1회다" | 11월 6일에 생긴 저장 규칙(기본 연차가 상한보다 크면 거부, `PolicyService.java:50-55`)이 문서에 없다. 생일 반차는 기본 데이터에 없고 관리자가 직접 넣어야 한다(`LeaveDataInitializer.java:75-82`). 작은 것 |

- 확인: 문서 줄을 직접 읽고 `LeaveTimes`, `PolicyDtos`, 화면 파일(`PolicyPage.tsx` 에 해당 스위치 없음)을 봤다.
- 맞았던 것: 결재 흐름 전체, 겹침, 연속 사용 한도, 병가 조건, 공가·경조사, 취소, 금지 기간, 포상, 부여·소멸, 암호화 칸, 엑셀 내보내기, 계정·보안 숫자.

### 2-4. 운영 문서

| # | 문서가 말하는 것 | 실제 파일 |
|---|---|---|
| D17 | `DEPLOY.md:157,162,163` 메일 표 기본값: `MAIL_HOST` = localhost, `MAIL_STARTTLS_REQUIRED` = "`MAIL_STARTTLS` 와 같음", `MAIL_FROM` = no-reply@annual-leave.local | 운영 compose 는 `smtp.gmail.com`, **늘 `true`**, `no-reply@mlsoft.com`(`docker-compose.prod.yml:56,62,63`). `.env` 에 `MAIL_STARTTLS=false` 만 적으면 "꼭 암호화"는 켜진 채라 메일이 안 나갈 수 있다(발송 결과는 추측) |
| D18 | `DEPLOY.md:87,126`, `README.md:86`, `SECURITY.md:70`: 패키지에 `.env.prod.example` 이 있고 복사해 쓴다 | 저장소가 추적하지 않는 파일이다(`.gitignore:24`, 규칙상 커밋 금지). 새 작업 폴더에서 `scripts/package-deploy.ps1:32` 는 이 파일이 없어 멈춘다 |
| D19 | `SECURITY.md:96`, `README.md:97`: 자동 로그아웃 시간은 환경변수 `SESSION_TIMEOUT` 으로 바꾼다 | 운영 compose 가 이 변수를 컨테이너에 넘기지 않는다(`docker-compose.prod.yml:42-64` 에 없음). `.env` 에 적어도 안 바뀐다 |
| D20 | `SECURITY.md:67-70` 시크릿 3개, `:72,167` `.env` 는 `chmod 600` | 시크릿은 `data_key` 까지 4개(`docker-compose.prod.yml:117-118`). `.env` 권한을 바꾸는 단계는 스크립트에도 절차에도 없다(`install.sh:239` 는 복사만) |
| D21 | `README.md:89` "Caddy 가 정적 파일을 처리", `:73` "한 사람은 권한을 하나만", `:152` 옛 개발자 문서 링크, `:147-150` "V2 부터 추가" | Caddy 는 전부 백엔드로 넘긴다(`frontend/Caddyfile:15`). 권한은 여러 개 가질 수 있다(같은 README 96줄). 마이그레이션은 V36 까지 |
| D22 | `DEPLOY.md:176,333` "정책 › 백업", `:85-90` 패키지 그림, `:95` "비대화형", `:104` 등 개인 PC 경로 | 메뉴 이름은 "시스템 설정"(`AppLayout.tsx:88`). 패키지에는 `DEPLOY.md` 가 맨 위에 들어가고 시크릿 스크립트 2개도 들어간다(`package-deploy.ps1:33-41`). `install.sh:254` 는 기동할지 묻는다 |
| D23 | `testenv/README.md:10-15`: 열리는 주소는 앱과 메일 "두 주소" | DB 도 `127.0.0.1:15432` 로 열린다(`testenv/docker-compose.yml:29`) |
| D24 | `backend/Dockerfile.source` 주석: compose 에 이 파일만 지정하면 된다 | 이미지는 Gradle 8.11 인데 프로젝트는 9.8.0 이고, 프론트 폴더와 `settings.gradle.kts` 를 복사하지 않는다. 지금은 빌드가 안 될 것으로 본다. 확신도: 아마(돌려 보지 않음) |
| D25 | `CLAUDE.md`: "`EncodedPathRejectFilter` 가 첫째, `RequestBodyLimitFilter` 가 둘째", "`MAIL_STARTTLS_REQUIRED` 는 따로 정하지 않으면 `MAIL_STARTTLS` 를 따른다" | 필터 3개(인코딩 거부·라이선스·점검)가 같은 순위라 셋 사이 순서는 정해져 있지 않다(개발자 문서 712줄이 맞게 적음). STARTTLS 는 앱 기본값으로는 맞지만 운영 compose 에서는 D17 처럼 늘 `true` |

- 확인: `docker-compose.prod.yml`, `frontend/Caddyfile`, `DEPLOY.md` 150~165줄을 직접 읽었고, `git check-ignore`·`git ls-files` 결과를 봤다.
- README·DEPLOY 등 md 문서는 개발자 문서를 마친 뒤 고치기로 한 것으로 안다. 여기서는 목록만 남긴다.

### 2-5. 기능 체크리스트 `docs/testing/`

`functional-test-checklist.md` = 1차, `functional-test-checklist-2026-10-23.md` = 2차.

| # | 체크리스트가 말하는 것 | 코드의 실제 |
|---|---|---|
| D26 | 1차 A-09(30줄) "10번 틀리기"; L-09(69줄) 위에 팀장 없는 팀장은 "바로 자동 승인"; H-09(84줄) 옛 리포트 양식; H-07(82줄) 내보낸 엑셀을 고쳐 바로 등록 | 5번(`LoginAttemptService.java:34`). 본인 결재는 최상위 부서 팀장과 인사관리자만이고 나머지는 결재 대기(`LeaveRequestService.java:1285-1295`). 파일 이름·양식이 바뀌었고 비밀번호·사유가 필수. 비밀번호 걸린 파일은 등록이 거부된다 |
| D27 | 2차 M-04(67줄) 참조 메일 제목; P-02(125줄) "포상 관리에서 승인"; TA-07(240줄) 정백엔드가 개발팀원; LS-02(192줄) 팀장으로 사용자 관리 화면 확인; R-01(108줄) "첫 탭이 팀 현황" | D11 과 같음. 승인은 결재함 › 포상 결재. 정백엔드는 플랫폼파트원(`testenv/seed.ps1:92`). 팀장에게는 사용자 관리 메뉴가 없다(`App.tsx:70-72`). 첫 탭은 "연차현황표" |
| D28 | 옛 말·옛 이름: "마이너스 허용", "철회" 단추(휴가), "재입사", "동료에게 종류 숨기기", "사용 금지 기간" 탭, 팀장 일정의 "범위" 방식 | 화면은 "연차 당겨쓰기 허용", "취소", "복원", "동료에게 휴가 종류 비공개", "블랙아웃", 참석 대상 고르기 |

- 주의: main 작업 폴더의 1차 체크리스트에는 커밋 안 된 수정(316줄)이 있다. 위 항목 일부는 이미 고치는 중일 수 있다. 여기는 커밋된 내용 기준이다.

### 2-6. 결정 문서 `docs/decisions/`

| # | 문서가 말하는 것 | 코드의 실제 |
|---|---|---|
| D29 | ① `2026-10-13-negative-leave-repayment.md:5,89` 당겨쓰기 한도 "보류" ② `2026-10-26-event-attendee-visibility.md:18` 일정 자동 색 "10가지" ③ `2026-10-23-department-role-mapping.md:115` "팀장 자리 비움", `:45` "부분 유니크 인덱스" ④ `2026-10-20-auto-approval-and-mail-cc.md:39` 로그 문구 "자동 승인(○○ 팀장 설정)" ⑤ 여러 문서의 "관련 문서"가 옛 개발자 문서를 가리킴 | ① 이미 구현됨(V19, 0.5~25일) ② 8가지(`CalendarService.java:642-665`) ③ 라벨은 "팀장 해제", 실제는 배제 제약(효과는 같음) ④ "자동 승인(담당자 \| 이름 (부서, 직책))" 등 ⑤ 지금 문서는 `developer-reference.html` |

- 결정 문서는 그날의 기록이라, 뒤 결정으로 바뀐 것(이월 없앰, 엑셀 양식 교체, 표 이름 변경 등)은 어긋남으로 세지 않았다.

---

## 3. 2부: 취약점

### 중간 (M)

#### M1. 팀장이 안내 없이 일정을 등록하면 전 직원에게 알림·메일이 간다

- **위치**: `calendar/CalendarService.java:200`, `:416-419`, `notification/AnnouncementMessenger.java:79-99,178-198`.
  들어오는 곳: `calendar/CalendarController.java:60`(등록), `:69`(묶음 등록), `:77`(수정), `:87`(삭제)
- **누가**: 팀장(부서 하나만 맡아도 됨). 화면이 아니라 API 를 직접 부른다.
- **어떻게**
  1. `POST /api/calendar/events` 에 제목, 날짜, 참석 대상(자기 팀원 1명)만 넣고 `scope` 와 `notice` 는 뺀다.
  2. 참석 대상 검사(`authorizeAttendees`, 694줄)는 "맡은 팀 사람인가"만 봐서 통과한다.
  3. 범위가 없으면 일정이 "전체" 범위로 저장된다(200줄).
  4. `notice` 가 없으면 "예전 방식 요청"으로 보고 **범위 전체에** 알림과 자동 메일을 보낸다(416~419줄). 범위가 "전체"라 재직자 전원이 받는다.
  - 묶음 등록은 한 번에 최대 31통, 수정·삭제도 `notice` 를 빼면 같은 길이다.
- **결과**: 팀장이 고른 제목(200자)이 "전체 일정 추가" 알림과 회사 서식 메일로 전 직원에게 간다. 정작 그 일정은 참석 대상 1명에게만 보여서,
  받은 사람은 캘린더에서 확인할 수도 없다. 제목만 넣을 수 있고 본문은 못 넣는다.
- **이미 막는 장치**: 팀장 이상만 호출(`@PreAuthorize`). 화면은 늘 `notice` 를 보내서 화면으로는 안 생긴다(`EventForm.tsx:85-114`).
  메일 받는 사람 검사(10월 28일 M4)는 `notice.sendMail` 일 때만 돈다(`validateNotice`, 442줄). 이벤트 로그에는 "일정 등록"으로 남는다.
- **확인**: ① 컨트롤러 → `save` → `announce` → `event` → `audience` → `deliver` 를 줄 단위로 따라감 ② `validateNotice` 가 `notice == null` 이면
  바로 돌아가는 것을 확인 ③ DTO 주석(`CalendarDtos.java:193-197`)이 "notice 비우면 예전처럼 범위 전체에 알림·자동 메일"이라고 적혀 있음
  ④ "팀장 + 범위 없음 + notice 없음" 조합을 보는 테스트가 없음. 실제 요청은 보내지 않았다.
- **상황**: 일정 요청에는 새 방식(참석 대상 + 안내)과 예전 방식(범위)이 함께 남아 있다.
- **문제**: 두 방식을 섞으면 "참석 대상은 맡은 팀, 알림은 전 직원"이 된다. 팀장은 맡은 팀에게만 알린다는 규칙을 벗어난다.
- **권장**: `notice` 가 없고 참석 대상이 있으면 참석 대상에게만 알리거나, 범위 없는 요청은 `notice` 를 꼭 받는다. 수정·삭제도 같은 기준으로.

#### M2. 내 비밀번호 변경이 무거운 계산 동안 DB 연결을 붙잡는다

- **위치**: `employee/EmployeeService.java:288-312` (`changeMyPassword`), 주소 `PATCH /api/employees/me/password`
- **누가**: 로그인한 사원 누구나
- **어떻게**
  1. 현재 비밀번호는 맞게, 새 비밀번호는 **같은 값**으로 넣은 요청을 한꺼번에 수백 개씩 계속 보낸다.
  2. 요청마다 `@Transactional`(288줄)로 DB 연결을 잡은 채 비밀번호 비교(BCrypt, 298줄)를 한다. 이 비교는 일부러 느리게 만든 계산이다.
  3. 비밀번호가 맞으니 실패 횟수는 지워지고(305줄), "현재와 다른 비밀번호를 입력하세요"(307줄)로 끝난다. 잠기지도 않고 비밀번호도 안 바뀌어 끝없이 되풀이된다.
- **결과**: 운영 DB 연결은 20개뿐이다(`application-prod.yml`). 계산 중인 요청이 연결을 다 쥐면 다른 사람의 요청이 연결을 기다린다.
  비유하면, 계산대가 20개인 가게에서 한 손님이 계산대마다 "잠깐만요"를 걸어 두는 셈이다. 요청을 멈추면 바로 풀린다.
- **이미 막는 장치**: 로그인이 필요하고 요청이 이벤트 로그에 남아 누군지 드러난다. 틀린 비밀번호는 5번에 15분 잠금이 있지만 맞는 비밀번호에는 해당 없다.
- **확인**: ① 메서드 본문에서 순서(조회 → 잠금 검사 → 비교 → 같은 값 검사)를 직접 읽음 ② 로그인과 비밀번호 찾기는 같은 이유로 트랜잭션을 뺐다는
  주석과 대조(`AuthService.java:128-132`) ③ 비밀번호 비교를 트랜잭션 안에서 사원이 부를 수 있는 곳은 여기뿐(검색).
  **실제로 얼마나 느려지는지는 재지 않았다.** 구조는 확실, 영향 크기는 아마.
- **상황**: 로그인은 10월 14일에 같은 문제를 고쳤는데, 비밀번호 변경은 그때 범위에 없었다.
- **문제**: 로그인한 사람 한 명이 모두의 속도를 떨어뜨릴 수 있다.
- **권장**: 비교와 해시 계산을 트랜잭션 밖으로 빼고 저장만 짧게 묶는다. "같은 값" 검사는 비교보다 먼저 한다.

#### M3. `secrets-encrypt.sh` 를 평문 없이 다시 돌리면 개인정보 키 암호문이 새 값으로 덮인다

- **위치**: `secrets-encrypt.sh:33-48`, 절차는 `docs/operations/DEPLOY.md:205-208` (6-3)
- **누가**: 공격자가 아니라 운영자의 실수다.
- **어떻게**
  1. DEPLOY 6-3 대로 `bash secrets-encrypt.sh` 뒤 `rm -f secrets/*` 로 평문을 지운다(문서가 권하는 순서).
  2. 나중에(시크릿 추가, 키 위치 변경 등) 평문이 없는 상태에서 `bash secrets-encrypt.sh` 를 다시 돌린다.
  3. 스크립트는 평문 파일이 없으면 **새 무작위 값을 만들어**(38줄) `secrets.enc/data_key.enc` 와 `db_password.enc` 를 묻지 않고 덮어쓴다(40~41줄).
- **결과**: 다음에 풀어서 켜면 앱이 DB 의 이름·이메일·사유 등을 풀지 못한다. DB 비밀번호도 실제 DB 와 달라진다.
  덮인 암호문의 사본이 없으면 옛 키는 되찾을 수 없다. 금고 열쇠를 새로 깎아 옛 열쇠 자리에 넣어 버리는 것과 같다.
- **이미 막는 장치**: 스크립트 주석의 "기존 secrets/data_key 를 두고 실행" 한 줄뿐이고, 코드로 막는 것은 없다.
  지금은 이 스크립트를 쓰지 않는 것으로 안다(회사 키 관리 도입 예정). 그래서 당장의 위험은 낮다.
- **확인**: ① `enc_one` 의 갈림(평문 있으면 그대로, 없으면 새로 생성)을 직접 읽음 ② `-out` 이 같은 파일을 덮는 것 확인 ③ DEPLOY 6-3 의 `rm -f secrets/*` 줄 확인. 실행은 하지 않았다.
- **상황**: 문서는 이 절차를 "선택·권장"으로 적어 두었다.
- **문제**: 문서대로 한 사람이 한 번 더 돌리면 되돌릴 수 없는 손실이 난다.
- **권장**: 암호문이 이미 있고 평문이 없으면 멈추고 알린다(먼저 복호화하라고). 쓰지 않을 스크립트라면 문서 6-3 에 "지금은 쓰지 않음"을 적는다.

### 낮음 (L)

| # | 무엇 | 위치 |
|---|---|---|
| L1 | 로그인 안 한 GET 요청마다 DB 에 세션 줄이 생길 수 있음 | `config/SecurityConfig.java:78-105` |
| L2 | 떨어진 가지의 부서를 함께 맡은 팀장이 다른 팀장의 결재·조회 범위에 들어감 | `employee/LeadScope.java:40-60` |
| L3 | 인사관리자가 admin 계정의 이름·소속·전화를 고칠 수 있음 | `employee/EmployeeService.java:151-193` |
| L4 | 엑셀 비밀번호 메일 실패 로그에 SMTP 오류 원문(받는 주소가 들어갈 수 있음) | `mail/ExportPasswordMailService.java:56` |
| L5 | 직원 엑셀 가져오기: 풀린 전체 크기에 상한이 없음 | `employee/EmployeeExcelService.java:210-228` |
| L6 | 목록 검색어의 길이·단어 수에 상한이 없음 | `common/search/SearchKeywords.java:25` |
| L7 | 리포트 엑셀 요청에 `departmentIds:[null]` 을 넣으면 500 (추측) | `report/LeaveReportService.java:877` |
| L8 | 응답 시간 차이로 가입된 이메일을 짐작할 여지 (추측) | `auth/password/PasswordResetService.java:112-122`, `auth/AuthService.java:232-262` |
| L9 | 출발 IP 가 아주 많으면 IP 기준 제한이 약해짐 (추측) | `auth/LoginAttemptService.java:104-106` |
| L10 | 서버에 셸이 있는 사람이 백엔드에 바로 붙어 접속 IP 를 속일 수 있음 (추측) | `docker-compose.prod.yml:80-81`, `application.yml:80` |
| L11 | 설치 스크립트: 시크릿 폴더 권한을 맨 끝에 좁힘, `BACKUP_DIR` 값을 검사 없이 `chown -R`, `sudo -E` 와 docker 그룹 | `install.sh:190-207`, `:226-234`, `:36,139-141` |
| L12 | 운영 문서의 명령이 흔적을 남김: 비밀번호가 셸 기록에, 덤프가 기본 권한으로 | `DEPLOY.md:187,191`, `:326` |
| L13 | 컨테이너 로그 크기 제한 없음, 이미지·빌드 도구가 고정되지 않음 | `docker-compose.prod.yml`, `frontend/Dockerfile:3`, `backend/build.gradle.kts:1-4` |
| L14 | git 기록에 남은 데모 시드 파일에 실제일 수 있는 메일 주소 | 커밋 `f6792079` ~ `6a08851e`, `scripts/seed-demo-data.sql` |
| L15 | `.gitignore` 에 엑셀·SQL 파일이 빠져 있음 | `.gitignore` |
| L16 | 운영에서 값이 없으면 개발용 주소로 떨어지는 기본값 | `application.yml:112,116` |

**L1. 로그인 안 한 GET 요청마다 세션 줄이 생길 수 있음**
- 누가·어떻게: 로그인 안 한 사람이 `GET /api/employees` 같은 요청을 (JSON 을 달라는 표시 없이) 계속 보낸다. 보안 설정에 "원래 가려던 주소 기억하기"를
  끄는 줄이 없어, 프레임워크가 401 직전에 그 주소를 세션에 적는다. 세션이 DB 에 있으니 요청마다 `spring_session` 에 줄이 생긴다.
- 결과: 로그인 없이 DB 쓰기를 계속 일으킬 수 있다. 줄은 10분 뒤 지워진다.
- 막는 장치: 세션 10분 만료와 주기적 정리. 화면(axios)은 해당 없음. POST 는 CSRF 에서 먼저 막힌다.
- 확인: ① `SecurityConfig` 에 `requestCache`·`sessionManagement` 설정이 없음(읽기 + 검색 0건) ② ZAP 2차 기록의 "익명 세션 106개"가 정황.
  세션을 만드는 부분은 프레임워크 안이라 **실제로 생기는지는 보내 봐야 안다**(7장). 확신도: 아마. 재현되면 M 으로 올릴 만하다.
- 권장: 요청 기억하기를 끈다(`NullRequestCache`). 화면은 돌아갈 주소를 `?from=` 으로 따로 다룬다.

**L2. 떨어진 가지의 부서를 함께 맡은 팀장**
- 어떻게: S 가 "본사 › W"와 "본사 › X › Z"를 함께 맡고, A 가 X 를 맡는다. S 는 Z 소속이라 A 의 범위(X 아래)에 들어간다.
  "위 사람 빼기"는 A 가 맡은 부서의 **위쪽** 부서 팀장만 빼는데(`LeadScope.java:48-58`), W 는 X 의 위가 아니라 S 가 안 빠진다.
- 결과: A 가 S 의 휴가를 승인·반려하고 잔액·사용자 정보·리포트를 본다. S 의 원래 결재자(본사 팀장)와 결재자가 둘이 된다.
- 막는 장치: 결정 문서는 "여러 팀을 맡는 것은 위 부서 사람이 아래 팀을 맡는 경우뿐"이라고 가정하지만, 서버가 그 가정을 강제하지 않는다.
- 확인: `LeadScope.of` 를 직접 읽고 손으로 대입. 맡을 부서 조합을 막는 코드가 없음(검색). 확신도: 아마. Z 팀장이 X 팀장 아래인 것이 조직상 맞을 수도 있어 의도 확인이 필요하다.
- 권장: 맡을 부서를 한 줄기로만 받거나, "강제하지 않음"을 문서에 적는다.

**L3. 인사관리자가 admin 프로필을 고침**
- 어떻게: `PUT /api/employees/{admin id}` 에 권한은 그대로 두고 이름만 바꿔 보낸다.
- 결과: 그 뒤 admin 이 한 일의 이벤트 로그·메일에 바뀐 이름이 남는다.
- 막는 장치: 아이디·권한 변경, 퇴사, 재설정 메일, 팀장 지정은 막혀 있다. 수정 자체는 이벤트 로그에 남는다. 코드 주석상 의도한 범위다.
- 권장: admin 수정은 시스템 관리자만 하게 할지 결정한다.

**L4. 엑셀 비밀번호 메일 실패 로그**
- 무엇: `log.warn("[{}] 발송 실패 ({})", KIND, ex.getMessage())`. 메일 서버가 받는 주소를 거부하면 오류 원문에 그 주소가 들어가 서버 로그에 남는다.
  바로 윗줄 주석은 "받는 주소는 서버 로그에 쓰지 않는다"이고, 다른 메일 서비스 4곳은 예외 종류 이름만 쓴다.
- 확인: 파일 48~60줄을 직접 읽음. 원문에 주소가 실제로 들어가는지는 메일 서버 응답에 달렸다(아마).
- 권장: 다른 메일 서비스처럼 예외 종류만 쓴다. 비밀번호는 원문에 들어가지 않는다.

**L5. 엑셀 가져오기의 전체 크기**
- 누가: 인사관리자 이상. 한도는 항목 하나 20MB 와 압축 비율 1% 뿐이라(`EmployeeExcelService.java:211-212`), 잘 압축되는 항목을 여러 개 넣으면 합계가 수백 MB 가 될 수 있다.
- 결과: 백엔드 메모리(컨테이너 1GB)가 모자라 그때의 요청들이 실패할 수 있다. 확신도: 아마(POI 가 모든 항목을 메모리에 올린다는 것은 실행으로 확인하지 않음).
- 권장: 열기 전에 항목 수와 풀린 크기 합계를 본다.

**L6. 검색어 상한**
- 누가: 팀장 이상(`GET /api/employees`, `/api/leave-requests`), 인사관리자(`/api/audit-logs`). 사원은 못 부른다.
- 무엇: 검색어를 공백으로 나눈 단어마다 조건이 하나씩 붙는데 단어 수·길이 제한이 없다(`SearchKeywords.java:25-34`). 주소 길이(약 8KB) 안에서 단어 수천 개가 가능하다.
- 권장: 검색어 100자, 단어 10개 정도로 자른다.

**L7~L10 (추측: 실제로 보내 보지 않아 L 로 둠)**
- L7: `Set.copyOf` 는 null 이 들어 있으면 오류를 낸다(`LeaveReportService.java:877`). 다른 목록 조건은 `RequestParams.withoutNulls` 로 걸렀는데(ZAP Z2) 이 요청 본문은 빠져 있다. 권한 문제는 아니고 500 이 날 뿐이다.
- L8: 비밀번호 찾기에서 재직 계정은 응답 전에 DB 쓰기 4번, 없는 메일은 조회 1번이다. 응답 글은 같지만 걸리는 시간이 다르다. 메일당 30분에 1번, IP 당 1시간 20번 제한이 있어 표본을 모으기 어렵다.
- L9: IP 를 바꿔 가며 시도하면 IP 마다 5번씩 새로 받는다. 사내 IPv4 망이면 해당 없다. 보류 중인 "같은 IP 함께 차단"(10월 14일 M7)과 함께 정하는 편이 낫다.
- L10: 리눅스 서버 안에서는 컨테이너 주소로 백엔드 8080 에 바로 붙을 수 있고, 이때는 요청에 넣은 `X-Forwarded-For` 를 믿는다(사설망에서 온 것이라).
  **바깥(브라우저)에서는 속일 수 없다**: 80/443 만 열려 있고, Caddy 가 그 머리글을 자기가 본 주소로 다시 쓰며 `Forwarded` 는 지운다(`frontend/Caddyfile:17`).
  접속 IP 를 읽는 코드는 `getRemoteAddr()` 2곳뿐이다(`AuthService.java:137`, `AuthController.java:71`).

**L11~L13 (설치·운영)**
- L11: `install.sh` 는 `secrets` 폴더를 만들고 파일을 쓴 뒤 맨 끝에 700 으로 좁힌다(그 사이 1초쯤 열려 있음). `.env` 의 `BACKUP_DIR` 이 `/` 나 `/var` 여도
  그대로 `chown -R 10001` 한다. 실행한 사람을 docker 그룹에 넣는데, 이 그룹은 사실상 관리자 권한이다(`SECURITY.md:49` 는 "최소화"라고 적음).
- L12: `printf '%s' '<SMTP 비밀번호>' > …` 는 셸 기록에 값이 남는다(같은 일을 `install.sh:211-216` 은 편집기로 하라고 안내). 13장 cron 백업 예시는 덤프를 실행 위치에 누구나 읽을 수 있는 권한으로 만든다.
- L13: 운영 compose 에 `logging:` 이 없어 컨테이너 로그가 계속 쌓인다(서버 설정에서 따로 막았을 수는 있음). `caddy:2.8-alpine` 같은 움직이는 태그, Gradle 의존성 잠금 없음,
  쓰지 않는 ProGuard 가 모든 빌드에 올라옴, `bootJar` 가 `npm ci` 없이 그 PC 의 `node_modules` 로 빌드.

**L14. git 기록의 데모 시드 파일**
- 무엇: 11월 4일에 지운 `scripts/seed-demo-data.sql` 이 기록에는 남아 있고, 그 안에 `@gmail.com` 주소 1종이 12줄, 휴대폰 번호 꼴이 약 30줄 있다(나머지는 `example.com`·`company.com`).
- 누가: 저장소 폴더 사본을 얻은 사람. 원격 저장소는 없다(`git remote -v` 빈 값).
- 확인: `git log --diff-filter=AD` 로 추가·삭제 커밋 확인, 주소 종류별 줄 수만 세었다(값은 보지 않음).
- 권장: **그 주소와 번호가 실제 것인지 확인이 필요하다.** 가짜면 그대로 둔다. 실제면 기록에서 지울지 정한다.
- 그 밖의 기록 점검 결과: 비밀 파일(`application-secret.yml`, `.env`, 덤프, 키 파일)이 추가된 적은 없다. 개인키 블록도 없다. 기록에 있는 긴 값은 로컬 라이선스 키와 테스트용 키뿐이다.

**L15~L16**
- L15: `*.xlsx`, `*.sql`, `*.zip` 이 무시 목록에 없다. 내려받은 직원 엑셀을 저장소 폴더에 두고 한꺼번에 커밋하면 들어간다. 지금 들어간 것은 없다(`git ls-files`).
- L16: compose 없이 jar 를 직접 띄우고 `APP_ORIGIN` 을 안 주면 메일 속 링크가 `http://localhost:5173/…` 로 나가고 CORS 에 개발 주소가 열린다. 설치 실수일 때만 생기고 공격자가 얻는 것은 거의 없다.

### 참고 (항목으로 올리지 않음)

- `application-prod.yml:21-24`: `jpa…show_sql` 이 `app:` 아래로 들여쓰여 있어 적용되지 않는다. 기본값이 꺼짐이라 영향 없음(개발자 문서 14장에 이미 적혀 있음).
- 복원 중 평문 SQL 임시 파일(`.restore-*-data.sql.tmp`)이 백업 폴더에 생긴다(`RestoreService.java:310-311`). 끝나면 지우지만 도중에 서버가 죽으면 남는다. 민감도는 같은 폴더의 덤프와 같다.
- 팀장이 `GET /leave-requests/balances/{id}` 를 부르면 없는 직원은 404, 범위 밖은 403 이라 id 가 있는지 구분된다(직원 단건 조회는 둘 다 404).
- 인사관리자가 다른 인사관리자를 수정·강등·퇴사 처리할 수 있다(로그는 남음). 같은 급이라는 설계로 보았다.
- 같은 IP 에 실패가 4번 쌓인 상태에서 맞는 로그인이 들어오면, 계산하는 약 0.1초 동안 그 IP 의 다른 로그인이 429 를 받는다. 보류 중인 M7 과 같은 계열.
- 의존성: Spring Boot 4.1.1(Tomcat 11.0.26·Jackson 3.1.7/2.21.7 덮어쓰기), POI 5.4.0, axios 1.20.0, vite 6.4.5, react-router 6.30.6.
  검색한 범위에서는 모두 알려진 취약점의 "고쳐진 버전"이거나 그 뒤다. 공식 권고 페이지와 `npm audit` 으로 확인한 것은 아니다(7장).
  [Tomcat 11 보안 페이지](https://tomcat.apache.org/security-11.html), [POI CVE-2025-31672(5.4.0 에서 고침)](https://security.snyk.io/vuln/SNYK-JAVA-ORGAPACHEPOI-9685010),
  [axios 권고(1.20.0 에서 고침)](https://www.mend.io/vulnerability-database/CVE-2026-101905/), [vite CVE-2026-118662(6.4.5 에서 고침)](https://www.mend.io/vulnerability-database/CVE-2026-118662/),
  [Boot 4.1.1 과 Tomcat](https://levelup.gitconnected.com/spring-boot-4-tomcat-cve-2026-86350-52407836505e)

### 살펴봤고 괜찮았던 것

- **로그인·세션**: 접속 IP 는 헤더로 못 속임(L10 의 서버 안 경로 빼고). 횟수는 비밀번호 비교 전에 셈. 로그인 때 세션을 새로 만듦(세션 고정 없음).
  로그아웃은 모든 세션, 자동 로그아웃은 그 세션만. 퇴사하면 세션 삭제, 남은 세션도 요청마다 DB 로 다시 확인해 401. 역할이 바뀌면 다음 요청부터 새 권한.
- **비밀번호 재설정**: 토큰은 `SecureRandom` 32바이트, 해시만 저장, 30분, 한 번만, 새로 받으면 옛것 삭제, 쓰고 나면 모든 세션 종료. 링크 주소는 설정값으로만 만듦(Host 머리글 안 씀). 응답 글은 가입 여부와 무관.
- **비밀번호 규칙**: 본인 변경·재설정 모두 서버에서 검사. 직원 등록·엑셀 가져오기는 서버가 만든 임시 비밀번호(12자) + 변경 강제. 관리자 초기화는 링크 메일만.
- **권한**: 컨트롤러 23개, 주소 128개를 모두 봤다(부록). `@PreAuthorize` 가 없는 곳은 모두 "본인 것" 또는 공용 조회. 휴가·잔액·직원·포상·일정·리포트에서 id 를 바꿔 남의 것을 보거나 고치는 길은 못 찾았다.
  알림은 id 를 받는 주소가 없다. 팀장 범위("나보다 위 팀장은 뺀다")는 결재 4종·결재함·목록·잔액·사용자·팀원 현황·리포트·엑셀·대시보드에 걸려 있다(L2 의 경우만 빈틈).
  스스로 권한 올리기, 시스템 관리자 권한 주기, 본인 퇴사는 막힘. 요청에 `employeeId`·`status` 를 끼워 넣을 칸이 없다.
- **CSRF·CORS·헤더**: CSRF 예외 주소 없음. CORS 는 정한 출처만, 쿠키 불허. CSP·Referrer-Policy·Permissions-Policy 있음. 운영에서 Swagger 꺼짐.
- **주입**: SQL 은 모두 바인딩. 정렬 값은 SQL 에 안 들어감. 백업 도구는 인자 목록으로 실행, DB 비밀번호는 환경변수. 백업 파일 이름은 규칙 검사 + 폴더 확인.
- **엑셀·메일**: 내보내는 값은 모두 글자 칸(수식 실행 안 됨). 파일 이름에 사용자 값 없음. 엑셀 비밀번호는 `SecureRandom` 12자. 메일 HTML 은 모두 이스케이프. 알림 link 는 코드에 박힌 값뿐.
- **화면**: `dangerouslySetInnerHTML`·`innerHTML`·`eval` 0건. 서버에서 온 주소를 그대로 여는 곳 없음. 돌아갈 주소는 `safeReturnPath` 로 거름. 브라우저 저장소에 비밀번호·토큰 없음.
- **암호화**: AES-256-GCM, 매번 새 12바이트 nonce, 키 형식 검사, 이메일 지문은 다른 키의 HMAC. 세션은 복호화에 통과한 것만 읽음.
- **동시성**: 승인은 직원 잠금 뒤 상태·잔액·겹침을 다시 확인. 두 번 승인·승인 중 취소는 `@Version` 으로 늦은 쪽이 409. 포상·자동 승인 스위치·부여 배치도 잠금이 있음.
- **과부하**: 페이지 크기 상한, 묶음 31개, 본문 1MB, 실시간 연결 직원당 10개, 리포트 연도 2000~2100.
- **실시간**: 로그인 필요, 신호에 데이터 없음, 개인 신호는 본인에게만.
- **비밀·파일**: 비밀 파일은 모두 무시 목록에 있고 추적된 적 없음. 이 작업 폴더에 `*.log`·덤프 없음. 배포 패키지에 비밀 파일이 들어가지 않음.

---

## 4. 커밋 안 된 변경

main 작업 폴더(`C:\projects\annual-leave`)에 커밋 안 된 것이 있다. 사용자 실험이라 본문에 섞지 않았고, 손대지 않았다.

| 파일 | 내용 | 위험 |
|---|---|---|
| `LeaveBalance.java` | 손으로 쓴 `protected` 기본 생성자를 Lombok `@NoArgsConstructor(access = PROTECTED)` 로, import 를 `jakarta.persistence.*` 로 | 동작은 같다. 위험 없음 |
| `AuditAspectTest.java` | 테스트 `@DisplayName` 문구 한 줄 | 없음 |
| 1차 체크리스트, 화면 캡처 png 5개, `encryption-guide-2026-10-29.html` | 문서·그림(추적 안 됨 포함) | 캡처에 실제 직원 정보가 있으면 커밋하지 않는 편이 좋다(내용은 열어 보지 않았다) |

---

## 5. 이미 정한 것과 겹쳐서 뺀 것

- 라이선스(필터 포함), 난독화, HTTP 평문(모드 B), DB 슈퍼유저, admin 초기 비밀번호, `secrets/` 평문 보관
- Caddy 컨테이너 root 실행, pg 클라이언트 최소 버전(10월 13일 운영 항목)
- 세션 최대 수명 없음(L9, 기록만), 현재 비밀번호 5회 제한의 동시 요청 빈틈(L7, 넘김), 임시 비밀번호 유효기간 없음
- 같은 IP 함께 차단(M7, 보류), 개발 서버의 `X-Forwarded-For` 전달(L19)
- 알림·메일 양(L3·L6 넘김), 캘린더 조회 기간 상한 없음, 백업으로 디스크 채우기(L12), 넓은 금지 기간(L17)
- 본인 이름 변경(L16), 인사관리자의 본인 강제 등록·포상 본인 지급(로그 남김), admin 의 포상 신청
- 팀장이 임의 휴가 id 의 결재 대기 여부를 알 수 있음, 만든 사람은 권한이 바뀐 뒤에도 자기 일정을 지울 수 있음
- 조작된 덤프 안의 SQL(복원 파일은 서버 관리자가 폴더에 직접 넣은 것만)
- 복원·세션 만료 뒤 실시간 연결이 최대 30분 남음, `/actuator/health` 공개
- CSP `style-src 'unsafe-inline'`, XSRF-TOKEN 쿠키 HttpOnly 아님, 자동 로그아웃 10분, 이벤트 로그에 지운 대상 이름 없음
- 개인정보 암호화 범위와 남는 한계(암호문을 다른 칸으로 옮길 수 있음 등은 DB 쓰기 권한이 전제라 범위 밖)

**결정 재검토 필요**: 없음. 다만 M1 은 10월 28일 M1·M4 에서 정한 "팀장은 맡은 팀에게만"의 남은 조합이고, M2 는 10월 14일 M1(로그인)의 같은 꼴이라 그 결정들의 연장으로 보면 된다.

## 6. 이미 알고 있음

- 로그인 차단 시간 15분 → 10분(커밋 `a126b154`), 안내에서 시간이 빠짐: `policy-overview.md`, `SECURITY.md`, `README.md`, `developer-reference.html` 이 아직 15분.
  개발자 문서는 숫자 말고 차단 안내 문장도 옛것이다(2-1 덧붙임). 1차 체크리스트 A-09 와 ZAP 문서 147줄에도 "15분"이 있다.
- README 의 `SUPER_ADMIN`(지금은 `SYSTEM_ADMIN`)
- `scripts/smoke-test.ps1` 의 옛 요청 필드

## 7. 확인 못 한 것과 그 이유

| 무엇 | 이유 |
|---|---|
| M1·M2·L1·L5·L7·L8 의 실제 재현 | 서버에 요청을 보내지 않기로 해서. 아래 "보내 보면 확인되는 것" 참고 |
| Caddy 가 `X-Forwarded-For` 를 실제로 다시 쓰는지, Tomcat 이 믿는 사설망 범위 | 라이브러리 기본 동작에 대한 지식으로 판단. 실행 안 함 |
| Boot 가 정하는 나머지 라이브러리 버전(PostgreSQL 드라이버, Flyway, Hibernate, Spring Security 등)과 그 취약점 | Gradle 을 돌리지 않았고, 검색은 주요 6개만 함. `npm audit` 도 돌리지 않음 |
| 비밀 파일의 내용, 테스트용 키가 실제 키와 같은지 | 읽지 않기로 한 파일 |
| L14 의 주소·번호가 실제 것인지 | 사용자만 알 수 있음 |
| 사용자 안내서의 사진·아이콘·휴대폰 동작 | 코드의 문구만 대조 |
| 개발자 문서 8장 일부(검증 순서 ①~⑩, 겹침 표, 취소 표), 11-2 알림 표의 받는 사람 칸, 15-3 일부 | 대표 값만 확인하고 줄 단위로는 못 봄 |
| `policy-overview.md` 11·12·15장의 화면 세부, 눈으로 봐야 하는 체크리스트 항목 | 화면을 보지 않음 |
| 단위 테스트 실행 | 읽기만으로 판단했고 돌리지 않음 |

**보내 보면 확인되는 것(먼저 물어볼 것)** — 모두 testenv 에서, 데이터가 바뀌므로 허락을 받고 한다.

1. L1: 로그인 없이 `GET /api/employees` 를 한 번 보내 응답에 `Set-Cookie: SESSION=` 이 있는지 본다. (세션 줄 1개가 생긴다)
2. M1: 팀장 계정으로 `notice` 없는 일정 1건을 등록하고 mailpit 에서 받는 사람 수를 본다. (전 직원 알림·메일 1통이 생긴다)
3. M2: 같은 비밀번호 변경 요청 200개를 한꺼번에 보내며 다른 계정의 응답 시간을 잰다. (이벤트 로그 200줄이 생긴다)

---

## 8. 부록: 컨트롤러별 확인 목록

- 컨트롤러 23개, 주소 128개. `@GetMapping` 등 매핑 수를 세어 목록과 맞췄다(합계 128).
- 줄임: **HR** = 인사관리자·시스템 관리자, **팀장+** = 팀장·인사관리자·시스템 관리자, **SYS** = 시스템 관리자만, **로그인** = 로그인만 하면 됨, **공개** = 로그인 없이.
- "범위 검사"는 id 를 바꿨을 때 남의 것을 막는 코드 위치다. "–" 는 필요 없음(공용 값이거나 본인 것).
- 경로는 `backend/src/main/java/com/company/leave/` 기준이다.

**AuditController (1)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/audit-logs | HR | – |

**AuthController (8)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| POST /api/auth/login | 공개 | IP 횟수 제한 |
| POST /api/auth/logout, /idle-logout | 로그인 | 본인 세션 |
| GET /api/auth/csrf | 공개 | – |
| POST /api/auth/password-reset/request | 공개 | 요청 제한, 응답 같음 |
| POST /api/auth/password-reset/check, /confirm | 공개 | 토큰 |
| GET /api/auth/me | 로그인 | 본인 |

**AwardController (14)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/awards/items, /settings | 로그인 | – |
| POST·PUT·DELETE /api/awards/items(/{id}), PUT /settings | HR | – |
| POST /api/awards, GET /api/awards/me | 로그인 | 본인(`AwardService.java:160,181`) |
| POST /api/awards/{id}/withdraw | 로그인 | 소유자(`AwardService.java:190`) |
| GET /api/awards, POST /{id}/approve·reject·revoke, POST /grants | HR | 대상 검사(`:272-283`) |

**BackupController (9)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET·POST /api/backups, GET·PUT /settings, GET /settings/preview | HR | – |
| DELETE /api/backups/{fileName}, GET /{fileName}/check·download, POST /{fileName}/restore | SYS | 파일 이름 규칙 + 폴더 확인(`BackupService.java:274-294`) |

**AutomationController (4)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/policy/automation, /promotion/preview, /grant-time/warnings; PUT /promotion | HR | – |

**CalendarController (9)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/calendar/events, /day, /events/{id} | 로그인 | 보이는 일정만(`CalendarService.java:100,134,347`) |
| GET /api/calendar/event-scopes, /audience-options | 팀장+ | 맡은 부서(`:230`) |
| POST /api/calendar/events, /events/batch | 팀장+ | 참석 대상은 검사(`:193-197`). **알림 받는 사람은 없음 → M1** |
| PUT·DELETE /api/calendar/events/{id} | 팀장+ | 만든 사람만(`:285,327`). **안내 없을 때 M1** |

**HolidayController (2)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/holidays | 로그인 | – |
| POST /api/holidays/sync | HR | – |

**DashboardController (3)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/dashboard/me | 로그인 | 본인, 같은 부서만(`DashboardService.java:246-250`) |
| GET /api/dashboard/admin, /admin/employees | 팀장+ | `ReportScopeService.java:28-40` |

**DepartmentController (6)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/departments | 로그인 | – (이름·팀장 이름·인원 수) |
| POST, PUT /{id}, PATCH /{id}/move, DELETE /{id} | HR | – |
| PUT /api/departments/{id}/lead | HR | 본인·admin·퇴사자 검사(`EmployeeService.java:209-247`) |

**TeamController (4)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/team/members | 팀장+ | 맡은 부서 + 위 사람 제외(`TeamService.java:252-265`) |
| GET /api/team/colleagues | 로그인 | 본인 소속 부서만(`:302-310`) |
| GET·PUT /api/team/settings | 팀장+ | 맡은 부서만(`:189-197`, `:351-364`) |

**EmployeeController (11)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/employees, /{id} | 팀장+ | 범위 밖은 404(`EmployeeService.java:79-96`) |
| POST, PUT /{id}, DELETE /{id}, PATCH /{id}/reactivate·password | HR | admin 권한 고정, 본인 권한·퇴사 막음(`:157-168`, `:256-261`, `:280`). admin 프로필 수정은 됨 → L3 |
| PUT /api/employees/me/profile, PATCH /me/password | 로그인 | 본인. 비밀번호 변경 → M2 |
| POST /api/employees/export, /import | HR | 받는 사람 검사(`ProtectedExportService.java:141-161`), 권한 줄 검사(`EmployeeExcelService.java:160-163`) |

**MailCcController (3)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET·PUT /api/employees/me/mail-cc, GET /candidates | 로그인 | 본인, 대상 검사(`MailCcService.java:84-98`) |

**LeaveAdminController (2) · LeavePromotionController (2)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| POST /api/leave/admin/grant, /grant/{employeeId} | HR | – |
| GET /api/leave/promotion/targets, POST /send | HR | – |

**LeaveRequestController (18)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| POST /api/leave-requests, /batch; GET /eligibility, /eligibility/batch, /approval-route, /me, /balances/me, /balances/me/history | 로그인 | 본인(요청에 직원 id 칸이 없음) |
| POST /api/leave-requests/register, /batch/register | HR | `LeaveRequestService.java:217` |
| GET /api/leave-requests, /pending | 팀장+ | 팀장 범위 + 제외 직원(`:717-775`) |
| POST /{id}/approve, /reject, /cancel/approve, /cancel/reject | 팀장+ | 결재 권한(`:1268-1283`) |
| POST /api/leave-requests/{id}/cancel | 로그인 | 본인 또는 인사관리자(`:955-963`) |
| GET /api/leave-requests/balances/{employeeId} | 팀장+ | `:808-816` |

**LeaveTypeController (3) · PolicyController (2) · PositionController (5)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/leave-types, GET /api/policy | 로그인 | – |
| POST·PUT /api/leave-types(/{id}), PUT /api/policy | HR | – |
| GET·POST /api/positions, PUT /{id}, PUT /order, DELETE /{id} | HR | – |

**PolicyRulesController (15)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/policy/award-rules, /special-rules, /blackouts | 로그인 | – |
| award-rules·special-rules 의 POST·PUT·DELETE (6) | HR | – |
| blackouts 의 POST, POST /batch, PUT, DELETE, GET /impact, GET /impact/batch (6) | HR | – |

**LicenseController (1) · NotificationController (3) · RealtimeController (1) · ReportController (2)**

| 주소 | 권한 | 범위 검사 |
|---|---|---|
| GET /api/license | 공개 | 권한 표시만 확인(내용은 보지 않기로 함) |
| GET /api/notifications, /unread-count; POST /read-all | 로그인 | 본인(id 를 받는 주소 없음) |
| GET /api/realtime | 로그인 | 본인 연결, 직원당 10개 |
| GET /api/reports/scope, POST /leave-usage/export | 팀장+ | `ReportScopeService.java:28-40`, `LeaveReportService.java:249-254` |

- 컨트롤러가 아닌 곳: `GET /api/backups/status` 는 `MaintenanceFilter` 가 로그인 없이 "점검 중인지"만 답한다.
