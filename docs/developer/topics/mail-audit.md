# 개발자 문서 — 메일과 이벤트 로그

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 12. 메일과 알림

**메일 = 데이터 저장이 끝난 뒤(커밋 후) 별도 스레드에서 보내는 방식이다.**

- **실패해도 요청은 성공**: 메일 서버가 느리거나 실패해도 신청·승인 같은 요청은 성공한다. 저장이 취소되면 메일도 나가지 않는다.
  - 예외 하나: 엑셀 파일 비밀번호 메일(`ExportPasswordMailService`)은 요청 안에서 바로 보내고, 실패하면 요청도 실패한다(파일을 주지 않음, 24-1장).
- **공통 틀**: 모든 메일은 `MailLayout` 을 쓴다(제목, 표, 버튼 링크).
  - HTML 모양(2026-10-27, 사용자 시안 "포상 승인 완료" 그대로): "MLsoft | 연차관리 시스템" 머리 → 둥근 상태 표시 + 큰 제목(제목에서 " 안내"를 떼고, "…승인"이면 " 완료"를 붙임) + 부제(첫 문장에서 이름을 뺀 "아래와 같이 …", 아니면 "아래 내용을 확인해 주세요.") → 옅은 색 안내 상자(첫 줄의 이름·처리 낱말은 상태 색, 나머지 줄의 날짜·일수는 굵게) → 둥근 표(처리 상태는 알약) → 파란 버튼과 "버튼이 눌리지 않으면 주소를 복사해 여세요" 줄.
  - 색은 표의 처리 상태로 정한다(`MailLayout.lookOf`): 승인·지급·등록 완료 초록, 결재 대기·취소 요청 주황, 반려·강제 취소·회수 빨강, 취소 완료·신청 취소·자동 취소 회색, 처리 상태가 없으면 제목에 "실패"면 빨강, 그 밖은 파랑.
  - 메일 앱 호환: 지메일은 SVG 를, 아웃룩은 flex 를 지우므로 배치는 표(table)로만 하고 상태 표시는 글자(✓ ✕ … ↺ i !)다. 아웃룩 데스크톱은 둥근 모서리 없이 각지게 보인다. 글자 본문(text)은 그대로다.

**휴가 결재 메일 대화 = 신청 건마다(묶음 신청은 묶음마다) 신청자 대화와 결재자 대화의 첫 메일 Message-ID 를 정하고, 그 뒤 메일은 그 대화에 답장(In-Reply-To·References·"RE: 같은 제목")으로 다는 방식이다.**

- **첫 메일 ID**: `<leave-{신청 번호}-{신청 시각}.applicant|approver@{보내는 주소의 도메인}>`. 신청 시각을 넣어 DB 를 초기화해도 같은 번호의 옛 대화와 섞이지 않는다. `JavaMailSenderImpl` 은 미리 정한 ID 를 그대로 보낸다.
- **두 대화**: 신청자 대화는 접수(또는 직접 등록·자동 승인) → 승인·반려·취소 결과, 결재자 대화는 결재 요청(또는 자동 승인 안내) → 철회·취소 요청.
  - 답장의 References 에는 두 대화의 첫 메일 ID 를 모두 넣는다. 결과 메일을 담당 팀장이 참조(CC)로 받아도 팀장 메일함의 결재 요청 대화에 붙는다.
  - Gmail 은 제목도 맞아야 같은 대화로 묶으므로 제목은 건마다 하나다("[연차관리] 휴가 - 홍길동 연차 2026-10-14", 답장은 "RE: " 를 붙임).
- **같은 ID 를 두 번 쓰지 않는다**: 자동 승인을 켜는 순간·기동 때 처리하는 결재 대기 건은 접수 메일이 이미 첫 메일이라 승인 메일을 답장으로 보낸다.
- **묶음 신청(2026-10-23 사용자 답변)**: 묶음이 둘 이상인 `createMany` 는 건마다 `batch_root_id`(V23, 묶음의 첫 신청 ID, 첫 신청은 자기 ID)를 남기고 대화를 묶음 하나에 둘로 한다.
  - ID 는 `<leave-batch-{첫 신청 번호}-{첫 신청 시각}.…>`, 제목에는 그 메일이 안내하는 건의 날짜만("… 연차 10/10", 답장 "RE: … 연차 10/14", `LeaveMailTemplates.Batch.dates`). 날짜는 M/d, 연도가 걸치면 yyyy/M/d. 2026-10-26 2차 테스트 M-02 피드백으로 바꿨다(그 전에는 묶음 전체 날짜 "10/10, 10/14", 5개 넘으면 "외 N건"). 답장 관계는 In-Reply-To·References 로만 잇는다. Gmail 은 제목이 다르면 한 대화로 묶지 않아 날짜마다 따로 보일 수 있다(사용자가 고른 쪽).
  - 신청 메일은 `LeaveMessenger.BatchMail` 에 모았다가 묶음을 다 저장한 뒤(묶음 첫 신청 ID 가 정해진 뒤) 날짜순으로 건마다 보낸다. 가장 이른 날짜 메일이 묶음 ID 를 쓰는 첫 메일, 나머지는 그 답장이고 표에는 그 건의 기간만 나온다(2026-10-26 사용자 결정: 하나씩 신청할 때처럼 앞 메일에 답장으로. 그 전에는 묶음 한 통에 날짜·건수·합계 줄). 앱 알림은 건마다 바로 보낸다.
  - 자동 승인 묶음은 승인 메일·자동 승인 안내도 같은 방식(첫 날짜가 첫 메일, 나머지는 답장)이다. 참조 안내도 자동 승인된 건마다 한 통이고 가장 이른 날짜 안내가 `<leave-batch-….cc@도메인>` 첫 메일, 나머지는 그 답장이다(`LeaveMailTemplates.ccThreaded`, `LeaveCcMail.messageId/inReplyTo`. 2026-10-26 전에는 날짜·건수·합계를 담은 한 통). 일부만 승인 검사에 걸리면 날짜순으로 접수 메일과 승인 메일이 섞여 가고 첫 통만 첫 메일이다.
  - 그 뒤 건마다의 메일(승인·반려·철회·취소 요청·취소 결과·강제 취소·금지 기간 처리)은 `batch_root_id` 로 묶음의 첫 건을 읽어 같은 ID 로 답장한다. 제목·표에는 그 건의 날짜만 나온다. 나중에 따로 승인한 건의 참조 안내는 대화 없는 한 통이다.
  - 인사관리자 `registerMany` 도 묶음이 둘 이상이면 같은 방식이다(2026-10-27 M-08 피드백): `register(…, batch)` 가 `joinBatch`, `LeaveMessenger.registered(…, batch)` 는 알림만 보내고 모았다가 `sendBatch` → `sendRegisteredBatch` 가 날짜순으로 등록 안내(`registered`/`registeredPast` 의 `first`)와 참조 안내(`ccThreaded`)를 첫 메일 + 답장으로 보낸다.
  - 묶음이 하나뿐인 `createMany`·`registerMany`, 단건 신청·등록은 건마다 대화다.
- **지난 날짜 등록(2026-10-23 사용자 답변)**: 인사관리자 직접 등록의 시작일이 오늘(`Clock`) 이전이면 승인 안내 대신 등록 전용 메일(`registeredPast`: 등록한 사람 줄, 처리 상태 "등록 완료")을 보내고, 참조 안내도 "휴가 등록 안내"로 쓴다. 오늘 이후 등록은 지금 메일(등록 안내, 승인 완료) 그대로다.
- 테스트: `LeaveMailTemplatesTest`, `LeaveMessengerBatchMailTest`, `LeaveRequestServiceManyTest`, `LeaveRequestServiceDateRangeTest`

알고 둔 한계:
- 첫 메일은 저장 직후 메모리의 신청 시각으로, 나중 메일은 DB 에서 읽은 시각으로 ID 를 만든다. PostgreSQL 은 시각을 마이크로초로 반올림하므로 밀리초 경계에 걸리면(드묾) 나중 메일이 새 대화처럼 보일 수 있다. 메일은 정상으로 간다. 묶음 신청 전부터 있던 방식이다.

**휴가 메일 참조 = 캘린더가 바뀌는 사건마다 신청자가 고른 사람(없으면 재직자 전원)에게 숨은 참조 안내 한 통을 따로 보내는 방식이다.** (개인 설정)

- **저장**: `employee_mail_cc(employee_id, cc_employee_id)`(V16). PK 두 칸, 본인 금지 CHECK, 직원 행을 지우면 함께 지운다. 퇴사자 행은 지우지 않고 조회 때 뺀다(복직하면 다시 받음). 키뿐인 표라 엔티티 없이 JdbcTemplate 으로 다룬다.
- **API**: `GET·PUT /api/employees/me/mail-cc`, `GET /api/employees/me/mail-cc/candidates`. 로그인한 본인 것만(주소에 다른 사람 ID 가 없다). 최대 200명. 저장은 실시간 신호를 본인에게만 보낸다.
- **화면**: 개인 설정(`/settings?tab=mail-cc`)에서 리포트 › 연차현황표와 같은 두 상자(왼쪽 부서 트리·오른쪽 사람 목록)로 고른다. 부서를 체크하면 그 부서(하위 포함) 후보가 함께 체크되고, 해제하면 함께 풀린다. 부서는 고르는 도구일 뿐 저장은 사람 목록이라, 나중에 그 부서에 들어온 사람은 자동으로 들어가지 않는다.
- **받는 사람**: 받을 수 있는 사람 = 재직·관리 전용 계정 아님·메일 주소 있음. 고른 사람 중 받을 수 있는 사람이 있으면 그들, 없으면 재직자 전원. 그다음 담당 팀장(결과 메일 참조로 이미 받음)·처리한 사람을 뺀다. 고른 사람이 팀장뿐이면 아무에게도 안 보낸다(전원으로 넓히지 않음).
- **보내는 사건**: 승인, 강제 등록, 취소 확정(본인 확정 취소 포함, 팀장이 없어도), 강제 취소, 금지 기간 자동 취소, 자동 승인·취소 자동 승인(11-3장). 신청·반려·취소 요청·취소 반려·철회·대기 강제 취소·금지 기간 자동 반려·날짜 지나 자동 취소는 캘린더가 바뀌지 않아 보내지 않는다.
- **숨김 종류**: "동료에게 휴가 종류 비공개"(SEC-L15, 예전 이름 "동료에게 종류 숨기기") 종류는 고른 사람이 아닐 때 종류를 "휴가"로 보낸다(경조사 규정 이름도 뺌). 제목에는 종류를 넣지 않고, 신청 사유는 본문에도 없다.
- **발송**: 받는 사람 칸은 보내는 주소, 실제 받는 사람은 BCC(공지 메일과 같은 방식). 한 명씩 보내면 전원일 때 사건마다 수십 통이고, 표에 수신자 줄을 넣는 개인화가 필요 없다. 결재 대화(Message-ID)에는 묶지 않는다. 메일 기록 종류는 "휴가 참조 메일".
- 테스트: `MailCcServiceTest`, `LeaveMessengerMailCcTest`, `MailCcControllerAccessTest`, `MailCcRepositoryIntegrationTest`, `LeaveMailServiceTest`

**일정 안내 메일 = 일정을 저장·삭제하는 요청에 사용자가 쓴 메일(받는 사람·제목·내용)을 함께 보내, 같은 트랜잭션이 커밋된 뒤 고른 사람에게 숨은 참조 한 통으로 보내는 방식이다.** (2026-10-23, V24)

- **요청**: `POST /api/calendar/events`·`/events/batch`·`PUT /events/{id}` 본문의 `notice`, `DELETE /events/{id}` 의 선택 본문(`EventNotice`). `notice = {sendMail, recipients{departmentIds, employeeIds}, subject, body}`.
  - `notice` 가 없으면 예전 동작이다: 범위 전체에 알림 + 자동 공지 메일(`AnnouncementMessenger.event`). 예전 스크립트·테스트가 그대로 돈다.
  - `sendMail=false`("메일 없이 저장")면 알림만, `true` 면 알림 + 작성 메일.
- **알림 받는 사람**: 참석 대상(`calendar_event_attendees`, 팀 또는 사용자 한 줄씩)이 있으면 참석 대상, 없으면 범위(변경이면 전·후). 바뀐 것이 없는 수정(제목·기간·범위·시각·상세 내용·참석 대상 모두 같음)은 알림을 보내지 않는다. 삭제는 참석 대상 행이 함께 지워지므로 지우기 전에 읽는다.
- **메일 받는 사람**: `AnnouncementMessenger.resolve` 가 팀 → `findSubtreeIds`(하위 팀) → `findIdsByDepartmentIdIn`(팀장은 맡은 팀 모두에 소속)으로 사람을 모으고 사용자 ID 를 더한다. 재직자·메일 주소 있음만, 중복 없이. 고른 사람에 처리한 본인이 있으면 본인도 받는다.
- **받는 사람 권한**(2026-10-28 보안 점검 M4, 사용자 결정): 팀장은 받는 사람도 참석 대상과 같은 기준(맡은 부서 `findByLeadId` → `findSubtreeIds` 안의 팀, 그 부서 중 한 곳에 소속된 사람)만 고를 수 있다. `validateNotice` 가 `sendMail=true` 일 때 `requireLedTeams`(참석 대상 `authorizeAttendees` 와 같은 도우미)로 보고, 어기면 403 "맡은 팀(하위 포함) 사람에게만 안내 메일을 보낼 수 있습니다.". 등록·묶음 등록·수정·삭제 모두 저장·삭제 전에 본다. 인사관리자 이상은 제한 없다. 전에는 팀·사용자가 있는지만 봐서 팀장이 최상위 부서를 넣어 직접 쓴 메일을 재직자 전원에게 보낼 수 있었다.
  - 화면: `AudiencePicker`(받는 사람 칸)가 `attendeeDepartmentIds` 로 팀·사람을 거르고(`allowedDepartments`·`withinAllowed`), `EventForm.defaultRecipients` 는 팀장에게 범위 밖 참석 대상을 빼고, 남는 것이 없으면 "전 직원" 대신 맡은 팀 중 가장 위의 팀으로 채운다.
  - 테스트: `CalendarServiceNoticeRecipientScopeTest`(최상위 부서·범위 밖 사람·섞은 팀 403, 맡은 팀·하위 팀 통과, 인사관리자 제한 없음, 메일 없이 저장은 안 봄, 묶음·수정·삭제도 403).
- **상한**: 받는 사람 500명(`MAX_MAIL_RECIPIENTS`, 넘으면 400 `INVALID_INPUT`, 저장도 되돌린다). 요청 안 목록은 팀·사용자 각 200개, 제목 200자, 내용 5000자(`@Size`, 요청 1MB 필터와 따로).
- **내용**: 사용자 입력 그대로 보낸다. HTML 은 `MailLayout.letterHtml` 이 다른 시스템 메일과 같은 머리·큰 제목(사용자가 쓴 제목 그대로, 파란 안내)을 넣고, 본문은 이스케이프하고 줄바꿈만 `<br>` 로 바꿔 안내 상자에 넣은 뒤 "캘린더 보기" 버튼을 붙인다(표 없음, 2026-10-27 새 모양). 글자 본문도 제목 줄 + 빈 줄로 시작한다(2026-10-26 사용자 요청: 본문이 "안녕하세요"로 시작해 무슨 메일인지 몰랐다). 제목에 "[연차관리]" 를 붙이지 않는다. 메일 기록 종류는 "공지 메일".
- **여러 날짜**: 묶음마다 일정·알림, 메일은 끝에 한 통.
- **선택지**: `GET /api/calendar/audience-options`(팀장 이상) = 모든 부서(id·이름·상위) + 재직자(퇴사자·관리 전용 계정 제외, 이름·팀·직위). 이메일은 주지 않는다. `/api/employees` 검색은 팀장이면 담당 부서로 제한돼 따로 뒀다.
- **일정 상세**: `GET /api/calendar/events/{id}`(로그인한 누구나, 서비스가 `isVisible` 로 캘린더에서 볼 수 있는 등록 일정만 준다. 아니면 404) = 제목·기간·시각·상세 내용·등록한 사람·참석 대상 이름. 일정을 누른 보기 창(`EventViewDialog`)과 수정 창이 함께 쓴다.
- **상세 내용 = 메일 내용**(2026-10-26 사용자 결정, V28 `calendar_events.content` VARCHAR(5000)): 등록·수정 요청의 `content` 에 화면이 메일 창의 메일 내용을 늘 넣는다("메일 없이 저장"도). 수정은 `notice` 가 있는 요청만 `content` 를 바꾸고, 예전 요청(안내 없음)은 그대로 둔다. 화면은 패널(날짜·참석 대상) → 안내 메일 창(제목·시각·메일 내용)의 두 단계이고, 수정하면 저장된 제목·시각·내용이 메일 창에 채워진다. 제목 = 메일 제목(수정·삭제 메일은 화면이 "[변경] "/"[취소] "를 붙여 `notice.subject` 로 보낸다).
  - **시각**(V30 `start_time`·`end_time` TIME, 제약 `chk_calendar_events_time`: 끝은 시작이 있을 때만): 요청의 `startTime`·`endTime`("HH:mm", 비우면 종일). `validateTimes` 가 끝만 있는 요청과 하루 일정에서 끝 ≤ 시작을 400 으로 막는다. 수정은 `content` 처럼 `notice` 가 있는 요청만 바꾼다. 응답(`EventResponse`·`DayEvent`·`EventDetail`)에 실어 달력 막대 툴팁·날짜 상세·휴대폰 요약·보기 창에 "10:00 ~ 11:30" 으로 보인다(`eventTimeText`).
  - 같은 날 잠깐 있던 "일정 내용 작성" 창과 장소·내용·비고 칸(V24 `location`·`description`·`note`)은 V27 에서 지웠다. 시각 칸도 V27 에서 지웠다가 V30 에서 되살렸다(2026-10-26 사용자 결정: 제목·시각·내용을 메일 창 한 곳에서). `all_day` 는 달력 막대 표시용으로 그대로 둔다.
- 테스트: `CalendarServiceEventNoticeTest`, `CalendarServiceNoticeRecipientScopeTest`, `AnnouncementMessengerComposedMailTest`, `CalendarControllerEventNoticeAccessTest`
- 관련 코드: `calendar/CalendarService`, `notification/AnnouncementMessenger`, `mail/AnnouncementMailTemplates.composed`, `features/calendar/EventForm.tsx`·`EventMailDialog.tsx`·`AudiencePicker.tsx`·`AudienceDialog.tsx`

**범위 없는 일정 = 요청에 `scope` 가 없으면 일정을 COMPANY·부서 없음으로 저장하고, 보이는 사람·알림 받는 사람을 참석 대상 행(`calendar_event_attendees`)으로 정하는 방식이다.** (2026-10-26 사용자 결정, 마이그레이션 없음)

- **구분**: `CreateEvent.scope` 가 null 이면 새 방식, 있으면 예전 방식(범위 검사 `authorizeScope`, 색 기본 `#4f46e5`). 화면은 scope·departmentId·colorHex 를 보내지 않는다. `scope` 칸은 DB 에 그대로 두었다.
- **보이기**(`isVisible` + `Attendance`): 참석 대상 행이 있는 등록 일정은 인사관리자 이상·만든 사람·참석 대상만 본다. 참석 대상 = 사용자 행이 나이거나, 팀 행이 내 소속 부서 또는 그 상위 부서(팀은 하위 포함이라). 행이 없으면 예전 범위 규칙(COMPANY 는 모두). 기간 조회는 `findByEventIdIn` 으로 행을 한 번에 읽는다.
- **응답**: `EventResponse.attending`(내가 참석 대상, 화면 "개인" 탭), `attendeeDepartmentIds`(참석 대상 사람의 소속 부서 + 팀 행, 화면 "부서" 탭). 만든 사람은 `editable` 이지만 `attending` 은 아니다.
- **권한**(`authorizeAttendees`): 인사관리자 이상은 무엇이든(비우면 전 직원). 팀장은 비울 수 없고("전체 일정은 인사관리자만…"), 팀·사람이 모두 맡은 부서(`findByLeadId` → `findSubtreeIds`) 안이어야 한다(사람은 소속 부서 중 하나). 아니면 403. 수정·삭제는 `canEdit`(COMPANY 라 만든 사람·관리자).
- **선택지**: `GET /audience-options` 에 `attendeeDepartmentIds`(인사관리자 이상 null = 제한 없음, 팀장은 맡은 하위 트리). 고르기 창(`AudienceDialog`)이 팀·사람을 이것으로 거른다.
- **색**(`autoColor`): 새 일정마다 `EVENT_COLORS`(8색, 기본 휴가 종류 색과 먼 진한 색) 중 사용 중인 휴가 종류 색과 redmean 거리 `MIN_COLOR_DISTANCE`(120) 미만인 색을 빼고(다 빠지면 전체), 같은 기간과 겹치는 등록 일정이 가장 적게 쓴 색(같으면 앞 색). 2026-10-27 사용자 요청(예전 첫 색이 연차와 같은 #4f46e5). 2026-10-28 연차 기본 색이 로고 파랑 #20529c 로 바뀌어 가까워진 후보 셋(#0f766e·#1e3a8a·#475569)을 #134e4a·#581c87·#374151 로 바꿈. 수정은 원래 색 유지. 테스트: `CalendarServiceAttendeeScopeTest` "자동_색은…", "일정_색_후보는…".
- **화면 흐름**: 추가 창에서 참석 대상 창의 "다음"(`AudienceField.onContinue`)은 대상을 넣고 다른 필수 칸이 다 차 있으면 바로 안내 메일 창을 연다.
- 알고 둔 한계: 예전 부서 일정(개발 DB 1건)은 고칠 때까지 예전 규칙으로 보인다. 팀 행이 남은 예전 일정은 화면이 열 때 사람으로 펼쳐 저장한다.
- 테스트: `CalendarServiceAttendeeScopeTest`(12건), `CalendarControllerEventNoticeAccessTest`
- 결정 기록: `docs/decisions/2026-10-26-event-attendee-visibility.md`

**화면 알림 = DB에 알림을 저장하고, 상단 종 아이콘이 1분마다(보이는 탭만) 새로 불러오는 방식이다.** 실시간 신호(6장)가 오면 바로 불러온다. 알림의 `type`·`link` 가 버튼과 제목 색을 정한다.

결정 기록: `docs/decisions/2026-10-20-auto-approval-and-mail-cc.md`. 관련 코드: `mail/*MailService`, `mail/LeaveMailTemplates`, `employee/mailcc/MailCcService`, `leave/LeaveMessenger`, `notification/`, `components/NotificationBell.tsx`, `components/DepartmentPersonPicker`

변경 이력:
- 2026-10-23: 묶음 신청의 메일을 묶음 한 통 + 답장으로 바꿨다(V23 `batch_root_id`). 지난 날짜 직접 등록에 등록 전용 메일을 넣었다. 자동 승인을 켤 때 처리한 결재 대기의 승인 메일이 접수 메일과 같은 Message-ID 를 다시 쓰던 것을 답장으로 고쳤다.

## 12-1. 연차 사용 촉진

**연차 촉진 = 지금 연차 기간의 사용 기한이 가까운데 남은 연차가 있는 재직자에게 앱 알림과 메일을 보내고, 발송 이력을 `promotion_notices` 에 남기는 방식이다.** 수동(관리자가 고름)과 자동(매일 09:00, 정책에서 켰을 때) 두 길이 같은 발송을 쓴다.

- **대상**(`targets(months)`): 오늘이 속한 연차 기간의 사용 기한(`LeavePeriodCalculator.period().end()`: 입사일 기준이면 다음 기념일 전날, 회계연도 기준이면 회계연도 끝)이 오늘 + N개월(1~6) 이내이고 `remaining() > 0` 인 재직자. 관리 전용 계정도 든다. 결재 대기 일수는 빼지 않고 따로 보여 준다(`pending`). 잔액 행이 없는 직원은 빠진다. 사용 기한이 가까운 순.
- **수동 발송**(`POST /api/leave/promotion/send`, 인사관리자 이상): 시스템 설정 › 자동화 › 촉진에서 개월 수·검색어·부서로 거른 목록에서 고른다. 보낼 때 대상 여부를 다시 확인해 그 사이 다 썼거나 기한이 지난 사람은 `skipped` 로 뺀다.
- **자동 발송**(`autoSend`, `LeaveAccrualScheduler` 09:00, `JobRunRecorder.PROMOTION_AUTO`): 정책 `promotion_enabled` 가 켜져 있을 때만. 발송 시기는 `promotion_months`(쉼표 구분, 기본 "6,2" = 사용 기한 6개월 전·2개월 전, 1~6 사이 값만, 큰 값부터).
  - 직원마다 지금 들어와 있는 시기 중 가장 가까운 것(가장 작은 개월 수)으로 한 번만 보낸다. 시기를 늦게 켜서 여러 시기에 한꺼번에 들어와 있어도 한 번이다.
  - 같은 시기 창(사용 기한 − N개월 이후)에 이미 보낸 이력(수동 포함)이 있으면 건너뛴다(`alreadySent`). 다음 시기가 오면 다시 보낸다.
  - 자동화 탭에서 시기를 바꾸는 동안 "지금 실행하면 보낼 대상"을 미리 본다(`autoPreview`).
- **보내는 것**(`deliver`): 앱 알림 `LEAVE_PROMOTION`("연차 사용 촉진 안내", 남은 일수·결재 대기·사용 기한·남은 기간, 링크 내 휴가) + 메일(`PromotionMailTemplates.promotion`, 보낸 사람 줄은 관리자 이름 또는 "자동 발송 (사용 기한 N개월 전 안내)"). 메일 주소가 없으면 알림만. 메일은 커밋 뒤 한 사람씩(12장).
- **이력**(`promotion_notices`): 직원, 잔액 연도, 사용 기한, 그때 남은 일수, 남은 날수, 보낸 주소, 보낸 관리자(자동이면 없음), 자동 시기. 대상 목록에 "보낸 횟수·마지막 발송"으로 보인다.
- **오늘**: `LocalDate.now()`(기본 시간대 Asia/Seoul). 기간 계산의 `Clock` 과 다르다(11-2장 한계와 같다).
- 테스트: `LeavePromotionServiceTest`, `LeavePromotionControllerAccessTest`, `LeaveAccrualSchedulerTest`

알고 둔 한계:
- 촉진은 안내일 뿐이다. 소멸한 연차의 수당 처리는 시스템이 판단하지 않는다(10장 한계).

관련 코드: `leave/LeavePromotionService`, `leave/LeavePromotionController`, `leave/domain/PromotionNotice`, `mail/PromotionMailTemplates`, `batch/LeaveAccrualScheduler`, `features/policy/AutomationTab`

## 13. 이벤트 로그 (감사 기록)

**이벤트 로그 = AOP 로 모든 데이터 변경 요청을 가로채 누가·언제·무엇을·성공했는지 자동으로 남기는 방식이다.**

- **기록 대상**: `/api/**` 의 POST/PUT/PATCH/DELETE 와 백업 파일 내려받기(GET `.../download`). 엑셀 내보내기는 2026-10-30부터 POST(`.../export`, 본문에 사유, 24-1장)라 변경 요청과 함께 남는다(`/export` 로 끝나는 GET 도 생기면 남기는 규칙은 그대로 둔다). 권한이 없어 거부된 시도도 실패로 남는다.
- **컨트롤러가 덧붙이는 문구**(`AuditNotes`, 2026-10-30): 컨트롤러가 처리 중에 요청 속성으로 문구를 넘기면 `AuditAspect` 가 처리가 끝난 뒤(성공·실패 모두) 상세 끝에 " · 문구"로 붙인다. 엑셀 내보내기가 사유·비밀번호 받는 사람 이름·조회 조건을 이렇게 남긴다(예: "연차현황표 엑셀 내보내기 · 사유: 연말 점검 · 비밀번호 받는 사람 홍길동 · 연도 2026 · 직원 ID 8"). 비밀번호는 넣지 않는다.
- **별도 트랜잭션(`REQUIRES_NEW`)으로 저장하는 이유**: 요청이 실패해 본 트랜잭션이 롤백돼도 "실패했다"는 기록은 남아야 한다. 같은 트랜잭션이면 함께 사라진다. `AuditAspect` 는 예외를 잡아 실패로 기록한 뒤 다시 던진다.
  - 대가: 기록하는 동안 DB 연결을 하나 더 쓴다. 로그인을 한 트랜잭션으로 묶었을 때 연결 풀이 바닥난 이유다(4장 SEC-M1). 그래서 로그인·비밀번호 찾기는 트랜잭션 밖에서 기록한다.
  - 반대로 "성공했을 때만" 남겨야 하는 기록(결재·강제 취소·팀장 교체·금지 기간 처리·공휴일 재계산)은 `afterCommit` 으로 커밋 뒤에 남긴다(`auditAfterCommit`, `DepartmentLeadSync`, `HolidayImpactService`). 동시 결재로 롤백된 승인이 성공으로 남지 않게 하려는 것이다.
- **새 API를 만들면** 화면에 보일 이름표를 `AuditLabels` 에 단다.
- **동작·대상·번호를 정하는 기준**: 요청이 실제로 맞은 컨트롤러 경로 패턴(예: `/api/leave-requests/{id}/approve`)으로 동작·대상을 정한다. 번호는 경로 변수 중 마지막 숫자 값을 숫자로 풀어 정한다(`0000…02` → `2`, 서버가 실제로 처리한 대상). 패턴이 없으면 디코딩한 주소(`RequestPaths`)의 글자로 정한다.
- **상세 = 주소가 아니라 한글 설명이다(2026-10-22 사용자 요청)**: `AuditDescriptions` 의 "메서드 + 경로 패턴" 목록으로 "사용자 정보 수정"·"부서 삭제"처럼 적고, 목록에 없으면 "대상 동작"(예: "공휴일 수정")으로 적는다. 내보내기는 사유·받는 사람·조회 조건을 읽기 쉽게("연차현황표 엑셀 내보내기 · 사유: … · 비밀번호 받는 사람 … · 연도 2026 · 직원 ID 8, 2", 2026-10-30 전 GET 기록은 주소의 조건만), 백업 내려받기는 파일 이름을 붙인다. 실패하면 화면에 보인 안내(BusinessException)는 그 문장만, 그 밖의 예외는 종류와 메시지를 붙인다. 새 엔드포인트를 만들면 `AuditDescriptions` 에도 한 줄 넣는다(2026-10-22 이전 기록은 주소 그대로 남아 있다).
- **칸 길이 = 저장 직전 한 곳(`AuditService`)에서 자르는 방식이다.** 사용자 100, 동작 60, 대상 60, 번호 60, 상세 1000자(`AuditLog` 상수 = DB 칸 길이). 상세가 잘리면 끝에 "…(잘림)"을 붙이고 붙인 결과도 1000자 이하다. PostgreSQL 이 받지 않는 NUL 문자(코드 0, 주소에서는 `%00`)는 지운다. 이모지를 반으로 자르지 않는다.
  - 로그인 기록·복원 기록·메일 기록 등 `AuditService` 를 쓰는 모든 경로에 같이 적용된다.
  - 기록에 실패해도 요청은 막지 않는다(사용자 결정). 대신 ERROR 로그를 남긴다.
- **확인 (2026-10-20, 사본 DB)**: `PATCH /api/employees/{0×70}2/password` → 행 생김, 번호 "2". `export?pad=A×1100` → 상세 1000자. `export?pad=a%00b` → 행 생김(상세 "…pad=ab"). 정상 요청(비밀번호 재설정·내 정보 수정·알림 읽음·리포트 내보내기·결재 반려)의 동작·대상·번호와 이벤트 로그 화면 이름표는 전과 같았다. 테스트: `AuditServiceTest`, `AuditAspectTest`, 실제 PostgreSQL `AuditLogIntegrationTest`

알고 둔 한계:
- **지운 대상의 이름은 남지 않는다.** 상세는 "직급 삭제" 같은 동작 설명과 번호뿐이고 `audit_logs` 는 다른 표를 가리키지 않아(외래 키 없음, 번호는 글자), 지운 뒤에는 로그만으로 무엇이었는지 알 수 없다. 2026-10-27 사용자 결정으로 그대로 둔다. 필요해지면 삭제 전에 이름을 읽어 상세에 붙인다.

관련 코드: `audit/AuditAspect`, `audit/AuditService`, `audit/domain/AuditLog`(칸 길이 상수), `audit/AuditLabels`

변경 이력:
- 2026-10-14 SEC-M4: 넘치는 값이 그대로 INSERT 돼 "value too long" 으로 기록이 실패했고, 요청은 성공했다. 그래서 0 을 70개 붙인 직원 번호로 비밀번호 재설정을 하거나, 조회 조건을 1000자 넘게 붙여 직원 엑셀을 내려받으면 이벤트 로그에 남지 않았다. `%00` 을 넣어도 같았다. 저장 전에 자르고, 경로는 맞은 패턴으로 판단하게 했다.
