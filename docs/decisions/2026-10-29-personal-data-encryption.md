# 개인정보 칸 암호화 (백엔드 암호화)

- 날짜: 2026-10-29
- 결정한 사람: 사내 프로그램 담당 선임 개발자(지시), 사용자. 적용 방법은 우리 판단
- 상태: 범위와 방식은 정함, 구현 전. ❓ 표시는 아직 정하지 않은 것
- 바뀔 것: 개인정보가 들어 있는 DB 칸을 백엔드가 암호화해서 저장하고, 읽을 때 복호화한다

## 배경

다른 개발자가 만든 사내 프로그램과 암호화 방식, 키 보관 방식을 똑같이 맞춰 유지보수를 쉽게 하려는 일이다. 처음에는
"DB 전체 암호화 + 덤프 파일 암호화"를 검토했다. 그러다 기본 PostgreSQL에 전체(TDE)·테이블 단위 암호화가 없다는 점,
그리고 DB 전체 암호화는 DB 계정으로 SELECT 하면 평문으로 보인다는 점(디스크 도난 같은 물리적 유출만 막음)을 확인했다.
조사 정리는 `docs/security/encryption-guide-2026-10-29.html`에 있다.

## 결정

| 항목 | 결정 |
| --- | --- |
| 어디서 암호화 | DB 자체 암호화 기능(TDE, pgcrypto 등)은 쓰지 않는다. **백엔드(Spring)가 암호화한 값을 DB에 저장**하고, 읽은 뒤 복호화한다 |
| 범위 | **개인정보와 관련된 칸은 모두** 암호화한다. 통계·계산에 쓰는 칸(날짜, 숫자, 상태, ID)은 하지 않는다 (선임 지시) |
| 알고리즘 | AES-256, 모드 GCM(암호화 + 위변조 검사). 암호화할 때마다 새 무작위 nonce |
| 적용 방법 | 저장(insert·update) 직전에 암호화하고 조회 직후 복호화한다(선임 요구). 어노테이션만 달면 되게 하되, 더 나은 방법이면 그걸로 해도 된다고 했다. **엔티티 칸에 어노테이션 + JPA `AttributeConverter`**로 한다(우리 판단). 서비스 메서드 AOP는 복호화한 엔티티를 JPA가 변경으로 보고 평문을 다시 저장할 위험이 있고, 메서드 안에서 따로 읽은 엔티티를 놓치기 쉽다 |
| 키 | 나중에 회사가 키 라이브러리를 준다. 그 전까지는 임의의 64자리 문자열로 관리한다(선임 지시). 16진수 64자리(= 32바이트 = AES-256 키 하나, `openssl rand -hex 32`)로 만든다. 키를 읽는 곳은 한 군데로 모아 라이브러리로 바꾸기 쉽게 하고, 암호문에 키 버전을 붙인다 |
| 키 보관 | 코드·Git에 넣지 않는다. 로컬은 Git에 안 올라가는 `backend/application-secret.yml`, testenv·운영은 Docker secret. 환경마다 다른 키를 쓴다. 키를 잃으면 그 키로 암호화한 칸을 못 연다(사본 따로 보관) |
| 덤프 파일 | **따로 암호화하지 않는다** (선임 결정). 덤프 안의 개인정보 칸은 이미 암호문이다. 나머지(ID, 날짜, 숫자, 회사 설정)는 평문으로 남는다 |
| 서버 로그 파일 | 암호화 대상이 아니다. 대신 개인정보를 쓰지 않는다(로그인 아이디는 이미 가려서 남김). ❓ 선임 확인 |

## 분류 기준

칸 하나마다 위에서부터 차례로 본다.

1. **이미 일방향 해시인가?** → 제외 (비밀번호, 재설정 토큰. 암호화보다 강하다)
2. **Spring·DB 내부가 쓰는 표나 칸인가?** → 제외 (로그인 세션 표, Flyway 기록, 동시 수정용 `version`)
3. **사람을 알아볼 수 있는 값이거나, 사람이 쓴 내용·사람에 대한 내용인가?** (개인정보) → 아니면 제외 (부서명, 직급명, 휴가 종류, 공휴일, 정책 같은 회사 설정)
4. **DB가 비교·계산·연결에 쓰는가?** (ID·FK, 범위로 찾는 날짜, 상태·종류, 더하는 숫자, 참·거짓) → 제외. 선임 지시 "통계 내는 것은 할 필요 없다". 이런 값은 누구 것인지 모르면 의미가 없고, 값이 몇 개뿐인 칸은 암호화해도 개수로 짐작된다
5. 여기까지 남으면 **암호화**. 그 칸으로 찾기·중복 검사를 해야 하면 **HMAC 지문 칸**을 함께 둔다(정확히 같은 값만 찾을 수 있다. 부분 검색과 정렬은 안 된다)

## 분류 결과

### 암호화하는 칸

| 표 | 칸 | 내용 | 지문 칸 | 비고 |
| --- | --- | --- | --- | --- |
| employees | email | 로그인 아이디 | 필요 | 로그인(`findByEmail`), 중복 금지(`uq_employees_email`) |
| employees | name | 이름 | ❓ | 사용자 검색·정렬에 쓰임(아래 영향 표) |
| employees | phone | 전화번호 | - | 지금 모든 값이 NULL. NULL은 그대로 NULL |
| leave_requests | reason, reject_reason, cancel_reason | 휴가·반려·취소 사유 | - | 병가 사유에 건강 정보(법적 민감정보)가 들어갈 수 있다 |
| leave_awards | reason, reject_reason, revoke_reason | 포상·반려·회수 사유 | - | |
| calendar_events | title | 일정 제목 | - | 휴가 일정 제목에 이름이 들어간다 |
| calendar_events | content | 일정 내용 | - | |
| notifications | title, message | 알림 제목·문구 | - | 이름과 휴가 내용이 들어간다 |
| audit_logs | actor_name | 처리한 사람 이름 | ❓ | 이벤트 로그 검색에 쓰임 |
| audit_logs | detail | 상세 | - | 내려받기 기록에 검색 조건(예: 검색어로 쓴 이름)이 들어갈 수 있다 |
| promotion_notices | email | 촉진 안내를 보낸 메일 주소 | - | |

### 제외하는 칸

| 대상 | 이유 (기준 번호) |
| --- | --- |
| employees.password_hash, password_reset_tokens.token_hash | 이미 일방향 해시 (1) |
| spring_session, spring_session_attributes | Spring 내부 표. 세션 인덱스(principal_name)는 이메일이 아니라 직원 ID. 10분이면 사라진다 (2) ❓ 세션 내용 암호화가 필요한지 |
| flyway_schema_history, 모든 `version` 칸 | 내부 동작 (2) |
| departments, positions, leave_types, holidays, blackout_periods, special_leave_rules, service_award_rules, award_items, leave_policy, backup_settings, scheduled_job_runs | 회사 설정, 개인정보 아님 (3) |
| leave_requests.special_rule_name, leave_awards.item_name·item_description | 규칙·포상 항목 이름의 사본, 개인정보 아님 (3) |
| 모든 id·*_id, created_at·updated_at, 휴가·일정 날짜와 시각, employees.hire_date·resigned_date, status·kind·scope·type·source·action·entity_type·entity_id, days·잔여·부여 같은 숫자, 참·거짓 칸, color_hex, link | 비교·계산·연결에 쓰임 (4) |
| employee_mail_cc, employee_department_roles, calendar_event_attendees, leave_balances | ID와 숫자만 있다 (4) |
| leave_requests.hr_direct_reason | V1에 칸은 있지만 엔티티가 쓰지 않는다(모두 NULL). ❓ 지울지 |

## 기능에 생기는 영향

| 기능 | 지금 | 바뀌는 것 |
| --- | --- | --- |
| 로그인, 비밀번호 재설정, 관리자 계정 찾기 | `findByEmail` | email 지문 칸으로 찾는다 |
| 이메일 중복 금지 | `uq_employees_email` | 지문 칸에 중복 금지를 건다 |
| 로그인 기록의 도메인 판단 (`AuthService.domainForLog`) | `existsByEmailEndingWithIgnoreCase` (끝부분 일치) | 부분 일치가 안 된다. ❓ 도메인 지문 칸을 둘지, 판단 방식을 바꿀지 |
| 사용자 관리 검색 | 이름·이메일·전화 부분 검색(LIKE) | 부분 검색이 안 된다. ❓ 정확히 같은 값만 찾기(지문), 또는 재직자를 불러와 자바에서 거르기(직원 수가 적어 가능) |
| 사용자 목록 이름순 | DB 정렬(`orderBy(e.name.asc())`) | DB가 정렬할 수 없다. 자바에서 복호화한 뒤 정렬하고 페이지를 나눈다 |
| 이벤트 로그 검색 | actor_name·detail 부분 검색 포함 | 그 두 칸은 부분 검색이 안 된다. ❓ 처리자 검색 방법 |
| 촉진 대상 검색 | 이미 자바에서 거름 | 영향 없음 |
| 리포트·사용자 엑셀, 메일, 화면 | 엔티티 값을 씀 | 영향 없음(엔티티에는 복호화된 값) |
| 칸 크기 | VARCHAR(30~5000) | 암호문은 원문보다 길다(한글 500자 사유 → 약 2,000자). TEXT로 바꾸는 마이그레이션 필요(구현 전 사용자에게 묻는다) |
| 기존 데이터 | 평문 | 한 번에 암호화하는 작업 필요(마이그레이션과 같이) |
| 직접 쓴 SQL(native query) | - | 변환기를 거치지 않는다. 구현 때 전부 찾아 확인 |

## 개발자 문서 반영

구현이 끝나면 다음 두 곳에 반영한다.
- 개발자 문서 `docs/developer/topics/auth-security.md`: 5장(비밀번호 암호화) 옆에 "5-1. 개인정보 칸 암호화" 장을 만들고, 목차(`developer-guide.md`)에 한 줄 넣는다.
- HTML 개발자 문서(인수인계용): **위의 분류 기준과 분류 결과 표를 그대로** 싣는다. 칸을 새로 만들 때 이 기준으로 판단하게 하기 위해서다.

새 칸을 추가하는 사람은 분류 기준 1~5를 따라 판단하고, 이 문서의 분류 결과 표에도 한 줄 넣는다.

## 남은 일 ❓

- 서버 로그 파일은 암호화하지 않고 "개인정보를 쓰지 않는다"로 충분한지 (선임 확인)
- 이름, 이벤트 로그 처리자 검색 방법 (지문으로 정확히 같은 값만, 또는 자바에서 거르기)
- 로그인 기록 도메인 판단 방식
- 디스크 암호화(서버 설치 때)도 할지
- 세션 표 내용 암호화가 필요한지
- 회사 키 라이브러리를 받은 뒤 임시 키 데이터를 새 키로 옮기는 절차
- 쓰지 않는 `leave_requests.hr_direct_reason` 칸을 지울지
