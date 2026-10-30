  # 개발자 문서 — 데이터와 화면

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 15. DB 마이그레이션 (Flyway)

**DB 구조 변경 = Flyway 가 앱 시작 때 `V{번호}__설명.sql` 을 순서대로 한 번씩 적용하는 방식이다.**

- **파일**: `backend/src/main/resources/db/migration`. 개발 중 쌓인 것을 2026-10-06 `V1__baseline.sql` 로 합쳤고, 그 뒤 번호를 이어 붙인다(2026-10-27 기준 V32).
- **이미 적용된 파일은 고치지 않는다.** 바꿀 것은 새 번호로 추가한다. 새 마이그레이션은 만들기 전에 사용자에게 묻는다.
- **엔티티 검사**: `ddl-auto: validate` 라 엔티티와 표가 다르면 앱이 뜨지 않는다.
- **쓰지 않게 된 열은 지우지 않고 남긴다**: 이미 적용된 DB 가 있어 엔티티에서만 빼고 열은 둔다. 남는 열이 있어도 validate 를 통과하고, 새 행은 DB 기본값으로 채워진다. 지금 남아 있는 열:
  - `leave_policy.carry_over_enabled`·`max_carry_over_days`(이월 제거, 10장, `LeavePolicySchemaIntegrationTest`)
  - `employees.self_auto_approve_*`(본인 자동 승인 설정 제거, 11-3장, `EmployeeSchemaIntegrationTest`)
- **시드 데이터**: 관리자, 정책, 휴가 종류는 마이그레이션이 아니라 앱 시작 때 `config/init/*Initializer` 가 넣는다.

## 15-1. DB 표 목록

**DB = `public` 스키마의 표 25개(마이그레이션 기록 포함)이고, 모두 현재 코드가 읽거나 쓴다(2026-10-27 개발 DB 로 확인).** 뷰는 없고 시퀀스는 각 표의 `id` 뿐이다.

개인정보 칸 16개(직원 이메일·이름·전화, 휴가·포상 사유, 일정 제목·내용, 알림 제목·문구, 이벤트 로그 처리자·상세, 촉진 안내 메일 주소)와 세션 내용은 V33·V34 부터 TEXT 칸에 암호문(`v1:...`)으로 들어 있다. DB 도구로 열면 읽을 수 없고, SQL 로 그 칸을 찾거나 정렬하면 안 된다(5-1장).

| 묶음 | 표 | 무엇 | 장 |
|---|---|---|---|
| 조직 | `departments` | 부서 트리(`parent_id` RESTRICT: 하위가 있으면 지울 수 없음), 자동 승인 두 스위치 | 11-3, 17 |
| | `employees` | 직원. `department_id` 대표 소속(부서를 지우면 NULL), `position_id`(쓰는 직원이 있으면 직급을 지울 수 없음), 비밀번호 해시, 재직 상태. 이메일·이름·전화는 암호문, 로그인·중복 금지는 `email_hash`(지문) | 5, 5-1, 19, 23 |
| | `employee_department_roles` | 권한 줄(직원·부서·권한). 직원·부서를 지우면 함께 삭제 | 19 |
| | `positions` | 직급 목록 | 23 |
| | `employee_mail_cc` | 휴가 참조 메일 받을 사람(키 두 칸, 엔티티 없음) | 12 |
| 휴가 | `leave_types` | 휴가 종류 설정 | 11-9 |
| | `leave_requests` | 신청 한 건. 기록 일수·차감 일수·기간 몫, 상태, 경조사 규정 스냅샷(이름·일수·기준), 반차 쪽·시간차 시각, 묶음 `batch_root_id`, 예전 소멸분. 종류는 RESTRICT, 결재자·묶음 첫 건·규정은 지워지면 NULL | 11-5, 11-6 |
| | `leave_balances` | 직원·연도마다 한 행: 부여·포상·포상 사용·사용·이월·소멸, `version` | 10, 22 |
| | `leave_policy` | 정책 한 행 | 10 |
| | `special_leave_rules` | 경조사·공가 규정(종류 코드로 연결) | 11-9 |
| | `blackout_periods` | 연차 사용 금지 기간 | 11-8 |
| | `promotion_notices` | 촉진 발송 이력 | 12-1 |
| 포상 | `award_items` | 일반 포상 항목 | 22 |
| | `leave_awards` | 포상 신청·지급 기록(항목 스냅샷, 항목을 지우면 NULL), `version` | 22 |
| | `service_award_rules` | 장기근속 포상 규칙(근속 연수 → 일수) | 10-1 |
| 일정 | `holidays` | 공휴일(날짜·이름) | 9 |
| | `calendar_events` | 캘린더 일정. 휴가 일정은 `leave_request_id` 로 연결돼 신청이 지워지면 함께 삭제, 등록 일정은 제목·기간·시각·내용 | 12 |
| | `calendar_event_attendees` | 등록 일정의 참석 대상(팀 또는 사람 한 줄씩). 일정·부서·직원을 지우면 함께 삭제 | 12 |
| 알림·기록 | `notifications` | 앱 알림(종류·링크·읽음) | 12 |
| | `audit_logs` | 이벤트 로그(직원 FK 없음: 퇴사·삭제 뒤에도 남는다) | 13 |
| | `scheduled_job_runs` | 자동 작업 실행 기록(엔티티 없음, `JobRunRecorder`) | 7 |
| 로그인 | `spring_session`·`spring_session_attributes` | Spring Session JDBC 표준 표. 백업에서 뺀다(`BackupService.SESSION_TABLES`) | 1, 8 |
| | `password_reset_tokens` | 재설정 링크의 SHA-256 해시·만료 | 5 |
| 설정 | `backup_settings` | 자동 백업 cron·보관 개월 | 8 |
| | `flyway_schema_history` | 적용한 마이그레이션 | 15 |

- **직원을 지우면**: 권한 줄·잔액·신청·알림·토큰·참조·일정·포상 기록이 함께 지워진다(`ON DELETE CASCADE`). 다만 화면에는 삭제가 없고 퇴사 처리만 있어, 실제로는 일어나지 않는다. 결재자·처리자처럼 "누가"를 가리키는 칸은 `SET NULL` 이라 기록이 남는다.
- **비어 있어도 정상인 표**: 화면에서 등록해야 처음 행이 생기는 표(포상 항목·기록, 장기근속 규칙, 참석 대상, 금지 기간, 경조사 규정을 지운 경우, 메일 참조, 촉진 이력, 재설정 토큰, 백업 설정).
- **지운 표**: `employee_roles`(V20 에서 권한 줄로 대체), `one_time_tasks`(V6). 개발 DB 에도 남아 있지 않다.
- **행 수 추정치**: DB 도구의 행 수는 `pg_stat` 추정치라 0 으로 보일 수 있다. 실제 개수는 `count(*)` 로 본다.

관련 코드: `resources/db/migration/V1__baseline.sql` 과 그 뒤 마이그레이션, 각 `domain/*` 엔티티

## 16. 입력 중인 화면 보호

**입력 보호 = 서버 데이터를 고치는 화면은 입력을 따로 들고 있다가, 다른 곳에서 바뀌어도 덮어쓰지 않고 안내만 하는 방식이다.**

- **다른 곳에서 바뀌면**: 실시간 신호로 새 데이터가 와도 입력 중인 칸은 그대로 두고 "다른 곳에서 바뀜" 안내를 띄운다(`useServerForm`). 그래서 쿼리 데이터를 일반 `useEffect` 로 입력 상태에 복사하지 않는다.
- **저장하지 않고 나가면**: 메뉴 이동·뒤로 가기·로그아웃 때 "저장 / 저장 안 함 / 취소" 를 묻는다(`useUnsavedChanges`, `useBlocker` 를 쓰므로 `main.tsx` 는 `createBrowserRouter`).
- **예외**: 세션 만료·복원처럼 강제로 나가야 할 때는 묻지 않고 버린다(`discardAll()`).
- **변경 여부는 JSON 비교다**: 순서가 의미 없는 목록(예: 휴가 메일 참조의 사람 ID)은 서버 값·입력 모두 정렬해서 넣는다.

관련 코드: `lib/useServerForm.ts`, `lib/useUnsavedChanges.ts`, `components/UnsavedChangesGuard.tsx`, `components/ChangedElsewhereNotice`

변경 이력:
- 2026-10-21 BUG-L10: 휴가 메일 참조에서 순서만 달라도 "저장하지 않은 변경"으로 보였다. 정렬해서 비교하게 했다(`MailCcCard`).

## 16-1. 화면 데이터 흐름

**화면 데이터 = 서버 데이터는 TanStack Query 캐시에, 로그인 사용자와 화면 상태는 zustand 에 두고, 바뀌면 캐시를 무효화해 다시 불러오는 방식이다.** 화면이 따로 상태를 들고 서버와 맞추지 않는다.

- **API 호출**(`api/*.ts`): 도메인마다 axios 함수 묶음. 모든 호출은 `unwrap()` 으로 봉투에서 `data` 만 받는다(0-1장). 세션 쿠키·CSRF 헤더·탭 ID(`X-Client-Id`)는 `api/client.ts` 의 axios 인스턴스가 붙인다.
- **서버 데이터 = TanStack Query**(`lib/queryClient.ts`): 기본 `staleTime` 30초, 실패하면 1번 재시도, 창 포커스로는 다시 불러오지 않는다(실시간 신호가 대신한다).
  - 키는 `["도메인", 인자…]` 모양이다(`["leaveTypes"]`, `["holidays", year]`, `["dashboard", from, to]`). 도메인 이름 하나로 그 묶음을 모두 무효화할 수 있다.
  - 변경(mutation)이 끝나면 관련 키를 `invalidateQueries` 한다(예: 신청 뒤 `["myRequests"]`·`["myBalance"]`·`["dashboard"]`·`["notifications"]`). 화면 32곳이 이렇게 한다. 바로 보여야 하는 순서 변경은 `setQueryData` 로 먼저 바꾸고 실패하면 서버 값으로 되돌린다(23장 직급 순서).
  - 다른 사람·다른 탭이 바꾸면 실시간 신호(6장, `lib/useRealtime.ts`)가 `invalidateQueries()` 전체를 부르고, 지금 화면에 떠 있는 쿼리만 다시 요청된다. 0.4초 안의 신호는 한 번으로 묶는다.
  - 로그인한 사람이 바뀌면 `store/auth` 가 캐시를 비운다.
- **로그인 사용자 = zustand `store/auth.ts`**: `user`(내 정보 `Me`: 이름·부서·권한·자동 로그아웃 시간), `hasAnyRole`·`isManager`, `loadMe`(앱을 열 때)·`refreshMe`(403 뒤 권한 다시 읽기)·`login`·`logout`. 인증 정보 자체는 서버 세션에만 있고 브라우저 저장소에 두지 않는다. `localStorage` 에는 로그인 아이디, 유휴 시각(2장), 왼쪽 메뉴 묶음(업무·관리·계정)을 접어 둔 상태만 있다(`layouts/AppLayout.tsx` `NAV_GROUPS`, 묶음마다 키 따로 `annualLeave.sidebar{Work,Admin,Account}Collapsed`, 값 "1"=접음; 접어 두면 지금 보고 있는 메뉴 하나만 남김; 2026-10-28 업무·계정 추가).
  - 라우팅(`main.tsx` `createBrowserRouter`, `routes/ProtectedRoute`): 로그인 확인 전에는 로딩, 세션이 없으면 로그인으로(돌아올 주소 기억), 서버·네트워크 오류면 로그인으로 보내지 않고 "다시 시도", 권한이 없는 화면은 접근 금지 화면(대시보드로 몰래 돌리지 않음, 2026-10-22). 메뉴·버튼은 `roleIncludes`(`types/index.ts`, 권한 순서 비교)로 숨긴다.
  - 그 밖의 zustand: `store/maintenance`(점검 안내), `store/unsavedChanges`(16장).
- **입력 중 상태**: 서버 데이터를 고치는 화면은 `useServerForm` 으로 입력을 따로 들고 있어, 실시간 무효화가 입력을 덮지 않는다(16장).
- **타입**: `types/index.ts` 가 백엔드 DTO 와 같은 모양이다. 응답 DTO 를 바꾸면 여기와 그 화면을 같이 고친다. 프론트에는 테스트 러너가 없고 `npm run build`(tsc) 가 타입 검사다.
- **공통 훅·유틸**(`lib/`): 날짜 묶음 `dateSpans.ts`(11-1장), 일수·반차 문구 `leaveFormat.ts`, 부서 트리 `departmentTree.ts`, 자동 로그아웃 `useIdleLogout.ts`(2장), 메뉴·탭 정의 `pageSections.ts`.

관련 코드: `frontend/src/api/client.ts`, `lib/queryClient.ts`, `lib/useRealtime.ts`, `store/auth.ts`, `routes/ProtectedRoute.tsx`, `types/index.ts`
