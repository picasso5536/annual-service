# 개발자 문서 — 휴가 신청과 결재

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 11. 휴가 결재와 동시 처리

**결재 = 결재 권한이 있는 한 명이 승인하면 바로 확정되는 1단계 방식이다.**

- **결재 대상**: 신청자의 부서부터 위로 올라가며 처음 만나는 재직 중인 팀장이 결재한다. 인사관리자·시스템 관리자는 모든 신청을 결재할 수 있다.
- **잔액 차감 시점**: 승인할 때 차감하고, 취소가 확정되면 환원한다. 결재 대기 일수는 신청 가능 일수에서 미리 뺀다.
- **검증은 한 곳**: 신청 화면의 미리보기와 실제 신청이 같은 검증(`LeaveRequestService#plan`)을 지나서 둘이 어긋나지 않는다. 규칙을 바꿀 때는 여기를 고친다.
- **승인 검사**: 사람 승인과 자동 승인이 같은 승인 검사를 지난다. 연간 횟수·겹침·잔여·병가 조건·연차 사용 금지 기간을 다시 본다. 강제 등록은 이 검사를 거치지 않는다.
  - 겹침은 취소 요청 중인 휴가를 승인된 휴가로 본다. 신청 때의 "취소 요청 중이면 모두 막음"은 쓰지 않는다(오전 반차 취소 요청 중에 먼저 낸 오후 반차를 승인할 수 있게).
  - 금지 기간을 저장하면 그때 커밋된 결재 대기만 자동 반려되므로, 같은 때 낸 신청은 승인 검사에서 막는다.
- **동시 처리 막기**:
  - 신청과 잔액 표에 버전 번호(`@Version`, 낙관적 잠금)를 둔다.
  - 두 결재자가 같은 신청을 동시에 처리하면 늦은 쪽은 409 "이미 처리된 신청입니다. 목록을 새로고침해 주세요."(`LEAVE_NOT_PENDING`)를 받는다. 승인은 직원 잠금을 잡은 뒤 신청 상태를 DB 에서 다시 읽어 판단한다. 처음 읽은 신청은 잠금 전 값이기 때문이다.
  - 승인할 때 잔액과 겹침을 다시 검사해, 같은 날을 두 번 신청해도 두 번 차감되지 않는다.
- **직원 잠금**:
  - 신청(단건·묶음)·강제 등록·승인 트랜잭션은 앞쪽에서 그 직원 단위 잠금 `pg_advisory_xact_lock("LEAV", 직원 id)` 을 건다. 같은 직원의 신청·승인은 하나씩 처리되고, 다른 직원끼리는 서로 기다리지 않는다.
  - 잠금은 검사용 조회보다 먼저 건다. 신청·등록은 맨 앞에서, 승인은 신청 한 건을 읽어 직원을 안 다음에 건다. 미리보기는 저장하지 않으므로 잠그지 않는다.
  - 이유: 경조사 연간 횟수(예: 생일 반차 연 1회)는 "세어 본 뒤 저장" 이라, 잠금이 없으면 동시에 두 번 보낼 때 둘 다 0회로 보고 저장된다. 잔액은 `@Version` 이 막지만, 횟수는 막아 줄 행이 없다.
  - 승인할 때 횟수를 다시 센다. 그해 같은 규정의 승인·취소 요청 중 건이 횟수만큼 있으면 결재자와 상관없이 `LEAVE_SPECIAL_RULE_LIMIT` 로 막는다. 결재 대기끼리는 먼저 승인되는 건이 쓴다.
  - `employees` 행 잠금(`PESSIMISTIC_WRITE`) 대신 advisory lock 을 쓴 이유:
    - `SELECT … FOR UPDATE` 는 그 직원을 가리키는 행을 새로 넣을 때 PostgreSQL 이 거는 키 공유 잠금과도 부딪힌다. 그래서 잠금을 쥔 동안 잔액·알림 행을 넣거나 직원 정보를 고치는 다른 작업까지 기다리게 된다.
    - advisory lock 은 휴가 신청·승인끼리만 기다린다.
    - 두 정수 키라 부서 구조·사용자 생성 잠금(한 정수 키)과 겹치지 않는다.
  - 서로 기다리다 멈추는 일(데드락)이 없는 이유:
    - 이 잠금보다 먼저 잡는 잠금이 없다. 잠금 전에는 읽기만 한다.
    - 한 트랜잭션은 직원 하나만 잠근다(묶음 신청도 한 직원, 자동 승인을 켤 때의 기존 결재 처리도 건마다 따로, 11-3장).
    - 다른 작업(금지 기간 자동 반려·취소, 연차 부여, 취소 처리)은 이 잠금을 잡지 않는다.
  - 확인: 실제 PostgreSQL 테스트 4개.
    - 앞 트랜잭션이 커밋 전이면 같은 직원의 다음 신청·승인은 기다렸다가 횟수 초과로 거부된다. 미리보기는 기다리지 않는다.
    - 동시에 20번씩 보내도 신청·승인 모두 매번 하나만 성공한다.
    - 잠금을 빼면 네 테스트 모두 실패한다.
- 테스트: `LeaveRequestServiceApprovalTest`

관련 코드: `leave/LeaveRequestService`, `LeaveRequestRepository`, `common/exception/GlobalExceptionHandler`

변경 이력:
- 2026-10-20 SEC-L5: 경조사 연간 횟수를 동시 신청·단건 반복으로 넘길 수 있었고 승인 때 다시 세지 않았다. 직원 잠금과 승인 때 다시 세기를 넣었다.
- 2026-10-21 BUG-L2: 오전 반차 취소 요청 중에 먼저 낸 오후 반차를 승인할 수 없었다. 승인 때는 취소 요청 중인 휴가를 승인된 휴가로 보게 했다.
- 2026-10-21 BUG-L3: 동시 승인에서 늦은 쪽이 잠금 전 값으로 검사로 넘어가 "승인 시점 잔여 연차가 부족합니다"처럼 엉뚱한 문구를 받았다. 잠근 뒤 상태를 다시 읽게 했다.
- 2026-10-21 BUG-L4: 금지 기간을 저장하는 때 낸 신청이 결재 대기로 남아 승인될 수 있었다. 승인 검사에서 금지 기간을 보게 했다.

## 11-1. 여러 날짜 골라 신청 (묶음 신청)

**여러 날짜 신청 = 달력에서 날짜를 누를 때마다 넣고 빼고, 이어진 날짜 묶음마다 신청(일정·금지 기간) 한 건을 한 번에 저장하는 방식이다.**

- **묶는 곳은 화면**: `lib/dateSpans.ts` 가 고른 날짜를 묶음(`DateSpan`, 시작일~종료일)으로 나눈다.
  - 휴가·금지 기간은 사이에 주말·공휴일만 있으면 이어진 것으로 본다(금+월 → 한 건).
  - 일정은 바로 이어진 날만 묶는다.
  - 묶음 사이의 공휴일을 보려고 고른 날짜의 연도 공휴일을 따로 불러온다.
- **서버는 묶음 목록을 받는다**(최대 31개): 묶음마다 기존 단건 검증·저장을 그대로 돌리고, 한 트랜잭션이라 하나라도 걸리면 전부 되돌린다. 걸린 묶음은 사유 앞에 날짜를 붙인다.
  - 휴가: `POST /api/leave-requests/batch`, 강제 등록 `POST /api/leave-requests/batch/register`, 미리보기 `GET /api/leave-requests/eligibility/batch?spans=2026-10-11~2026-10-13,2026-10-15`
  - 일정: `POST /api/calendar/events/batch`
  - 금지 기간: `POST /api/policy/blackouts/batch`, 미리보기 `GET /api/policy/blackouts/impact/batch`
- **잔액은 차례로**: 신청은 앞 묶음이 결재 대기로 저장된 뒤 다음 묶음을 검사한다. 미리보기는 저장하지 않으므로 앞 묶음의 차감을 결재 대기에 더해 계산한다. 그래서 미리보기와 실제 신청 결과가 같다.
- **클릭 방식**: 그냥 클릭·Ctrl+클릭은 넣고 빼기, Shift+클릭은 마지막으로 누른 날부터 누른 날까지 넣기(`useDateSelection.ts`).
  - FullCalendar 는 Ctrl+클릭을 맥의 우클릭으로 보고 `dateClick` 을 주지 않는다. 그래서 Shift·Ctrl 이 눌린 클릭은 달력을 감싼 요소의 클릭(캡처 단계)에서 직접 처리한다.
  - 날짜는 포인터 아래 칸으로 찾는다. 여러 날짜의 배경 강조는 시작 칸 안에 그려져 DOM 으로 찾으면 시작 날짜가 나오기 때문이다(우클릭 메뉴도 같은 방식).
- **하루만 / 하나만**: 반차·시간차·반일 규정, 경조사 규정은 묶음 하나만 받는다.
- **DB 구조는 그대로**: 신청 한 건은 지금처럼 시작일~종료일이다. 결재·취소·앱 알림도 건마다 따로다.
- **메일은 한 대화**(2026-10-23, 2026-10-26 바꿈): 묶음이 둘 이상이면 신청 메일(자동 승인이면 승인 메일)은 건마다인데 첫 날짜가 대화의 첫 메일이고 나머지는 답장이다. 건마다 나중에 오는 메일도 그 대화에 답장으로 붙는다. 어느 묶음인지는 `leave_requests.batch_root_id`(V23)에 남긴다. 자세한 방식은 12장 "휴가 결재 메일 대화".
- **금지 기간 겹침**: 여러 묶음에 걸친 휴가는 한 번만 처리하고, 다시 신청하라는 안내는 어느 묶음에도 없는 근무일이 있을 때만 쓴다.
- **화면 확인 (2026-10-14)**: 복사본 DB로 데스크톱 29개·휴대폰 7개 항목을 확인했다(묶음 표시, 주말 거부, 다시 누르면 빠짐, 2건 신청, 금·월 한 건, 걸린 날짜 안내 후 아무것도 저장 안 됨, 반차 하루, 일정 2개, 금지 기간 2개, 강제 등록 2건, 내 휴가 창).

알고 둔 한계:
- 묶음 신청 한 번에 앱 알림이 묶음 수만큼(최대 31건) 생긴다(SEC-L3, 2026-10-20 사용자: 넘김). 메일은 2026-10-23부터 묶음 한 통이다.
- 인사관리자 묶음 등록(`batch/register`)은 메일도 건마다다. 한 통으로 묶을지는 사용자에게 묻는 중이다(❓, 2026-10-23).

결정 기록: `docs/decisions/2026-10-14-multi-date-selection.md`. 관련 코드: `lib/dateSpans.ts`, `features/calendar/useDateSelection.ts`, `common/dto/DateSpan`, `LeaveRequestService`

변경 이력:
- 2026-10-20: 클릭 방식을 바꿨다(그냥 클릭으로 넣고 빼기, Shift+클릭 범위).
- 2026-10-23: 묶음 신청의 메일을 묶음 한 통으로 바꿨다(예전에는 묶음 수만큼, 최대 31통). V23 `batch_root_id`.

## 11-2. 신청 가능 날짜 범위

**신청 가능 날짜 범위 = 날짜를 하루씩 세기 전에, 시작일이 오늘 이후인지와 종료일이 다음 연차 기간 끝 이전인지를 먼저 보는 방식이다.**

- **아래(과거)**: 직원 신청은 시작일이 오늘 이상이어야 한다(모든 종류, 병가 포함). 어기면 400 `LEAVE_INVALID_PERIOD` "오늘 이전 날짜는 신청할 수 없습니다. 지난 날짜는 인사관리자에게 등록을 요청하세요."
  - 인사관리자 등록(`register`, `batch/register`)은 하한이 없다. 시작일이 오늘 이전이면 승인 안내 대신 등록 전용 메일을 보낸다(12장, 2026-10-23).
  - 최소 사전 신청일은 그대로 따로 본다.
- **위(먼 미래)**: 모든 종류가 다음 연차 기간 끝까지. 어기면 400 `LEAVE_DATE_TOO_FAR`.
  - 정책의 다음 기간 예약(`next_period_reservation_enabled`)을 끄면 연차를 깎는 종류(연차·반차·시간차)만 지금 기간 끝까지. 병가·경조사·공가는 스위치와 상관없이 다음 기간 끝까지.
  - 화면에서는 이 스위치를 뺐다(2026-10-28 사용자 결정: 다음 기간 날짜를 몇 달 앞서 신청하는 건 자연스럽고, 끌 이유가 없다). 서버는 값(기본 켜짐)을 계속 읽고, 정책 저장은 받은 값을 그대로 돌려보낸다.
  - 인사관리자 등록은 늘 다음 기간 끝까지.
  - 입사일이 없는 직원은 연차를 깎는 종류에만 건다(달력 연도 기간). DB 에서 `hire_date` 가 NOT NULL 이라 실제로는 생기지 않는다.
- **왜 맨 앞인가**: 범위를 하루씩 센 뒤에 보면 "~ 9999-12-31" 같은 신청이 거부되기 전에 수억 일을 센다. 그래서 `plan()` 에서 기간 형식 검사 바로 다음, 공휴일 조회·일수 계산보다 먼저 본다.
- **미리보기 = 실제 신청**: 검사가 `plan()` 안에 있어 미리보기(`eligibility`, `eligibility/batch`)와 신청(단건·묶음)이 같은 문구로 막힌다. 묶음은 걸린 날짜를 앞에 붙인다("10/16: 오늘 이전 날짜는…").
  - 미리보기는 `plan()` 전에 "지금 잔여"(시작일이 속한 기간)를 센다. 시작일이 신청할 수 있는 마지막 날(다음 기간 끝, `lastBookableDay`)보다 뒤면 오늘 기간으로 센다(`previewBasis`). 예전에는 +999999999년 시작일로 기간을 세다 연도가 넘쳐 `DateTimeException` 500 이 났다(실제 신청은 400, 2026-10-28 보안 점검 L1). 시작일만 준 종류 확인도 같다.
- **확인 (2026-10-20, 사본 DB)**:
  - 병가 2026-10-21~9999-12-31, ~+999999-12-31 신청: 28~50ms 만에 400, 저장된 신청 수 그대로.
  - 어제·1900-01-02: 미리보기와 신청이 같은 안내로 막힘. 오늘·다음 기간 마지막 날(2027-11-23)은 저장됨, 하루 넘기면 막힘.
  - 예약 끔: 연차는 지금 기간 끝(2026-11-23)에서, 공가는 다음 기간 끝까지 됨.
  - 관리자 등록 지난 날짜(2026-10-02): 승인으로 저장.
  - 직원 "휴가 신청" 창에서 지난 날짜를 고르면 날짜 아래에 위 안내가 빨간 글씨로 보이고 신청 버튼이 꺼진다.
- 테스트: `LeaveRequestServiceDateRangeTest`

알고 둔 한계:
- **"오늘"의 기준이 섞여 있다.** 위 끝은 기간 계산(`LeavePeriodCalculator`)이 주입한 `Clock` 으로 정하지만, 아래 끝(오늘 이전 거절)·최소 사전 신청일·자동 승인의 날짜 판단(11-3장)은 `LeaveRequestService` 의 `LocalDate.now()` 다. 기본 시간대를 Asia/Seoul 로 고정해 두어 운영 동작은 같다. 다만 고정 시계 테스트로는 위 끝만 날짜 경계를 옮길 수 있고, 아래 끝은 옮길 수 없다. 맞추려면 `LeaveRequestService` 에도 같은 `Clock` 을 넣는다.

결정 기록: `docs/decisions/2026-10-20-leave-date-range.md`. 관련 코드: `LeaveRequestService`, `accrual/LeavePeriodCalculator`

변경 이력:
- 2026-10-20 SEC-M5: 범위 검사가 하루씩 센 뒤에 있었고, 연차를 깎지 않는 종류는 아예 건너뛰었다. 그래서 병가 "~ 9999-12-31" 이 결재 대기로 저장돼 결재함 경고·공휴일 재계산이 그 기간을 매번 돌았고, "+999999년" 은 거부되기 전에 수억 일을 셌다. 검사를 맨 앞으로 옮기고 모든 종류에 걸었다.
- 2026-10-28 보안 점검 L1: 미리보기(단건·묶음·시작일만)가 시작일 +999999999년에서 500 이었다. 잔여를 셀 날짜를 신청 가능 범위 안으로 두어(`previewBasis`) 실제 신청과 같은 문구로 막힌다. 테스트 `LeaveRequestServiceDateRangeTest`(고치기 전 코드로 돌리면 3건 `DateTimeException`, 고친 뒤 통과).

## 11-3. 자동 승인 (팀 설정)

**자동 승인 = 결재자가 켠 설정에 따라 신청·취소를 저장하는 트랜잭션 안에서 결재자 이름으로 바로 승인하는 방식이다.**

- **설정 위치(V17)**: `departments.auto_approve_requests`·`auto_approve_cancellations`(부서), 기본 `FALSE`. 설정은 부서마다만 있다. 위로 끝까지 결재 팀장이 없는 신청은 최상위 부서(팀장 공석)의 설정을 따르고, 인사관리자·시스템 관리자가 그 스위치를 다룬다(11-11장, 2026-10-28). 꺼져 있으면 인사관리자가 결재함에서 직접 결재한다.
- **어느 설정을 따르나**(판단은 한 곳, `LeaveRequestService#autoApprovalOf`):
  - 스스로 결재할 수밖에 없는 사람(인사관리자·시스템 관리자, 최상위 부서 팀장. 최상위가 아닌 부서의 팀장은 위에 팀장이 없어도 들지 않는다, 11-7장 L8)의 본인 신청은 **설정과 상관없이 늘 자동**이다(신청·취소 모두, 승인자 본인). 수동이면 자기가 신청하고 자기가 결재해야 해서다. 위에 팀장이 있는 부서의 인사관리자도 인사관리자라 여기에 든다.
  - 그 밖은 결재자 찾기와 같은 규칙: 결재 팀장이 있으면 그 팀장을 찾은 부서의 설정(`AutoApproval.of`), 없으면 신청자 소속의 맨 위 부서 설정(`AutoApproval.vacantTop`, 결재자 `null`, 11-11장). 소속 부서가 없을 때만 자동 승인 없음(`AutoApproval.NONE`).
  - 직속 부서 팀장의 설정이 꺼져 있으면 상위 팀장이 켜 두었어도 결재 대기다. 결재함 범위·결재 권한은 바뀌지 않아 상위 팀장·인사관리자도 지금처럼 결재한다.
  - `leave_requests.auto_approved` 는 "결재자의 마지막 처리가 자동이었는지"(승인·취소 요청 중이면 승인, 취소면 취소)다. 사람이 처리하면 `false` 로 돌아간다.
- **승인 검사와 반영을 나눔**: 승인은 검사(바꾸는 것 없음) → 반영(차감·상태·캘린더) 두 단계다. 자동 승인은 검사에서 `BusinessException` 이 나면 잡아서 결재 대기로 두고 평소 결재 요청을 보낸다. 같은 클래스 안 호출이라 트랜잭션이 rollback-only 가 되지 않고, 검사 전에는 아무것도 바꾸지 않아 반쯤 처리되지 않는다.
  - 신청 검사(`plan`)가 결재 대기까지 세므로 보통은 승인 검사도 통과한다. 걸리는 것은 그 사이 상태가 바뀐 드문 경우의 안전장치다.
- **취소**: 본인의 시작 전 승인 휴가이고 취소 스위치가 켜져 있으면 바로 취소를 확정한다(잔액 환원·예전 병가 소멸분 환원, 캘린더 삭제, `CANCELLED` + `auto_approved`).
- **켜는 순간**: 팀 설정 저장에서 꺼짐→켜짐이 된 스위치마다 대상(신청 스위치는 결재 대기, 취소 스위치는 취소 요청)을 고르고, 건마다 따로 자동 처리한다.
  - 설정 저장을 먼저 커밋한다. 처리 트랜잭션이 새 설정을 읽어야 해서다.
  - 건마다 별도 트랜잭션: 한 건이 실패(검사 걸림, 동시 결재 `@Version` 충돌)해도 나머지는 처리된다.
  - 각 트랜잭션은 그 신청의 직원 잠금(11장) 하나만 잡는다. 잠근 뒤 상태와 적용 설정을 다시 보고, 그 사이 처리됐거나 다른 스위치를 따르면 건너뛴다. 저장 트랜잭션은 잠금을 잡지 않고 이미 끝났으므로 서로 기다리다 멈추지 않는다.
  - 본인 결재 대상은 부서 설정과 관계없으므로 건너뛴다.
  - 시작일이 오늘 전인 결재 대기도 다른 건과 같이 자동 승인한다(2026-10-26 사용자 결정: 팀장이 결재함에서 직접 승인할 수 있으므로. 예전에는 자동 취소). `processWaiting(…, expirePast=false)`. 기한 경과 자동 취소(`expirePending`, `LEAVE_EXPIRED`)는 기동 때 본인 결재 처리에만 남았다.
  - 새 신청은 오늘 이전 날짜를 받지 않으므로(11-2장) 날짜가 지난 신청이 자동 승인되는 길은 켜는 순간뿐이다.
  - **켜기 전 안내**: 팀 설정 응답의 부서마다 `waitingRequests`·`waitingCancellations`(`LeaveRequestService.waitingFor`, 처리할 때와 같은 기준: 이 스위치를 따르는 결재 대기 전부, 취소는 시작 전만. 이미 켜진 스위치는 빈 목록)를 주고, 화면(`TeamSettingsTab`)이 켜는 스위치의 목록을 확인 창에 "· 이름 · 종류 · 날짜 (일수)"로 보여 준다(15건 넘으면 "외 N건").
  - 시작일이 오늘 이전·오늘인 휴가의 취소 요청은 확정하지 않고 남긴다("이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다."). 본인 취소의 자동 승인도 시작 전만 된다.
  - 저장 응답: `approved`·`expired`·`cancelled`·`leftPending`·`leftReasons`.
- **기동 때 한 번**(`OwnApprovalStartup`): 본인 결재 규칙이 생기기 전에 남은 본인 결재 대기·취소 요청을 건마다 처리한다. 날짜 지난 신청은 자동 취소하고, 취소 요청은 이미 시작한 휴가여도 확정한다(본인이 어차피 처리하므로. 팀원 경로는 시작한 휴가면 남긴다). 실패해도 기동은 계속하고, 처리된 건은 상태가 바뀌어 다음 기동 때 다시 건드리지 않는다.
- **팀장이 바뀌면 끔**: 부서장이 다른 사람으로 바뀌면(비우기 포함) 두 스위치를 끈다. 부서장은 `DepartmentLeadSync`(`assign`·`vacateAll`, 19장)로만 바뀌므로 팀장 지정·해제, 맡을 부서 변경, 퇴사가 모두 여기를 지난다. 켜져 있던 것이 꺼지면 이벤트 로그 "자동 승인 해제"를 남긴다.
- **알림**: 신청자에게는 승인(취소 승인) 알림·메일(신청과 함께 자동 승인되면 접수 메일 없이 신청자 대화의 첫 메일, 켜는 순간·기동 때 처리한 결재 대기는 접수 메일의 답장. 묶음 신청은 묶음 한 통, 12장), 결재 팀장에게는 결재 요청 대신 `LEAVE_APPROVED_INFO`·`LEAVE_CANCELLED_INFO` 안내. 본인 결재면 안내받을 결재자가 없다(위 팀장이 있는 인사관리자는 그 팀장이 안내를 받는다). 최상위 부서 팀장 공석 설정이면 재직 인사관리자 전원이 안내를 받고, 참조 안내(8-1장)에서는 안내받은 결재자 모두를 뺀다(`LeaveMessenger.autoCcNotice`, 2026-10-28 전에는 첫 사람만 뺐다). 새 알림 type 은 만들지 않았다(종 색·버튼이 그대로 맞는다).
- **이벤트 로그**: "자동 승인", "취소 자동 승인", "기한 경과 자동 취소". 내용에 따른 설정("담당자 | 홍길동 (플랫폼파트, 파트장)", 본인 결재면 "본인 결재", 팀장 공석이면 "MLsoft, 팀장 공석")을 적는다. 본인 결재의 자동 승인은 "자가 승인"(`self_approve`)을 따로 남기지 않는다. 사람이 하는 자가 승인은 지금처럼 `self_approve` 다.
- **API**: `GET /api/team/settings`, `PUT /api/team/settings`(부서마다, 보낸 것만 바꿈, 맡지 않은 부서는 403), `GET /api/team/members`(맡은 부서 하위 포함 팀원의 잔여·오늘·이번 주 휴가·결재 대기 수, 종류 가리기 적용). 팀장·인사관리자·시스템 관리자만.
- **확인**:
  - 테스트: `LeaveRequestServiceAutoApprovalTest`, `LeaveRequestServiceVacantTopAutoApprovalTest`(11-11장), `TeamServiceTest`, `TeamControllerAccessTest`, `DepartmentLeadSyncTest`, `EmployeeSchemaIntegrationTest`
  - 실제 PostgreSQL `AutoApprovalConcurrencyIntegrationTest`(각 20회): 자동 승인 생일 반차 동시 두 번 → 하나만 승인, 켤 때 같은 직원의 대기 두 건 동시 처리 → 하나 승인·하나 대기, 처리 중 새 신청 → 멈추지 않고 횟수 안 넘음.
  - 사본 DB(2026-10-20, 팀장 없는 부서 설정을 빼기 전): 켜는 순간 개발팀 결재 대기 5건 승인·취소 요청 2건 확정, 새 신청 즉시 승인, 본인 취소 즉시 확정, 최상위 팀장 자가 자동 승인, 팀장 해제로 꺼짐·로그, 화면(팀 메뉴·설정·나갈 때 확인·자동 승인 표시).

알고 둔 한계:
- **인사관리자·최상위 팀장의 본인 휴가는 아무도 보지 않고 확정된다.** 2026-10-21 사용자 결정으로 받아들인 위험이다. 남는 흔적은 이벤트 로그의 "자동 승인(본인 결재)" 뿐이라, 확인하려면 이벤트 로그를 따로 봐야 한다. 인사관리자가 본인 휴가를 강제 등록하는 것도 그대로 둔다(BUG-L1, 2026-10-21 사용자 결정). 다만 2026-10-28 보안 점검 L7 로 이벤트 로그에 "본인 휴가 강제 등록"(`self_register`, 대상 휴가 신청 번호)을 평소의 "강제 등록" 기록과 따로 남긴다(포상 `self_grant` 와 같은 방식, `LeaveRequestService.register`).
- 날짜 판단(지난 결재 대기 자동 취소, 시작한 휴가의 취소 요청 남김)은 `LocalDate.now()` 를 쓴다. 기간 계산의 `Clock` 과 다르다(11-2장 한계).
- 예전 본인 설정 열(`employees.self_auto_approve_*`)은 엔티티에서 뺐지만 지우지 않았다(15장).

결정 기록: `docs/decisions/2026-10-20-auto-approval-and-mail-cc.md`. 관련 코드: `LeaveRequestService`(`autoApprovalOf`), `department/team/TeamService`, `employee/DepartmentLeadSync`, `leave/OwnApprovalStartup`, `features/team/`

변경 이력:
- 2026-10-20: 자동 승인을 만들었다(V17). 처음에는 "내 연차 자동 승인" 본인 설정(`employees.self_auto_approve_*`)이 있었으나 같은 날 없앴다.
- 2026-10-20: 팀장이 없는 부서의 설정을 없앴다(인사관리자가 직접 결재).
- 2026-10-21: 스스로 결재할 수밖에 없는 사람의 본인 신청·취소를 설정과 상관없이 늘 자동으로 했다. 남아 있던 본인 결재 대기는 기동 때 한 번 처리한다. 팀 설정 화면의 "내 연차는 … 자동 승인됩니다" 안내는 사용자 요청으로 없앴다.
- 2026-10-28 보안 점검 L8: 본인 결재를 최상위 부서 팀장으로 좁혔다. 최상위 팀장 공석·휴직 때 그 아래 팀장은 `NONE`(인사관리자 결재).
- 2026-10-28 사용자 결정: 위로 끝까지 결재 팀장이 없는 신청(위 L8 대상과 팀장 없는 부서 사원)이 `NONE` 대신 최상위 부서 설정을 따르게 했다. 인사관리자가 켠다(11-11장).

## 11-4. 연속 사용 한도와 병가 남은 연차

**연속 사용 한도 = 신청(미리보기 포함)할 때 그 신청과 앞뒤로 이어진 본인 휴가를 영업일 기준으로 합쳐, 연차 차감 일수가 정책 한도를 넘으면 막는 방식이다.**

- **사용자 결정(2026-10-27)**: 나눠 신청해도 날짜가 이어지면 합쳐서 **막는다**(경고 아님). 이어짐은 영업일 기준(주말·공휴일은 잇기만 하고 세지 않음), 결재 대기·승인·취소 요청 중을 모두 합친다. 예(한도 5일): 수~금 + 다음 주 월~화 = 5일 통과, 다음 주 수요일까지면 6일이라 막힘.

- **어디서**: `LeaveRequestService#plan` → `validateUsagePolicy` → `validateConsecutive`. 미리보기와 실제 신청이 같은 길이다. 연차처럼 차감하는 종류(DEDUCT)를 신청할 때만 보고, 인사관리자 강제 등록(`forced`)은 보지 않는다. 승인 때는 다시 보지 않는다.
- **계산**(`leave/ConsecutiveUse`):
  - 날마다 "휴가가 있는 날"(종류 무관)과 "연차 일수"(DEDUCT 종류만, 종일 1 · 반차 0.5 · 시간차 시간 × 0.125)를 적는다.
  - 신청 기간에서 앞뒤로 한 날씩 가며, 주말·공휴일이거나 휴가가 있는 날이면 계속 간다. 휴가 없는 근무일에서 멈춘다.
  - 멈춘 사이(첫 휴가 날 ~ 마지막 휴가 날)의 연차 일수 합이 한도를 넘으면 `LEAVE_MAX_CONSECUTIVE`(400).
  - 경조사·병가·공가는 "휴가가 있는 날"로만 적혀 이어 주고 세지 않는다.
- **읽는 범위**: 신청 앞뒤 62일의 휴가(`findActiveOverlapping`, 결재 대기·승인·취소 요청 중)와 공휴일을 읽는다. 이어진 휴가가 그 끝에 닿으면 두 배씩 넓혀 다시 읽는다(62 → 124 → 248 → 496일, 최대 4번). 보통 한 번이고, 쿼리는 직원 한 명 · 날짜 범위라 가볍다.
- **여러 날짜 신청**: 실제 신청은 앞 묶음을 결재 대기로 저장한 뒤 다음 묶음을 보므로(같은 트랜잭션, JPQL 전에 flush) 저장된 휴가로 합쳐진다. 미리보기(`eligibilityMany`)는 저장하지 않아 앞 묶음 날짜를 `plan(..., earlierSpans)` 로 넘긴다.
- **문구**: 신청 한 건만으로 넘으면 예전 문구 "최대 연속 N일까지 사용할 수 있습니다.", 앞뒤 휴가와 합쳐 넘으면 "앞뒤로 이어진 휴가와 합치면 {첫날} ~ {끝날} 동안 {합계}일(주말·공휴일 제외)이 되어 최대 연속 N일을 넘습니다."

**병가 남은 연차 = 남은 연차가 1일 미만일 때만 병가를 받되(`requireAnnualExhausted`), 남은 몫은 소멸시키지 않고 그대로 두는 방식이다.**

- **사용자 결정(2026-10-27)**: 남은 연차가 1일 미만이면 당겨쓰기 없이 병가를 쓸 수 있다(예전과 같음). 남은 0.5일 같은 몫은 없애지 않아 나중에 반차 등으로 쓸 수 있다(예전에는 병가 승인 때 소멸).

- 신청·승인·자동 승인·강제 등록 모두 조건만 본다(잔여 1일 미만, 결재 대기 연차 차감 신청 없음). 잔액·`forfeited_days` 를 바꾸지 않는다.
- 없앤 것: 신청 본문 `forfeitAcknowledged`, 미리보기 `forfeitDays`, 오류 `LEAVE_FORFEIT_NOT_ACKNOWLEDGED`, 알림 `LEAVE_FORFEITED` 와 메일 `AccountMailEvents.LeaveForfeited`.
- 남긴 것: `leave_requests.forfeited_days`·`LeaveBalance.forfeit/restoreForfeit`·취소와 공휴일 재계산의 되돌림(`takeForfeitForRestore`). 예전 규칙으로 소멸시킨 기록을 취소하면 돌려주기 위해서다. 화면의 "소멸 …일" 표시도 그 기록에만 나온다.

- 테스트: `ConsecutiveUseTest`(주말·공휴일 잇기, 끊김, 반차·시간차 몫, 경조사 잇되 안 셈, 창 끝), `LeaveRequestServiceConsecutiveLimitTest`(사용자 예 5일 통과·6일 막음, 미리보기, 취소 요청 중 합침, 반려·취소 뺌, 공휴일, 반차, 경조사, 기산일 경계, 묶음 신청·미리보기, 강제 등록 예외), `LeaveRequestServiceSickAndPartialTest`(0.5일 남아도 승인 뒤 0.5일, 1일이면 막음, 강제 등록, 예전 소멸분 취소 때 한 번만 되돌림), `LeaveRequestServicePreviewTest`

알고 둔 한계:
- **승인 때 연속 한도를 다시 보지 않는다**(❓ 결정 기록). 신청할 때 이미 앞뒤의 결재 대기까지 합쳐 보므로 두 건이 각각 통과하는 틈은 거의 없다. 정책 한도를 나중에 줄였을 때 남아 있던 결재 대기는 그대로 승인될 수 있다. 필요해지면 승인 검사에서 `validateConsecutive` 를 한 번 더 부른다.
- 인사관리자 강제 등록은 한도를 보지 않는다(다른 사용 통제와 같음).

결정 기록: `docs/decisions/2026-10-27-consecutive-limit-sick-no-forfeit.md`. 관련 코드: `leave/ConsecutiveUse`, `LeaveRequestService`, `features/leave/LeaveRequestForm.tsx`

변경 이력:
- 2026-10-27: 연속 사용 한도를 신청 한 건에서 이어진 휴가 합계로 바꿨다. 병가 승인 때 남은 연차 소멸을 없앴다.

## 11-5. 휴가 단위와 차감 일수 계산

**휴가 단위 = 종류마다 정한 단위(종일·반차·시간차)로 "기록 일수"를 세고, 차감 방식과 하루당 차감으로 "차감 일수"를 따로 정해 신청 때 저장하는 방식이다.**

- **단위**(`DayPortion`): 종일 `FULL`, 반차 `HALF`(0.5일), 시간차 `HOURLY`(1시간 = 0.125일, 8시간 = 1일, 1~3시간). 반반차 같은 다른 단위는 없고, 2시간 시간차가 그 자리를 맡는다. 종류의 단위는 고정이고, 예외는 1일 미만 경조사 규정(생일 0.5일)을 종일 종류로 오전·오후 반차 신청하는 것뿐이다(`half_day_part`). 반차·시간차는 하루만, 시작일은 근무일이어야 한다. 정책 스위치 `half_day_enabled`·`hourly_enabled` 로 종류를 끌 수 있다. 화면에는 시간차 스위치만 있다: 반차 스위치는 실수로 끄면 늘 쓰는 반차 신청이 모두 막혀 뺐다(2026-10-28 사용자 결정). `half_day_enabled`(기본 켜짐)는 서버가 계속 읽고, 정책 저장은 받은 값을 그대로 돌려보낸다.
- **기록 일수**(`leave_requests.days`, `WorkdayCalculator.computeLeaveDays`): 종일은 기간의 근무일 수(주말·공휴일 제외, 중간의 주말은 허용하되 세지 않음), 반차 0.5, 시간차 시간 × 0.125. 달력일 기준 경조사 규정(V22)으로 낸 종일 휴가만 주말·공휴일도 센다. 근무일이 0이면 신청할 수 없다.
- **차감 일수**(`deducted_days`, `WorkdayCalculator.deductionFor`): 차감 방식이 `DEDUCT` 인 종류만. 종일 = 근무일 × 하루당 차감(`leave_types.deduct_days`, 보통 1), 반차 = 하루당 차감, 시간차 = 시간 × 하루당 차감. `NONE`·`EXHAUST_FIRST`(경조사·병가·공가)는 0 이라 잔액을 건드리지 않는다.
  - **신청 때 정해 저장한다.** 승인·취소·공휴일 재계산은 저장된 값을 쓴다. 그 사이 종류의 차감 방식이나 하루당 차감을 바꿔도 승인 때 뺀 양과 취소 때 돌려주는 양이 같다(BUG-H3).
- **기간 나누기**: 기산일을 걸친 종일 휴가는 기산일부터의 근무일 몫을 `next_period_deducted_days` 에 따로 적는다(10-1장). 지금 기간 몫은 `차감 − 다음 기간 몫`(`getCurrentPeriodDeductedDays`). 반차·시간차는 하루짜리라 걸치지 않는다.
- **공휴일이 나중에 생기면**: 저장된 하루당 비율(`차감 ÷ 기록 일수`)로 다시 계산한다(9장, `HolidayImpactService.atStoredRate`).
- **미리보기 = 신청**: 모두 `LeaveRequestService#plan` 한 곳이라 화면의 "차감 N일"과 저장되는 값이 같다.
- 테스트: `WorkdayCalculatorTest`, `LeaveChargesTest`, `LeaveRequestServiceSickAndPartialTest`, `HolidayImpactCalendarDayRuleTest`, `LeaveTimesTest`(시각은 20장)

관련 코드: `leave/domain/DayPortion`, `leave/domain/LeaveType`, `leave/accrual/WorkdayCalculator`, `leave/accrual/LeavePeriodCalculator`, `leave/LeaveRequestService`

## 11-6. 휴가 상태 흐름 (신청 → 결재 → 차감, 취소·반려 환원)

**휴가 상태 = 결재 대기 → 승인 → (취소 요청 →) 취소의 한 줄이고, 잔액은 승인될 때 빼고 취소가 확정될 때 그대로 돌려주는 방식이다.**

- **상태**(`LeaveRequestStatus`): `PENDING`(결재 대기), `APPROVED`, `REJECTED`, `CANCEL_REQUESTED`(승인된 휴가의 취소 결재 대기), `CANCELLED`. 2단계 결재의 `LEAD_APPROVED` 는 없앴다.
- **신청**: `plan` 검증 → `PENDING` 저장 → 결재자 알림·메일. 잔액은 바꾸지 않는다. 대신 신청 가능 일수를 셀 때 결재 대기 몫을 미리 뺀다(`pendingOf`). 자동 승인(11-3장)이면 같은 트랜잭션에서 바로 승인까지 간다. 인사관리자 강제 등록(`register`)은 검증 일부(사용 통제·날짜 하한)를 건너뛰고 바로 `APPROVED` 로 저장하며 차감도 그때 한다.
- **승인**(`approve`): 직원 잠금(11장) → 상태를 DB 에서 다시 읽어 결재 대기인지 확인 → 결재 권한(11-7장) → 승인 검사(`checkApprovable`: 금지 기간, 경조사 연간 횟수, 이미 승인된 휴가와 겹침, 승인 시점 잔액·당겨쓰기 상한, 병가·공가 조건) → 반영(`confirmApproval`: `LeaveCharges.charge` 로 지금 기간·다음 기간 몫을 각각 `used` 에 더함, 상태 `APPROVED`, 캘린더 일정 생성) → 신청자 알림·메일(담당 팀장 참조). 검사와 반영을 나눈 이유는 11-3장.
- **반려**(`reject`): 상태만 `REJECTED`. 잔액은 처음부터 빠지지 않았으므로 돌려줄 것이 없다.
- **취소**(`cancel`, 누가·어느 상태인지로 갈린다):
  - `PENDING`: 본인은 철회, 인사관리자는 취소. 바로 `CANCELLED`, 잔액 변화 없음.
  - `APPROVED` 본인 휴가(내 휴가 화면): 시작일 전에만 `CANCEL_REQUESTED`(취소 자동 승인이 켜져 있으면 바로 확정). 시작한 뒤는 `LEAVE_ALREADY_STARTED`. 인사관리자도 내 휴가 화면에서는 같다.
  - `APPROVED` 다른 직원 휴가: 인사관리자만 강제 취소(사유 필수, 시작 전후 무관). 팀장은 이 길로 취소하지 못하고 취소 요청만 결재한다. 인사관리자가 휴가 목록·캘린더 날짜 상세의 "강제 취소" 창에서 보내면(`force=true`) 본인 휴가도 다른 직원 휴가와 같은 길로 강제 취소된다(2026-10-27 사용자 요청. 관리자가 아니면 `force` 는 무시).
  - `CANCEL_REQUESTED`: 결재자 승인(`approveCancellation`)이면 확정, 반려(`rejectCancellation`)면 `APPROVED` 로 되돌아간다. 인사관리자가 다른 직원 건(강제 취소 창이면 본인 건도)을 `cancel` 하면 바로 확정이다.
- **환원**(`restoreAndClearCalendar`, 확정 취소 모두 같은 길): `LeaveCharges.restore` 가 저장된 지금 기간·다음 기간 몫을 각각 `used` 에서 뺀다 → 예전 규칙으로 병가가 소멸시킨 몫이 있으면 되돌린다(11-4장) → 캘린더 일정 삭제. 금지 기간 자동 취소(11-8장)와 공휴일 자동 취소(9장)도 이 길이다.
- **잔액에서 빠지는 순서**: 잔액은 한 통(`잔여 = 부여 + 포상 + 이월 − 사용 − 소멸`)이라 "어느 몫에서 뺐는지"는 기록만 한다. 남은 일반 포상이 있으면 그만큼 먼저 `award_used` 로 적고(22장), 그다음 부여 연차, 잔여가 0 아래로 가면 당겨쓰기(마이너스 허용과 상한, 10장)다. 돌려줄 때는 포상 몫부터 돌려준다. 남은 포상은 기간이 끝날 때 부여 연차와 함께 소멸한다.
- **지난 기간 날짜를 늦게 등록하면**: 그 기간은 이미 정리되어 남은 연차가 소멸된 뒤다. `LeaveCharges.addUsed` 가 모자라는 만큼을 소멸분에서 먼저 되살려 쓴다(`reclaimExpired`). 그러지 않으면 소멸에 더해 이번 기간에서 마이너스 상환으로 한 번 더 빠진다.
- **이벤트 로그**: 결재·취소 기록은 커밋 뒤에만 남긴다(`auditAfterCommit`). 동시 결재로 롤백된 승인이 성공으로 남지 않게 하려는 것이다(13장).
- 테스트: `LeaveRequestServiceApprovalTest`, `LeaveChargesTest`, `LeaveBalanceAwardFirstTest`, `LeaveRequestServiceSickAndPartialTest`

관련 코드: `leave/LeaveRequestService`, `leave/LeaveCharges`, `leave/domain/LeaveRequest`, `leave/domain/LeaveBalance`, `leave/LeaveMessenger`

## 11-7. 결재자 결정 규칙

**결재자 = 신청자의 대표 소속 부서에서 위로 올라가며 처음 만나는 재직 중인 팀장이고, 인사관리자·시스템 관리자는 언제나 결재할 수 있는 방식이다.** 결재자는 신청에 저장하지 않고 결재할 때 판단한다.

- **결재할 수 있는 사람**(`canApprove`, 승인·반려·취소 요청 승인·반려 공통):
  - 인사관리자·시스템 관리자: 모든 신청(본인 신청 포함).
  - 팀장: 맡은 부서(하위 부서 포함) 소속 직원의 신청(`LeadScope.covers` = 신청자가 그 부서들 중 하나에 소속, 동시 소속 포함, 단 그 팀장보다 위에 있는 사람은 뺀다. 11-10장). 여러 팀을 맡으면 모두.
  - 본인 신청: 자가 승인할 수 있는 사람만(아래).
- **결재 팀장 찾기**(`leadApproverOf`): 신청자의 대표 소속 부서부터 `selfAndAncestors` 로 위로 가며, 그 부서의 팀장이 재직 중이고 관리 전용 계정이 아니며 신청자 본인이 아니면 그 사람. 팀장 본인의 신청은 자기 부서를 건너뛰어 상위 팀장이 된다. 끝까지 없으면 없음(`null`). 부서 고리가 있어도 멈춘다(17장).
- **팀장이 없을 때**: 결재 팀장이 없는 사원의 신청은 인사관리자가 결재함에서 결재한다. 알림은 재직 인사관리자 전원에게 간다(`approversToNotify`). 결재 팀장이 있으면 그 팀장에게만 간다.
- **자가 승인**(`canSelfApprove`): 인사관리자·시스템 관리자, 또는 최상위 부서(부모 없는 부서, `getParent() == null`)를 맡은 팀장. 이 사람들의 본인 신청은 설정과 상관없이 자동 승인되고(11-3장) 결재 요청 알림을 아무에게도 보내지 않는다.
  - 최상위가 아닌 부서의 팀장은 위로 끝까지 결재 팀장이 없어도(최상위 팀장 공석·휴직·관리 전용 계정) 자가 승인하지 않는다(2026-10-28 보안 점검 L8, 사용자 결정). 같은 처지의 사원과 같이 최상위 부서(팀장 공석) 설정을 따르고(기본 꺼짐, 11-11장. 2026-10-28 사용자 결정 전에는 `AutoApproval.NONE`), 결재 경로 `HR`, 결재 요청 알림은 재직 인사관리자 전원(`approversToNotify`), 본인 취소는 취소 요청으로 남는다. 예전에는 "팀장이고 `leadApproverOf == null`"이라 최상위 팀장 자리가 비면 그 아래 팀장 전원이 본인 휴가를 늘 자동 승인했다.
  - 중간 부서 팀장만 비면 바뀌지 않는다: `leadApproverOf` 가 위로 올라가 처음 만나는 재직 팀장(최상위 팀장)을 찾는다.
- **신청 화면 안내**(`GET /api/leave-requests/approval-route`): `LEAD`(팀장 이름), `SELF`, `HR` 중 하나를 보여 준다.
- **팀장이 바뀌면**: 결재자를 저장하지 않으므로 결재 대기 건은 그대로 새 팀장 결재함에 보인다(19장). 담당 팀장 참조 메일(`informedLead`)도 처리하는 시점의 팀장이다.
- **다른 직원 데이터 조회**(`assertCanViewEmployeeData`): 본인, 인사관리자 이상, 담당 팀장(하위 부서 포함, 11-10장 범위)만. 그 외 403.
- 테스트: `LeaveRequestServiceApprovalTest`, `LeaveRequestServiceAutoApprovalTest`, `LeaveRequestServiceLeadScopeTest`, `LeaveRequestControllerSecurityTest`

관련 코드: `leave/LeaveRequestService`(`canApprove`, `canSelfApprove`, `leadApproverOf`, `approversToNotify`), `department/domain/Department`, `employee/domain/Employee`

변경 이력:
- 2026-10-28 보안 점검 L8: 자가 승인을 "위에 결재 팀장이 없는 팀장"에서 "최상위 부서 팀장"으로 좁혔다.
- 2026-10-28 보안 점검 M2: 팀장 담당 판단을 `isInChargeOf`(소속만 봄)에서 `LeadScope`(위 팀장 제외)로 바꿨다(11-10장).

## 11-8. 병가·공가 규칙과 연차 사용 금지 기간

**휴가 종류의 연차 관계 = 종류마다 차감 방식 하나(`annual_deduction_mode`)를 고르고, 그 값이 차감·병가 조건·금지 기간 허용을 모두 정하는 방식이다.**

| 차감 방식 | 뜻 | 기본 종류 | 차감 | 금지 기간에 신청 |
|---|---|---|---|---|
| `DEDUCT` | 연차처럼 차감 | 연차·반차·시간차 | 기록 일수 × 하루당 차감 | 불가 |
| `EXHAUST_FIRST` | 연차 먼저 소진 | 병가·공가 | 0 | 불가 |
| `NONE` | 연차와 무관 | 경조사 | 0 | 가능 |

- **연차 먼저 소진**(`requireAnnualExhausted`): 신청·승인·자동 승인·강제 등록 모두에서 두 조건을 본다. (1) 그 날짜가 속한 기간의 쓸 수 있는 연차가 1일 미만(아직 시작 전인 다음 기간이면 예상 부여량 기준. 미래 잔액 행이 0 이라 조건을 피해 가지 않게). (2) 결재 대기 중인 연차 차감 신청이 없음. 남은 1일 미만 연차는 소멸시키지 않는다(2026-10-27, 11-4장).
- **예전 두 스위치**: `deduct_from_annual`·`requires_annual_exhausted` 는 V2 에서 방식 하나로 합쳤고(둘 다 켜져 있으면 차감), "금지 기간에도 신청 가능" 스위치는 2026-10-26 V29 에서 `NONE` 과 같은 뜻으로 합쳤다.

**연차 사용 금지 기간 = 기간을 저장하는 트랜잭션에서 겹치는 휴가를 정리하고, 그 뒤 신청·승인 검사에서 겹치면 막는 방식이다.**

- **신청·승인**: `DEDUCT`·`EXHAUST_FIRST` 종류가 금지 기간과 하루라도 겹치면 신청 `LEAVE_BLACKOUT`, 승인은 "반려해 주세요" 안내로 막는다(BUG-L4, 11장). 인사관리자 강제 등록은 금지 기간에도 등록할 수 있다.
- **저장할 때**(`applyBlackout`, 미리보기 `planBlackout` 과 같은 계산): 겹치는 결재 대기·승인·취소 요청 중 휴가를 모아,
  - 결재 대기는 자동 반려(사유 "연차 사용 금지 기간 지정 (이름, 기간)").
  - 승인·취소 요청 중은 정책의 처리 방식(`blackout_conflict_mode`)이 "모두 취소"(`CANCEL_ALL`)면 자동 취소(환원·캘린더 삭제, 11-6장), "승인된 휴가만 유지"(`KEEP_APPROVED`, 기본)면 그대로.
  - 오늘 전에 시작한 휴가는 상태와 관계없이 그대로 둔다(지난 날짜를 금지 기간에 넣어도 쓴 연차가 돌아오지 않게).
  - 기간을 늘려 수정하면 새로 늘어난 날짜와 겹치는 건만 처리한다.
  - `NONE` 종류는 목록에서도 뺀다. 처리한 건마다 당사자 알림·메일(커밋 뒤)과 이벤트 로그를 남기고, 금지 기간 밖 근무일이 남은 휴가에는 다시 신청하라는 문장을 붙인다.
- **그 밖의 사용 통제**(`validateUsagePolicy`, `DEDUCT` 종류의 직원 신청만): 최소 사전 신청일(`min_advance_days`), 연속 사용 한도(11-4장). 팀 최소 보류 인원(`min_team_staff`)은 막지 않고 결재함에 경고만 보여 준다(`teamLimitWarning`: 같은 대표 소속 재직 인원에서 그날 쉬는 사람을 빼 가장 적게 남는 날).
- 테스트: `LeaveRequestServiceSickAndPartialTest`, `PolicyRulesServiceBlackoutTest`, `LeaveRequestServiceApprovalTest`

관련 코드: `leave/domain/AnnualDeductionMode`, `leave/domain/LeaveType`, `leave/LeaveRequestService`(`requireAnnualExhausted`, `planBlackout`, `applyBlackout`), `policy/PolicyRulesService`, `policy/domain/BlackoutConflictMode`

## 11-9. 휴가 종류 설정 표

**휴가 종류 = `leave_types` 한 행이 단위·차감·보이기를 모두 정하고, 신청·승인·차감·표시가 그 칸을 읽는 방식이다.** 시스템 설정 › 휴가 종류에서 인사관리자가 고친다(`LeaveTypeService`, `LeaveTypeController`).

| 칸 | 값 | 어디에 걸리나 | 장 |
|---|---|---|---|
| `code` | 고유 코드(40자). 기본 7종: `ANNUAL`·`HALF_AM`·`HALF_PM`·`HOURLY`·`CONDOLENCE`·`SICK`·`OFFICIAL` | 반차의 오전·오후(`halfDayPart`), 리포트의 경조사·공가·병가 표, 촉진·엑셀이 코드로 찾는다. 바꾸지 않는다 | 11-5, 24 |
| `name` | 화면 이름 | 알림·메일·캘린더 제목 | 12 |
| `portion` | `FULL`·`HALF`·`HOURLY`. 병가(`SICK`, `LeaveType.SICK_CODE`)는 `FULL` 만: 생성·수정에서 다른 값이면 400 `INVALID_INPUT`("병가는 종일로만…"), 안 보내면(null) 종일. 화면도 단위 칸을 종일로 고정(2026-10-28 사용자 결정, 회사 규칙 "시간 단위 병가 불가") | 기록 일수 단위, 하루만 신청, 같은 날 겹침 규칙 | 11-5, 20 |
| `annual_deduction_mode` | `DEDUCT`·`EXHAUST_FIRST`·`NONE` | 차감 여부, 병가 조건, 금지 기간 허용, 사용 통제(사전 신청·연속 한도)는 `DEDUCT` 만, 리포트 사용일은 `DEDUCT` 만 | 11-8 |
| `deduct_days` | 하루당(반차는 1회당, 시간차는 1시간당) 차감. 기본 연차 1, 반차 0.5, 시간차 0.125, 경조사·병가·공가 0 | 차감 일수 = 기록 일수 × 이 값(`DEDUCT` 만). 신청 때 저장해 나중에 바꿔도 이미 낸 휴가는 그대로 | 11-5 |
| `hidden_from_coworkers` | 동료에게 종류 비공개(기본 경조사·병가) | 본인·결재자(담당 팀장·인사관리자 이상)가 아니면 캘린더·대시보드·참조 메일에서 "휴가"로만 보인다(`leaveTypeVisibility`, SEC-L15) | 12 |
| `color_hex` | 캘린더 색 | 일정 색, 등록 일정 자동 색이 이 색과 먼 색을 고른다 | 12 |
| `sort_order`·`active` | 순서, 사용 중 | 꺼진 종류는 신청 목록에서 빠진다. 신청이 달린 종류는 지울 수 없다(FK `RESTRICT`) | 15-1 |
| `paid` | 유급 여부 | 원본부터 있던 값. 저장만 하고 계산·표시 규칙에는 쓰지 않는다. 유급 여부는 이 시스템에서 정하지 않지만 값은 그대로 둔다(2026-10-27 사용자 결정). | — |
| `deduct_from_annual`·`requires_annual_exhausted` | 예전 두 스위치 | 읽지 않는다. `annual_deduction_mode` 에 맞춰 같이 저장만 한다(되돌릴 때를 위해) | 15 |

- **정책 스위치**: 반차·시간차는 종류가 있어도 정책의 `half_day_enabled`·`hourly_enabled` 가 꺼져 있으면(`LeavePolicy.allows(portion)`) 신청할 수 없고, `active` 가 꺼진 종류도 같다(`LEAVE_TYPE_DISABLED`).
- **경조사·공가 규정**(`special_leave_rules`): 종류 코드에 연결된 규정 목록(이름·일수·일수 기준·연간 횟수). 규정이 하나라도 있는 종류는 규정을 골라야 신청된다(`resolveSpecialRule`). 1일 미만 규정은 오전·오후 반차로만.
- 테스트: `LeaveTypeControllerAccessTest`, `LeaveTypeDeductionModeTest`(병가 종일만 "병가는_반차나_시간차로…"), `LeaveRequestServiceSickAndPartialTest`, `LeaveRequestServiceApprovalTest`(숨김 종류)

관련 코드: `leave/domain/LeaveType`, `leave/LeaveTypeService`, `leave/dto/LeaveTypeDtos`, `config/init/LeaveDataInitializer`, `features/policy/PolicyPage.tsx`(휴가 종류 탭)

## 11-10. 팀장 담당 범위 (위 팀장 빼기)

**팀장 담당 범위 = 맡은 부서마다 하위 부서까지 펼친 부서에 소속(동시 소속 포함)된 사람에서, 그 팀장보다 위에 있는 사람을 뺀 범위를 한 곳(`employee/LeadScope`)에서 정하는 방식이다.** (2026-10-28 보안 점검 M2)

- **위에 있는 사람**(`superiorIds`): 맡은 부서마다 `selfAndAncestors()` 로 상위 부서를 올라가며, **범위(맡은 부서 하위 포함) 밖**의 상위 부서를 맡은 팀장. 본인은 넣지 않는다. 고리가 있어도 멈춘다(17장).
  - 왜: 팀장은 맡은 부서 모두에 소속된다(`Employee.getMemberDepartments`). 연구소장 S 가 연구소와 손자 팀(연구소 › 플랫폼실 › 개발1파트)을 함께 맡으면 S 는 개발1파트 소속이라, 소속만 보던 `isInChargeOf` 로는 플랫폼실장 L 의 범위에 S 가 들어가 L 이 S 의 휴가를 승인·반려(취소 요청 포함)하고 잔액·상세·리포트를 봤다.
  - "범위 밖"만 빼는 이유: S 의 범위에서는 개발1파트의 상위인 플랫폼실이 연구소 하위(범위 안)라 L 을 빼지 않는다. 그래야 S 가 L 을 결재하는 정상 줄기가 그대로다.
- **같은 판단을 쓰는 곳**: 결재 권한(`canApprove` → 승인·반려·취소 승인·반려), 결재함(`approvalQueue` 의 조회 대상 직원), 휴가 목록 검색(`LeaveRequestSearch` 에 뺄 직원 조건), 잔액·상세(`assertCanViewEmployeeData`), 동료에게 종류 숨기기(`leaveTypeVisibility`, 캘린더·대시보드·팀원 현황), 팀원 현황(`TeamService.readMembers`), 사용자 단건·목록(`EmployeeService.get`·`search`, `EmployeeSearchCondition.excludedEmployeeIds` → `e.id not in`), 리포트(`ReportScopeService`, 21장).
- **바꾸지 않은 것**: 결재 팀장 찾기(`leadApproverOf`, 대표 소속에서 위로)와 동시 소속 표시(여러 팀 목록에 보이는 것). 캘린더의 부서 일정 범위(`CalendarService.ledDeptIds`)는 직원 데이터가 아니라 부서 일정이라 그대로다.
- **값**: `LeadScope(leadId, departmentIds, superiorIds)`, `covers(employee)` = 위 사람이 아니고 `belongsToAny(departmentIds)`, `filter(ids)` = 위 사람 제거. 맡은 부서가 없으면 빈 범위(아무도 안 맡음).
- 테스트: `LeadScopeTest`, `LeaveRequestServiceLeadScopeTest`(승인·반려·취소 결재·잔액·결재함·종류 가림·정상 줄기), `TeamServiceTest`, `EmployeeServiceLeadScopeTest`, `ReportScopeServiceTest`

관련 코드: `employee/LeadScope`, `leave/LeaveRequestService`(`leadScope`), `leave/LeaveRequestSearch`, `department/team/TeamService`, `employee/EmployeeService`(`currentScope`), `employee/repository/EmployeeRepositoryImpl`, `report/ReportScopeService`

## 11-11. 최상위 부서 팀장 공석 자동 승인

**최상위 부서 팀장 공석 자동 승인 = 위로 끝까지 결재 팀장이 없는 신청이 신청자 소속의 맨 위 부서 행의 자동 승인 두 칸을 따르고, 그 칸은 인사관리자·시스템 관리자가 팀 › 설정에서 켜는 방식이다.** (2026-10-28 사용자 결정: 회사 "MLsoft" 에는 팀장 없이 인사관리자만 둔다.) DB 칸은 새로 만들지 않고 최상위 부서의 `auto_approve_requests`·`auto_approve_cancellations`(V17, 11-3장)를 그대로 쓴다.

- **대상**(`autoApprovalOf` 의 세 번째 갈래, `AutoApproval.vacantTop(top)`): 자가 승인 대상이 아니고(`canSelfApprove`) 결재 팀장을 못 찾은(`leadDepartmentOf == null`) 신청. 곧 (1) 최상위 팀장이 공석·휴직·관리 전용 계정일 때 그 아래 부서 팀장의 본인 휴가(11-7장 L8), (2) 위로 끝까지 팀장이 없는 부서의 사원 휴가. 맨 위 부서는 `selfAndAncestors()` 의 마지막이고 부모가 없어야 한다(고리면 `NONE`). 소속 부서가 없으면 `NONE`.
- **공석 판단**(`LeaveRequestService.leadVacant`, 결재 팀장 찾기와 팀 설정 화면이 같이 씀): 팀장 줄이 없거나, 팀장이 재직 중(`ACTIVE`)이 아니거나, 관리 전용 계정. 최상위에 결재 팀장이 있으면 결재 팀장을 거기서 찾으므로(`AutoApproval.of`) 지금 동작 그대로다(그 팀장이 결재자이고 스위치 주인).
- **결재자 없음**: `AutoApproval.approver` 가 `null` 이다. `confirmApproval(request, null, true)` 로 `approver_id` 는 비고 `approved_at`·`auto_approved` 만 채운다(칸은 원래 null 허용, 캘린더 `created_by` 도 null). `label()` 은 "MLsoft, 팀장 공석"이라 알림·이벤트 로그가 "자동 승인(MLsoft, 팀장 공석)", 메일의 결재 방식 줄이 "자동 승인 (MLsoft, 팀장 공석)"이 되고, `handler()` 는 `null` 이라 메일 표에 처리자 줄이 없다(`LeaveMailTemplates` 가 null 을 받으면 줄을 뺀다). 화면의 휴가 상세는 처리자 "없음 (자동 승인)"과 승인 일시를 보여 준다(`LeaveDetailDialog`). 엔티티에 "공석 자동 승인" 표시 칸은 없다(마이그레이션이 필요해 넣지 않음).
- **안내 받는 사람**: `approversToNotify` 를 바꾸지 않았다. 결재 대기였다면 결재했을 재직 인사관리자 전원이 `LEAVE_APPROVED_INFO`·`LEAVE_CANCELLED_INFO` 를 받고, 참조 안내에서는 이들을 모두 뺀다(11-3장).
- **팀 › 설정**(`TeamService.settingDepartments`): 맡은 부서(`ledDepartments`, 시스템 관리자는 소속 부서 포함)에, 부르는 사람이 `hasRole(HR_ADMIN)`(시스템 관리자 포함)이면 `vacantTopDepartments()`(부모 없는 부서 중 `leadVacant`)를 더한다. 응답 `DepartmentSetting.vacantTop` 이 참이면 화면이 "MLsoft (팀장 공석)" 제목과 공석 안내 문구를 쓴다. 팀원 현황(`readMembers`)의 범위는 그대로 맡은 부서만이다.
- **저장 권한**(`TeamService.apply`): 보안 점검 L4 흐름 그대로, 보낸 부서 행을 `lockAllById` 로 먼저 잠근 뒤 `settingDepartments` 를 다시 계산한다. 그사이 사용자 관리·부서 수정에서 MLsoft 에 팀장이 지정돼 커밋됐으면(지정하며 두 칸이 꺼짐, `DepartmentLeadSync.changeLead`) 공석이 아니어서 인사관리자의 저장은 403 이다(시스템 관리자는 MLsoft 가 소속 부서라 지금처럼 저장된다). 팀장일 뿐인 사람은 공석 줄을 보지도 저장하지도 못한다(켜면 자기 본인 휴가가 자동 승인되므로).
- **켜는 순간**: 바꾼 것 없음. `AutoApprovalScope(최상위 id, …)` 로 `pendingIdsFor` 가 전 직원의 대기를 넉넉히 고르고, `autoApprovePending`·`waitingFor` 가 `belongsTo(scope)`(적용 설정의 부서가 최상위인지)로 위로 끝까지 팀장이 없는 신청만 남긴다. 중간에 결재 팀장이 있는 신청은 `SKIPPED`.
- **바꾸지 않은 것**: 자가 승인(`canSelfApprove`: 인사관리자·시스템 관리자·최상위 부서 팀장), 결재 권한(`canApprove`, 인사관리자는 지금처럼 직접 결재 가능), 결재 경로 안내(`HR`), 결재함.
- 테스트: `LeaveRequestServiceVacantTopAutoApprovalTest`(꺼짐 결재 대기, 켜짐 하위 팀장·팀장 없는 부서 사원 자동 승인, 중간 결재 팀장이 있으면 따르지 않음, 최상위 팀장 있으면 그 팀장 설정·결재자, 휴직은 공석, 취소 자동 승인, 켤 때 대기·취소 요청 처리, 인사관리자 본인 결재 그대로), `TeamServiceTest`(인사관리자에게 공석 줄·저장·켤 때 처리, 팀장 거부, 잠근 뒤 팀장 생기면 거부), `LeaveMessengerMailCcTest`(처리자 줄 없음, 인사관리자 모두 참조에서 뺌), `LeaveRequestServiceLeadScopeTest`(L8 기본 동작). 2026-10-29 Docker 를 쓰지 않는 백엔드 테스트 1609개 통과. 실제 DB·화면은 확인하지 않았다.

알고 둔 한계:
- 최상위 팀장이 **휴직**이면 공석으로 본다. 휴직 전에 그 팀장이 켜 둔 MLsoft 스위치가 있으면 그대로 하위 팀장 본인 휴가에도 적용되고, 인사관리자 화면에 공석 줄로 보인다. 휴직은 팀장 교체가 아니라 스위치가 꺼지지 않는다.
- 결재자가 없는 승인이라 휴가 목록의 처리자 칸은 "-" 다(상세 창만 "없음 (자동 승인)").

관련 코드: `leave/LeaveRequestService`(`autoApprovalOf`, `leadVacant`, `vacantTopDepartments`), `leave/LeaveMessenger`, `department/team/TeamService`, `department/team/TeamDtos`, `features/team/TeamSettingsTab.tsx`, `features/leave/LeaveDetailDialog.tsx`

## 20. 반차·시간차 시각

반차·시간차 시각 = 시간차는 고른 시작 시각 + 시간 수, 반차는 정오(12:00)로만 나누는 방식이다(`leave/domain/LeaveTimes`, 2026-10-26).

- **값**: 회사 근무 시간 설정은 없다. 2026-10-23에 넣은 연차 정책 근무 시간(출근·점심·퇴근·경계, V21)은 유연근무제라 사람·파트마다 달라 2026-10-26에 없앴다(V26 에서 `leave_policy` 칸 5개 삭제, `WorkHours` 삭제). 결정: `docs/decisions/2026-10-26-flexible-work-hours.md`.
- **반차 시각**: 오전 = [00:00, 12:00), 오후 = [12:00, 하루 끝)(`LeaveTimes.halfDay`). 메시지에는 "12:00 전" / "12:00부터". 반차를 실제 몇 시부터 쓰는지는 ❓ 보류.
- **시간차 시각**: 신청·등록에 `startTime`("HH:mm", 필수)을 받아 `LeaveTimes.hourly` 로 끝 = 시작 + 시간 수를 정하고 `leave_requests.start_time`·`end_time` 에 저장한다. 점심시간 계산은 없고, 자정을 넘기면(끝이 시작보다 이르거나 같으면) 400. 화면의 시 선택은 06~22시.
  - 미리보기(`/eligibility`, `/eligibility/batch`)는 `startTime` 을 비워도 되고(그때는 시각 검사 없이), 주면 `timeRange` 를 돌려준다.
  - 응답(`Response`·`DayLeave`)에 `timeRange` "10:00~12:00". 메일 수량 "2시간 (10:00~12:00)", 캘린더 일정 제목 "홍길동 - 시간차 2시간 10:00~12:00".
- **같은 날 겹침**(`LeaveRequestService.validateNoOverlap`, 신청·등록·승인 모두): 반차끼리는 같은 쪽만 막고, 반차와 시간차는 시각 구간이 겹칠 때만 막고(끝 시각은 구간에 넣지 않음, [start, end)), 시간차끼리도 시각이 겹치면 막는다. 합계 1일. 시각이 없는 예전 시간차는 반차와 함께 쓸 수 없다(예전 규칙).
- **예전 데이터**: 2026-10-23~26 사이 점심시간을 넣어 저장한 시간차(예: 11:00~14:00)는 저장된 시각 그대로 둔다. 차감 일수는 시간 수로 정해져 바뀌지 않는다.
- **확인**: `LeaveTimesTest`(정오 경계, 점심 계산 없음, 자정 넘김), `LeaveRequestServiceSickAndPartialTest`(오전 반차 + 12:00 시간차 됨·11:00 2시간 409, 07:00·20:00 시작 됨, 22:00 2시간 400).
