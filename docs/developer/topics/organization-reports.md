# 개발자 문서 — 조직·포상·리포트

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 17. 부서 이동 (부서 구조 잠금)

**부서 이동 = DB 잠금(PostgreSQL advisory lock)으로 한 번에 하나씩 처리하고, 잠금을 잡은 뒤에 "새 상위 부서가 내 하위인지" 를 검사하는 방식이다.**

- **잠금**: 부서 이동·생성·삭제 트랜잭션의 맨 앞에서 `pg_advisory_xact_lock(고정 키 "DEPT")` 를 건다.
  - 다른 이동이 진행 중이면 그 트랜잭션이 커밋·롤백될 때까지 기다린다. 잠금은 트랜잭션이 끝나면 저절로 풀린다.
  - DB 격리 수준이 READ COMMITTED 라, 기다린 뒤의 하위 부서 조회는 앞 이동이 커밋한 결과를 본다.
  - 생성·삭제도 같은 잠금을 써서 "이 부서 아래로 옮기기" 와 "이 부서 삭제" 가 겹치지 않는다(하위 부서 있음 검사를 잠금 뒤에 한다).
- **이유**: 잠금이 없으면 "A 를 B 아래로" 와 "B 를 A 아래로" 를 동시에 보낼 때 둘 다 검사를 통과한다. A·B 가 서로를 상위로 가리키는 고리가 생기면:
  - 하위 부서 조회(재귀 CTE)가 끝나지 않아 팀장 범위 계산·다음 이동이 멈춤
  - 부서 트리 화면에서 A·B 가 사라짐
  - 리포트 엑셀의 부서 경로 계산이 끝없이 돎
- **고리가 이미 있어도 멈추게**(한 겹 더):
  - 하위 부서 조회는 `UNION`(중복 제거)이라 한 바퀴 돌고 끝난다.
  - 상위 부서를 따라 올라가는 곳(리포트 부서 경로, 결재 팀장 찾기)은 `Department#selfAndAncestors` 로 지나온 부서에서 멈춘다. 새 코드도 `getParent()` 반복 대신 이것을 쓴다. 인원 합계·캘린더 내 부서 목록·화면 부서 탭은 원래 지나온 부서를 확인하고 있었다.
  - 고리가 생긴 부서는 고리 밖 부서 아래로 옮기면 풀린다.
- **확인**: 실제 PostgreSQL 테스트에서 첫 이동이 커밋 전일 때 두 번째 이동은 기다렸다가 `DEPARTMENT_CYCLE` 로 거부됐다. 동시에 20번 보내도 매번 하나만 성공하고 고리가 생기지 않았다. 잠금을 빼면 두 테스트 모두 실패한다.
- **최상위 부서는 하나**(2026-10-26 사용자 결정): 부서 생성은 최상위 부서가 이미 있으면 상위 부서 없이 만들 수 없고, 이동은 최상위로 빼는 요청을 막는다(둘 다 `DEPARTMENT_PARENT_REQUIRED`). 검사는 위 잠금 뒤에 하므로 동시에 상위 없이 두 개를 만들어도 하나만 된다.
  - 이유: 인사관리자·시스템관리자 줄은 최상위 부서에 붙고(19장), 인사 화면은 최상위를 회사로 본다. 최상위가 여럿이면 줄이 붙는 곳이 "화면 순서 첫 번째"에 기대고, 최상위 팀장마다 본인 결재 자동 승인이 된다.
  - 최상위 부서는 첫 실행 때 `CoreDataInitializer` 가 만든다(부서가 없을 때만 상위 없이 생성 허용). admin 의 시스템관리자 줄이 있어 지울 수 없다.
  - 화면: 머리 버튼 "부서 추가"는 상위 기본값이 최상위 부서이고, 추가·이동 창 모두 상위 부서를 꼭 고른다. 최상위 부서 행에는 끌기 손잡이·이동 버튼이 없다.
  - 결정 기록: `docs/decisions/2026-10-23-department-role-mapping.md` "추가 결정".

관련 코드: `department/DepartmentService`, `DepartmentRepository`, `Department`

변경 이력:
- 2026-10-26: 최상위 부서 하나로 제한(상위 없는 생성·최상위로 이동 거부, 화면의 "최상위 부서" 버튼·최상위로 놓는 칸 제거).
- 2026-10-20 SEC-M3: 부서 이동에 잠금이 없어 동시 이동으로 고리가 생겼다(사본 DB 재현: 첫 시도에 A↔B 고리, 하위 부서 쿼리가 끝나지 않고 트리에서 두 부서가 사라짐). 잠금, `UNION ALL` → `UNION`, 올라가는 반복의 방문 확인을 넣었다.

## 17-1. 부서 행 저장 (바뀐 칸만, 자동 승인 저장 다시 확인)

**부서 행 저장 = 바뀐 칸만 UPDATE 하고(`@DynamicUpdate`), 팀 자동 승인 저장은 부서 행을 잠근(FOR UPDATE) 뒤에 맡은 부서를 DB 에서 다시 읽어 확인하는 방식이다.** (2026-10-28 보안 점검 L4)

- **바뀐 칸만**: `Department` 에 `@DynamicUpdate`. 예전에는 Hibernate 가 행 전체(이름·상위 부서·순서·자동 승인 두 칸)를 썼다. 팀장의 "팀 › 설정" 저장과 인사관리자의 부서 이동(17장, `lockTree`)·이름 바꾸기가 겹치면 늦게 커밋한 쪽이 상대가 바꾼 칸을 예전 값으로 되돌렸다. 이제 자동 승인 저장은 `auto_approve_*` 두 칸만, 이동은 `parent_id` 만 쓴다.
- **자동 승인 저장 다시 확인**(`TeamService.apply`): 보낸 부서 id 를 정렬해 `DepartmentRepository.lockAllById`(PESSIMISTIC_WRITE, `order by id`)로 잠그고, 그 뒤에 `findByLeadId` 로 맡은 부서를 읽어 확인한다. 맡지 않은 부서가 있으면 403(`FORBIDDEN`, "…그사이 팀장이 바뀌었을 수 있으니 화면을 새로고침해 주세요.").
  - 막는 겹침: 인사관리자의 팀장 교체(`DepartmentLeadSync.changeLead` → `Department.assignLead` 가 자동 승인을 끔)가 부서 행을 고치고 먼저 커밋하면, 팀장 저장은 잠금을 기다린 뒤(READ COMMITTED) 새 팀장을 보고 막힌다. 잠금 전에 확인하던 예전 방식은 미리 읽은 팀장 정보로 통과해, 꺼진 자동 승인을 예전 팀장 설정으로 다시 켤 수 있었다.
  - id 순 잠금: 여러 부서를 맡은 팀장의 두 저장이 서로 기다리다 멈추지 않게.
- **`@Version` 은 두지 않았다**: `departments` 에 버전 칸이 없어 마이그레이션이 필요하다.
- **팀장 교체 쪽도 잠근다**(`DepartmentLeadSync.assign`·`vacateAll`): 바뀔 수 있는 부서(지금 맡은 부서 + 맡을 부서, 퇴사면 맡던 부서 전부)를 맨 앞에서 `lockAllById` 로 **한 번에, id 순으로** 잠근다. 팀 자동 승인 저장과 같은 순서라 두 쪽이 서로 기다리다 멈추지 않는다(부서마다 따로 잠그면 "QA 다음 개발팀"처럼 순서가 뒤집혀 교착이 생길 수 있다).
  - 팀장 저장이 먼저 잠그고 켜서 커밋한 경우: 교체 쪽은 잠금을 기다린 뒤 `isAutoApprovalOn`(엔티티가 아니라 값만 읽는 조회라 영속성 컨텍스트의 예전 "꺼짐"을 거치지 않음)으로 DB 의 지금 값을 보고, 켜져 있으면 `turnOffAutoApproval`(JPQL bulk update)로 DB 에서 바로 끈다. 메모리의 부서가 이미 꺼짐이면 엔티티 저장은 바뀐 칸이 없다고 보고 UPDATE 를 하지 않으므로 bulk update 가 필요하다. "자동 승인 해제" 이벤트 로그도 이 지금 값으로 남긴다.
  - 교체 쪽이 먼저 잠근 경우: 팀 저장은 잠금을 기다린 뒤 새 팀장을 보고 403(위).
  - 잠금 쿼리 결과의 엔티티는 쓰지 않는다(이미 올라온 부서면 Hibernate 1차 캐시의 예전 값이 돌아온다). `refresh` 는 쓰지 않았다: 같은 트랜잭션에서 메모리로만 바꾼 팀장 줄 목록(`roleAssignments`)까지 DB 값으로 되돌릴 수 있다.
  - DB 없는 단위 테스트용 3인자 생성자는 잠그지 않는다(스프링은 `DepartmentRepository` 를 받는 생성자를 쓴다).
- 테스트: `TeamSettingsConcurrentLeadChangeTest`(잠금 → 확인 순서, id 순 잠금, 잠금을 기다리는 사이 팀장이 바뀐 경우 403·자동 승인 꺼진 그대로, `@DynamicUpdate` 표시), `DepartmentLeadSyncLockTest`(바뀔 부서를 맨 앞에서 id 순으로 한 번에 잠금, 메모리는 꺼짐·DB 는 켜짐이면 DB 에서 끄고 해제 기록, 둘 다 꺼짐이면 쓰지 않음, 퇴사도 같음), `TeamServiceTest`, `DepartmentLeadSyncTest`. 실제 행 잠금의 기다림은 DB 가 하므로 실제 PostgreSQL 테스트는 없다(Docker 테스트를 돌리지 않는 PC).

관련 코드: `department/domain/Department`, `department/repository/DepartmentRepository`(`lockAllById`·`isAutoApprovalOn`·`turnOffAutoApproval`), `department/team/TeamService.apply`, `employee/DepartmentLeadSync`, 자동 승인 규칙은 11-3장

## 21. 리포트 범위 (팀장은 맡은 팀)

**리포트 범위 = 요청한 사람으로 서버가 범위(`ReportScope`)를 정하고, 리포트의 모든 숫자와 엑셀 줄을 그 범위의 직원으로 거르는 방식이다.** (2026-10-23 사용자 요청)

- **범위 정하기**(`ReportScopeService.of`): 인사관리자 이상(`hasRole(HR_ADMIN)`, 팀장을 겸해도)은 전체(`ReportScope.ALL`). 그 밖(팀장)은 맡은 부서(`DepartmentRepository.findByLeadId`)마다 `findSubtreeIds` 로 하위까지 펼친 부서와, 그 부서들 소속 직원(`EmployeeRepository.findIdsByDepartmentIdIn`, 팀장 줄의 동시 소속 포함, 퇴사자 포함)이다. 사용자 관리의 팀장 조회 범위(`EmployeeService`)와 같은 규칙이다. 그 팀장보다 위에 있는 사람(손자 팀을 함께 맡아 소속된 상위 팀장)은 직원에서 뺀다(`LeadScope`, 11-10장, 2026-10-28 보안 점검 M2). 부서 목록은 그대로라 화면 부서 트리는 바뀌지 않고, 그 사람을 고르면 범위 밖 403 이다. 맡은 부서가 없으면 빈 범위(아무도 안 보임)이고, 빈 범위를 전체로 읽지 않는다.
- **API 권한**: `ReportController`(`/api/reports/**`)와 회사 현황 두 API(`GET /api/dashboard/admin`, `/admin/employees`)를 `TEAM_LEAD` 에도 연다. 범위는 컨트롤러가 `SecurityUtils.currentEmployeeId()` 로 구해 서비스에 넘기므로 요청 값으로 넓힐 수 없다. 사원은 403.
- **엑셀**(`LeaveReportService.exportUsage(..., scope)`): 팀장도 맡은 범위로 내려받는다(2026-10-27 사용자 결정: 회사 확인 질문이었고 지금대로 둠). 고른 부서·사용자(`selection`)와 범위를 함께 건다. 직원 시트와 경조사·공가·병가 표도 같은 조건이다. 아무것도 고르지 않으면 범위 전체. 엑셀 모양은 24장.
  - **범위 밖 id 는 403**(`FORBIDDEN`, "맡은 팀(하위 부서 포함) 밖의 부서나 사용자는 리포트에 넣을 수 없습니다."): 조용히 빼면 고른 것이 모두 빠질 때 "고른 것 없음"이 되어 범위 전체가 나간다. 엑셀 재료를 읽기 전에 막는다. 감사 로그(내려받기 기록)는 지금처럼 남는다.
- **회사 현황**(`DashboardService.admin(scope)`·`employeeUsage(scope)`): 재직 인원(범위 직원 중 재직), 오늘 휴가, 결재 대기(`countByStatusInAndEmployeeIdIn`), 부여·사용·사용률, 월별·부서별 그래프, 직원별 표를 모두 범위 직원으로만 센다. 인사관리자는 지금과 같은 쿼리(전체)다.
  - **그래프 기간**(2026-10-26): `GET /api/dashboard/admin?from=yyyy-MM&to=yyyy-MM`(비우면 올해 1~12월, `MAX_RANGE_MONTHS` 24개월, 거꾸로·초과는 400). 기간은 그래프(`monthlyUsage`·`leaveTypeUsage`·`departmentUsage`)에만 걸고, 카드·직원별 표는 직원마다 연차 기간이 달라 달 범위로 자를 수 없어 지금 기준 그대로다.
  - `monthlyUsage` = `{year, month, days, people}`(빈 달 포함, people = 그 달에 쉰 날이 있는 사람 수), `leaveTypeUsage` = 종류 이름·색·일수(많은 순). 모두 `dayShares`(근무일마다 나눈 몫)로 센다.
  - **지난달 대비**: `employeesLastMonth`(입사일 ≤ 지난달 말일 < 퇴사일, 휴직 이력이 없어 지금 휴직자는 뺌), `onLeaveSameDayLastMonth`(`today.minusMonths(1)`), `usageRateLastMonth`(잔액의 사용은 날짜별로 남지 않아 `usedAfter` 가 지금 기간 안·지난달 말일 뒤 날짜의 `deductedDays` 몫을 뺀다). 결재 대기는 이력이 없어 비교하지 않는다. 화면은 차이만 그린다(`components/Kpi` 의 `delta`).
  - 탭 이름: 팀장(인사관리자 아님)은 "팀 현황"(`lib/pageSections.reportTabs`, 상단 위치 표시도 같다).
- **화면**: `GET /api/reports/scope`(`{all, departmentIds}`)로 부서 트리를 맡은 팀 줄기만 남기고(`lib/departmentTree.scopedTree`, 위 부서는 빼서 체크할 수 없게), 제목 아래에 "맡은 팀(하위 부서 포함)만 보입니다."를 띄운다. 사용자 목록은 `GET /api/employees` 가 팀장에게 이미 범위 안만 준다. 메뉴·주소(`/admin/reports`)는 팀장에게도 열었다.
- 테스트: `ReportScopeServiceTest`, `ReportControllerAccessTest`, `DashboardControllerAccessTest`, `LeaveReportServiceTest`, `DashboardServiceTest`

관련 코드: `report/ReportScope`, `report/ReportScopeService`, `report/ReportController`, `report/LeaveReportService`, `dashboard/DashboardService`, `features/report/`

## 22. 일반 포상휴가

**일반 포상 = 관리자가 정한 항목(이름·설명·일수)을 직원이 신청하거나 인사관리자가 지급하면, 그날이 속한 연차 기간 잔액의 `awarded` 에 일수를 더하는 방식이다.** (2026-10-23 사용자 요구·결정, V25)

- **저장**(V25):
  - `leave_balances.awarded`: 그 기간에 더한 포상(승인·지급 − 회수). 잔여 식에 들어간다(`LeaveBalance.remaining()`, 쓸 수 있던 연차는 `usable()`).
  - `award_items`(항목), `leave_awards`(신청 `REQUEST`·지급 `GRANT` 기록, 항목 이름·설명·일수 스냅샷, `applied_year` = 더한 기간), `leave_policy.award_auto_approve`(자동 승인 스위치).
  - `granted` 에 섞지 않은 이유: 매일 연차 부여(10장)가 `granted` 를 다시 계산해 덮어쓴다.
  - `leave_balances.award_used`(V31, 2026-10-27): `used` 중 포상에서 나간 일수. 잔여 식에는 쓰지 않는다(포상과 부여 연차가 같은 날 소멸해 합계가 같다).
- **포상 먼저 차감**(2026-10-27 사용자 요청): 사용분이 바뀌는 곳은 모두 `LeaveBalance.addUsed`/`restoreUsed`(`LeaveCharges` 의 승인·취소·공휴일 재계산)를 거치므로 규칙은 엔티티 안에만 있다.
  - `addUsed`: 남은 포상(`awardLeft()` = `awarded − award_used`)만큼 `award_used` 를 먼저 늘린다. 포상을 받기 전에 쓴 휴가는 포상과 상관없다.
  - `restoreUsed`: 돌려주는 몫을 `award_used` 에서 먼저 뺀다(사용자 결정: 포상부터 돌려준다).
  - `revokeAwarded`: `award_used` 를 줄어든 `awarded` 안으로 자른다. 넘친 사용분은 부여 연차에서 쓴 것이 된다.
  - V31 은 이미 있는 행을 `LEAST(awarded, used)` 로 채웠다(운영 DB 가 없어 받은 시점 앞뒤를 가리지 않음).
  - 화면·촉진·리포트는 바꾸지 않았다(사용자 결정: 남은 포상을 따로 보여 주지 않고, 촉진은 포상 포함 합계).
- **흐름**(`award/AwardService`):
  - 신청 → 결재 대기. 자동 승인이 켜져 있으면 신청과 함께 승인(결재자 없음, `auto_approved`). 같은 항목은 기간에 한 번만(22-1장).
  - 승인·지급: 오늘(`Clock`)이 속한 기간(`LeavePeriodCalculator.yearOf`)의 잔액 행에 더하고 그 기간을 `applied_year` 로 남긴다.
  - 회수: 승인 상태이고 `applied_year` 가 아직 지금 기간일 때만. 끝난 기간은 409("…지난 기간의 포상은 회수할 수 없습니다"). 지난 기간에서 빼면 그 기간 잔여가 음수가 되어 다음 기간 `carried_over`(갚기)로 넘어가기 때문이다. 이미 써서 모자라면 잔여가 마이너스가 되는 것을 허용한다.
  - 철회: 본인·결재 대기만. 반려는 잔여를 바꾸지 않는다.
  - 지급: 최대 200명, 하나라도 대상이 아니면(관리 전용 계정·퇴사자·없는 직원) 아무에게도 주지 않는다.
- **동시 처리**: 잔액을 바꾸는 처리(신청 자동 승인·승인·지급·회수·철회)는 휴가와 같은 직원 잠금(`LeaveRequestRepository.lockEmployee`, 11장)을 잡고, 잠근 뒤 기록의 지금 상태를 DB 에서 다시 읽는다(`findCurrentStatus`). 지급은 id 순으로 잠근다. `leave_awards.version` 낙관적 락도 함께 지킨다.
- **소멸**: 따로 하는 일이 없다. 기간 정리(`LeaveGrantService.settlePreviousPeriods`)가 `remaining()` 을 소멸시키므로 남은 포상도 함께 소멸한다(이월 없음).
- **잔여 식을 쓰는 곳**: 대시보드·회사 현황 사용률 분모(부여 + 포상 + 이월), 회사 현황 직원별 표(포상 칸), 리포트 엑셀("추가일" = 포상, "전체 연차" = 연차 + 추가일), 촉진 대상의 부여 칸(`usable()`), 다음 기간 예약 한도(`LeaveRequestService.available` 에 `awarded`), 잔액 응답 `LeaveBalanceResponse.awarded`.
- **권한**: 항목·설정 조회·신청·내 기록·철회는 모든 직원, 항목 관리·자동 승인 스위치·목록·승인·반려·지급·회수는 `HR_ADMIN`·`SYSTEM_ADMIN`(`AwardController`). 팀장은 결재하지 않는다. 인사관리자 본인 건도 처리할 수 있고, 이벤트 로그에 `self_approve`("자가 승인")·`self_grant`("본인 지급")를 따로 남긴다. 자동 승인은 `auto_approve`.
- **알림·메일**(`award/AwardMessenger`, `mail/AwardMailTemplates`): 링크는 신청·철회 → 결재함 포상 결재 탭(`APPROVALS_PATH` = `/approvals?tab=award`), 자동 승인 → 포상 관리 기록 탭(`HISTORY_PATH`). 신청 → 재직 인사관리자·시스템 관리자, 승인·반려·지급·회수 → 받는 사람, 자동 승인 → 받는 사람(+ 인사관리자 알림만), 철회 → 인사관리자 알림만. 메일은 `LeaveMail` 이벤트(커밋 뒤 발송, 12장)로 보내고 대화(Message-ID)로 묶지 않는다. 알림 종류 `AWARD_*` 는 종 아이콘 색에 넣었다.
  - 승인·자동 승인·지급의 받는 사람 알림 내용과 메일 둘째 문장은 `AwardMailTemplates.notice`(지급 일수, 사용 기한, 소멸, 포상 먼저 차감 안내, 2026-10-27 사용자 문장 그대로)다. 사용 기한은 `AwardService.expiry` = `applied_year` 기간의 마지막 날(`LeavePeriodCalculator.period(...).end()`). 메일 표에 "사용 기한" 줄도 있다.
- **화면**: 정책 › 포상 · 경조사 · 공가의 "일반 포상휴가" 카드(`features/award/AwardItemsCard`), 내 휴가 › 포상 탭(`MyAwardsTab`, 기록만. 신청 창 `AwardApplyDialog` 은 `MyLeavesPage` 머리의 "포상휴가 신청" 버튼이 연다), 업무 › 결재함의 "포상 결재" 탭(`ApprovalsPage` 가 `AwardsPage` 의 `AwardApprovalTab` 을 보여 줌, `lib/pageSections.approvalTabs` 로 인사관리자·시스템 관리자에게만. 메뉴 배지 `PendingApprovalBadge` 도 포상 대기를 더함, 2026-10-27), 관리 › 포상 관리(`AwardsPage`: 지급·기록 · 회수·포상 항목). 지급의 부서·사람 고르기는 리포트 연차현황표와 같은 칸(`report/UsageExportTab` 의 `DepartmentPanel`·`PeoplePanel`·`usePickerPeople`)이다. 회수 창은 목록이 주는 지금 잔여(`remaining`)로 마이너스가 되는지 미리 경고한다.
- 테스트: `AwardServiceTest`(안내에 넘기는 사용 기한 포함), `AwardControllerAccessTest`, `LeaveGrantServicePeriodTest`(기산일 당일·전날 포상 소멸), `LeaveReportServiceTest`(추가일), `DashboardServiceTest`(사용률 분모), `LeaveBalanceAwardFirstTest`(포상 먼저 차감·취소·회수), `AwardMailTemplatesTest`(안내 문구)

알고 둔 한계:
- 장기근속 포상(자동, `granted` 에 포함)과 일반 포상(`awarded`)을 화면에서 합쳐 보이지 않는다(❓, 결정 기록).
- 포상 기록 목록은 페이지 없이 전부 준다(회사 규모가 작아서). 많아지면 페이지를 나눈다.

결정 기록: `docs/decisions/2026-10-23-general-award-leave.md`. 관련 코드: `award/`, `leave/domain/LeaveBalance`, `mail/AwardMailTemplates`, `features/award/`

## 22-1. 포상 자동 승인 한 번만과 포상 칸 한도

**포상 자동 승인 한 번만 = 직원 잠금을 잡은 뒤 "이 직원이 이 항목을 지금 기간에 이미 받았는지"를 DB 에서 세어, 받았으면 자동 승인 대신 결재 대기로 두는 방식이다.** (2026-10-28 보안 점검 M3, 사용자 승인)

- **문제**: 자동 승인이 켜져 있으면 직원이 30일짜리 항목으로 `POST /api/awards` 를 반복할 때마다 `awarded` 에 바로 더해졌다. `NUMERIC(6,3)` 한도(999.999)를 넘어 DB 오류가 날 때까지 쌓였고 휴가에 쓸 수 있었다.
- **세는 기준**(`LeaveAwardRepository.existsInPeriod`): 같은 `employee_id`·`item_id`·`applied_year`(지금 기간, `LeavePeriodCalculator.yearOf`)이고 상태가 `AwardService.ONCE_PER_PERIOD` = `APPROVED`·`REVOKED`. 결재 승인·자동 승인·지급(`GRANT`)을 가리지 않는다.
  - 회수(`REVOKED`)도 센다: 회수한 포상을 다시 신청해 자동 승인으로 되살리면 인사관리자의 회수 결정이 없던 일이 된다.
  - 반려·철회·결재 대기는 받은 적이 없어 세지 않는다(대기 신청은 `applied_year` 도 비어 있다).
  - 항목 기준은 `item_id` 다. 항목을 지우면 그 항목으로는 신청할 수 없으니 상관없다. 이름·일수를 바꿔도 같은 항목이다.
- **받았으면**: 신청은 막지 않고 결재 대기로 저장, 평소처럼 인사관리자에게 결재 요청(`AwardMessenger.requested`). 인사관리자는 평소처럼 승인·반려한다. 다른 항목, 다음 기간(기산일부터)이면 다시 자동 승인.
- **동시 신청**: 세기 전에 직원 잠금(`lockEmployee`, `pg_advisory_xact_lock`)을 잡는다. 같은 직원의 두 요청이 동시에 오면 뒤 요청은 잠금을 기다린 뒤(READ COMMITTED) 앞 요청이 커밋한 승인 기록을 보고 결재 대기가 된다.
- **포상 칸 한도**(`AwardService.addToCurrentPeriod`): 승인·지급·자동 승인 모두 이 한 곳에서 더한다. `awarded + 일수 > LeaveBalance.MAX_DAYS`(999.999)이면 400(`INVALID_INPUT`, "{이름}님의 이번 연차 기간 포상이 999.999일을 넘게 되어 더할 수 없습니다. …"). 지급은 한 트랜잭션이라 한 명이라도 넘으면 아무에게도 주지 않는다.
- **화면**: 신청 창 설명에 "같은 항목은 연차 기간에 한 번만 바로 승인되고, 그다음은 인사관리자가 결재합니다."를 붙였다. 자동 승인이 켜져 있는데 결재 대기로 돌아오면 "이번 연차 기간에 이미 받은 항목이라 인사관리자 결재로 넘겼습니다…" 안내(`MyAwardsTab` 의 `AwardApplyDialog`).
- 테스트: `AwardAutoApprovalOncePerPeriodTest`(첫째 자동·둘째 대기, 둘째도 결재하면 더함, 다른 항목은 자동, 기산일 전날·당일 경계, 회수·지급도 셈, 반려·철회는 안 셈, 잠금 → 세기 → 저장 순서, 꺼져 있으면 안 셈, 한도 넘으면 400·한도 안이면 더함, 결재 승인·지급도 400), `AwardServiceTest`. 실제 동시 요청(PostgreSQL) 테스트는 없다(Docker 테스트를 돌리지 않는 PC).

관련 코드: `award/AwardService.apply`·`addToCurrentPeriod`, `award/repository/LeaveAwardRepository.existsInPeriod`, `leave/domain/LeaveBalance.MAX_DAYS`

## 23. 직급 목록

**직급 = 인사관리자가 만든 `positions` 목록의 한 줄을 사용자가 `employees.position_id` 로 가리키는 방식이다.** (2026-10-27 사용자 결정, V32)

- **저장**(V32): `positions`(id, 이름 50자 `UNIQUE`, `sort_order`). `employees.position_id` 는 외래 키(인덱스 있음)이고 예전 글자 칸 `employees.position` 은 지웠다.
  - 옮기기: 지금 쓰인 값을 `TRIM` 해 빈 값을 뺀 `DISTINCT` 를 이름순으로 넣고, `TRIM(e.position)` 이 같은 행끼리 연결했다.
- **엔티티**: `Employee.position` 은 `@ManyToOne(LAZY) Position`. `getPosition()` 은 이름(String)을 돌려줘서 화면·메일·결재 표시(`MeResponse`, `TeamDtos`, `MailCcService`, `LeaveRequestService.AutoApproval` 등)는 바꾸지 않았다. id 는 `getPositionId()`(`EmployeeResponse.positionId`).
  - 부여는 `assignPosition` 하나뿐이고 `updateProfile(name, phone)` 은 직급을 받지 않는다. `UpdateMyProfile` 에 직급 칸이 없어 본인은 바꿀 수 없다.
- **규칙**(`position/PositionService`): 이름은 앞뒤 공백을 빼고 겹치면 409. 지우기는 쓰는 사용자 수(퇴사자 포함, `countEmployees`)가 0 일 때만, 아니면 409 로 인원을 알린다. 순서는 모든 id 를 한 번에 받아 0부터 다시 매기고, 목록과 맞지 않으면(그 사이 추가·삭제) 400.
- **사용자 쪽**: `EmployeeService.create/update` 가 `positionId` 를 찾고(없으면 400) `null` 이면 비운다. 엑셀 일괄 등록은 직급 칸 이름을 `findByName`(공백 제거)으로 찾고, 없으면 그 행만 오류다(`EmployeeExcelService.resolvePositionId`). 사용자 검색어의 직급은 `position.id IN (이름 LIKE 하위 질의)`라 직급 없는 사람이 조인으로 빠지지 않는다.
- **권한**: `/api/positions` 전부 `HR_ADMIN`·`SYSTEM_ADMIN`(`PositionController`). 사용자 추가·수정 창도 인사관리자만 연다.
- **화면**: 시스템 설정 › 직급(`features/policy/PositionTab`, 손잡이를 끌어 놓아 순서를 바꾼다(부서 관리와 같은 포인터 이벤트 방식, 키보드는 손잡이에서 ↑↓). 놓자마자 `setQueryData` 로 새 순서를 먼저 보여 주고 `PUT /positions/order` 실패 시 서버 값으로 되돌린다), 사용자 관리 창의 `components/PositionCombobox`(입력할 때마다 거르는 목록, ↑↓·Enter, 맨 위 "없음"), 개인 설정은 기본 정보에 직급을 읽기 전용으로만 보여 준다.
- **시드**: `CoreDataInitializer` 는 admin 에 직급을 넣지 않는다. `testenv/seed.ps1` 은 직급을 먼저 `POST /positions` 로 만들고 id 로 부여하고, `scripts/seed-demo-data.sql` 은 `positions` 에 넣은 뒤 `position_id` 를 이름으로 찾는다.
- 테스트: `PositionServiceTest`, `PositionControllerAccessTest`, `EmployeeExcelServiceTest`(목록에 없는 직급), `EmployeeServiceResignTest`(본인 수정은 직급을 바꾸지 않음)

결정 기록: `docs/decisions/2026-10-27-positions.md`. 관련 코드: `position/`, `employee/domain/Employee`, `employee/EmployeeExcelService`, `features/policy/PositionTab.tsx`, `components/PositionCombobox.tsx`

## 24. 연차 사용 현황 엑셀

**연차 사용 현황 엑셀 = 사용자가 준 양식(`연차_사용현황_2026.xlsx`)과 같은 자리·서식으로 POI 가 새로 그리고, 사용·남은 연차는 엑셀 수식으로 넣는 방식이다.** (2026-10-27 사용자 요청, 결정 기록 `docs/decisions/2026-10-27-report-excel-format.md`)

- **시트**: 첫 시트 이름은 연도("2026"), 그 뒤 직원마다 "이름_팀"(`WorkbookUtil.createSafeSheetName`, 31자·못 쓰는 글자 `_`, 대소문자 무시로 겹치면 `(2)`).
- **기준일**: 올해는 오늘, 지난해는 12월 31일. `balancesAsOf(기준일, false, false)`(퇴사자 포함, 관리 전용 계정 제외)로 직원마다 그날의 연차 기간과 잔액을 받는다.
- **자료**: 모든 직원 기간을 덮는 범위의 승인 휴가를 한 번에 읽고(`findApprovedBetween`), 직원마다 자기 기간으로 자른다.
  - 사용일 = `AnnualDeductionMode.DEDUCT` 종류만. 종일은 근무일마다 한 칸(달력일 기준 규정 휴가는 주말·공휴일도), 반차 0.5, 시간차는 `WorkdayCalculator.hoursOf` 시간 ÷ 8. 기산일에 걸친 휴가는 이번 기간 날만.
  - 경조사·공가 표 = 코드 `CONDOLENCE`·`OFFICIAL` 중 규정을 고른 신청, 병가 표 = 코드 `SICK`. 기간 안에 시작한 것.
  - **추가일 = 일반 포상(`awarded`)만**이다(2026-10-23). 경조사·공가·병가는 연차와 무관(미차감)이라 추가일·사용에 넣지 않고 아래 표에만 적는다(양식 안내 줄과 같음). 2026-10-27 사용자가 "경조사도 추가일에(공가·병가는 제외)"를 말했다가 보류했다(❓: 경조사 쓴 날을 사용에도 셀지 정해지지 않음).
- **칸 값**: 날짜는 엑셀 날짜 값(서식 `yyyy\-mm\-dd`). 요약 시트의 반차·시간차만 "날짜(반차)"·"날짜(2h)" 글자다. 사용 수식이 종일은 `COUNT`, 반차·시간차는 `COUNTIF("*(반차)")`·`COUNTIF("*(2h)")`로 세기 때문이다. 직원 시트의 반차·시간차는 날짜 값에 서식 `yyyy\-mm\-dd"(반차)"`를 건다. 직원 시트 연차 사용 내역의 구분은 연차·반차·시간차, 그 옆 시간구분은 종일 / 오전·오후(`LeaveRequest.halfSide()`) / 시간차 시각 `HH:mm ~ HH:mm`(`start_time`·`end_time`)이다(`UsedDay.kind`·`timeKind`, 2026-10-28 사용자 결정). 시각 없는 예전 시간차는 "2시간", 오전·오후를 모르는 반차는 "-". 사유는 J~K 합친 칸.
- **수식**: 요약 시트 전체 연차 `=G+H`, 사용 = `COUNT + COUNTIF(반차)×0.5 + (1h~7h 시간 합)/8`(양식은 3h 까지라 4h 이상이 빠져 7h 까지 넓힘), 남은 연차 `=I-J`. 직원 시트 연차 사용 = 연차 사용 내역 차감일수(G열) `SUM`, 사용률 `=IF(D=0,0,E/D)`, 경조사·공가·병가 = 각 표 일수 `SUM`.
  - **잔여 보정**: 시스템 잔여(`remaining()`)와 "연차 + 추가일 − 칸 합계"가 다르면(당겨쓴 연차 갚기 = 마이너스 이월, 소멸 등) 그 차이를 남은 연차·잔여 수식 뒤에 상수로 붙이고(`=I7-J7-2`) 요약 시트에 안내 줄을 단다.
  - `XSSFFormulaEvaluator.evaluateAllFormulaCells` 로 값을 미리 넣는다(미리보기·뷰어에서도 숫자가 보이게). 엑셀은 열 때 다시 계산한다(`setForceFormulaRecalculation`).
- **서식**: 글꼴 맑은 고딕, 맨 위 큰 제목 16pt 굵게·제목 줄 27pt(양식은 12pt, 2026-10-27 사용자 요청), 머리줄 남색(0E1D36)·흰 굵은 글씨, 줄 번갈아 F7F9FC, 사용일 칸 DCE8FB. 표의 모든 칸(머리줄·합친 칸 포함)은 상하좌우 가는 선이고 색은 양식의 선 색이다(`Styles.Line`: 표 줄 D5DCE6, 팀 묶음 끝 아래 7F8FA6, 머리줄 아래 남색, 사용일 칸 9FB8DE. 2026-10-27 사용자 요청: 양식의 아래 선만으로는 격자가 안 보였고, 검정 격자로 바꾸자 "양식 표 디자인은 없애지 말라"고 해 색을 되살림). 합친 칸은 안쪽 칸까지 같은 서식을 넣어 바깥 테두리가 끊기지 않는다. 표마다(머리줄 ~ 마지막 줄) 바깥 테두리는 조금 진한 선(7F8FA6, `Styles.outline`: 바깥 칸 서식을 그 변만 바꾼 복사본으로 바꿈, 2026-10-27 사용자 요청: 표끼리 구분). 같은 조합은 `Styles` 가 한 번만 만든다(엑셀 서식 수 한도). 조건부 서식 세 묶음(사용일 반차·시간차·예정, 신입 이름, 남은 연차 음수). 요약 시트 안내 줄 아래 "색 안내"(`COLOR_GUIDE`): 줄마다 C열 견본 칸(조건부 서식과 같은 색 상수 `HALF_FILL` 등을 함께 씀)과 D열 설명(2026-10-27 사용자 요청). 틀 고정은 하지 않는다(2026-10-27 사용자 요청, 회색 고정선이 보여서). 자동 필터도 걸지 않는다(같은 날 요청, 머리줄의 거르기 단추가 좁은 칸 글씨를 가림). 화면 눈금선은 보인다(같은 날 요청, 빈 칸에도 칸 선이 보이게. 양식은 숨김), 인쇄에는 넣지 않는다. A4 가로 인쇄(요약 3쪽 너비, 직원 시트 1쪽), 머리말·꼬리말("사내 한정"), 인쇄 제목 6행·B:K.
- **파일 이름**: `연차_사용현황_연도.xlsx`(`filename*=UTF-8`), 한글을 못 읽는 프로그램에는 `leave-usage_연도.xlsx`.
- 테스트: `LeaveReportServiceTest`(양식 자리·문구, 틀 고정 없음, 칸마다 상하좌우 테두리, 사용일 값과 수식, 1~7h, 기간 밖·비차감 종류 제외, 잔여 보정, 정렬과 팀 칸 합치기, 고른 대상과 직원 시트, 경조사·공가·병가 표, 직원 시트 기본 정보·요약·내역·예정 파란 글씨, 구분·근속, 시트 이름, 25칸 넘김, 조건부 서식, 색 안내 견본·설명, 팀장 범위), `SystemAdminManagementAccessTest`(파일 이름)

관련 코드: `report/LeaveReportService`, `report/ReportController`, `frontend/src/features/report/UsageExportTab.tsx`
