# 연차관리 시스템 (Annual Leave Management System)

회사에서 실제 운영할 수 있는 상용 수준의 연차/반차 관리 시스템입니다. 근로기준법 기반의 연차 자동 부여·소멸, 부서/사용자 관리, 권한 분리(RBAC), 결재 워크플로우, 전사 캘린더, 대시보드를 제공하며 웹과 모바일(반응형 + PWA)에서 동작합니다.

## 기술 스택

| 구분 | 스택 |
|------|------|
| Backend | Java 21, Spring Boot 4.1, Spring Security(서버 세션·Spring Session JDBC), Spring Data JPA, QueryDSL, Flyway |
| Database | PostgreSQL 16 |
| Frontend | React 18, TypeScript, Vite, Tailwind CSS, shadcn/ui, TanStack Query, FullCalendar |
| 인프라 | Docker Compose |

## 사전 요구사항 (로컬 개발)

아래 도구가 필요합니다. 현재 개발 PC에 미설치 상태이면 먼저 설치하세요.

- **JDK 21** (Temurin/Adoptium 권장)
- **Node.js 20+** 및 npm
- **Docker Desktop** (PostgreSQL 실행용. 미사용 시 로컬 PostgreSQL 16 직접 설치 가능. Testcontainers를 쓰는 백엔드 테스트도 Docker가 필요)

> Windows에서는 `winget install EclipseAdoptium.Temurin.21.JDK`, `winget install OpenJS.NodeJS.LTS`, `winget install Docker.DockerDesktop` 로 설치할 수 있습니다.

## 빠른 시작

### 1) 데이터베이스 실행
```bash
docker compose up -d postgres
```
PostgreSQL이 `localhost:5432` (db: `annual_leave`, user: `leave`, pw: `leave1234`)로 뜹니다.

### 2) 백엔드 실행
```bash
# 저장소 루트에서 (Windows: .\gradlew.bat :backend:bootRun)
./gradlew :backend:bootRun
```
- API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui (운영(prod)에서는 꺼짐)
- `bootRun` 은 `local` 프로파일로 실행됩니다. 기본 프로파일은 `prod` 라서 jar를 직접 실행할 때는 `SPRING_PROFILES_ACTIVE=local` 을 지정해야 로컬 설정을 씁니다.
- 최초 실행 시 Flyway가 스키마를 만들고, 앱(`config/init/*Initializer`)이 시드 데이터(관리자 계정, 기본 정책, 휴가 종류, 공휴일)를 넣습니다.

### 3) 프론트엔드 실행
```bash
cd frontend
npm install
npm run dev
```
- 웹: http://localhost:5173 (개발 프록시로 `/api` → 백엔드 8080 연결)
- 개발 서버는 모든 네트워크 주소에서 받으므로(`server.host: true`) 같은 와이파이의 휴대폰에서 `http://<PC의 IP 주소>:5173` 으로 열 수 있습니다 — 방화벽 허용 방법은 [RUN.md](docs/operations/RUN.md)

### 기본 관리자 계정
- **로컬 개발(local 프로파일)**: 아이디 `admin` / `admin1234!` (로컬은 비밀번호 변경 강제 없음)
- **운영(prod)**: 아이디 `admin` / 기본 비밀번호 `admin1234!` (신규 설치 기준, 이미 설치된 서버의 비밀번호는 바뀌지 않음). **첫 로그인 때 비밀번호 변경 강제**. — 자세한 내용 [DEPLOY.md](docs/operations/DEPLOY.md) 9장
> `admin` 은 **관리 전용 계정**(이메일 대신 아이디로 로그인)이지만 직원처럼 사용자 목록·연차 부여·휴가 신청·대시보드에 나타나 새 기능을 시험할 수 있습니다. 리포트 엑셀, 사용자 엑셀 내보내기, 라이선스 인원 수에서만 빠지고, 퇴사 처리·권한 변경은 막혀 있습니다. 비밀번호는 본인 프로필 화면에서 변경합니다.

## 프로젝트 구조
```
annual-leave/
├── docker-compose.yml       # PostgreSQL (+ 선택적 backend)
├── backend/                 # Spring Boot REST API
│   └── src/main/
│       ├── java/com/company/leave/
│       │   ├── auth/ employee/ department/ leave/ policy/
│       │   ├── calendar/ dashboard/ report/ notification/ mail/
│       │   ├── batch/ backup/ realtime/ audit/ license/
│       │   └── config/ common/ security/
│       └── resources/db/migration/   # Flyway 마이그레이션
└── frontend/                # React SPA (PWA)
    └── src/{api,components,features,layouts,routes,store,lib,types}
```

## 권한 구조 (RBAC)
한 사람은 권한을 하나만 가지며, 위 권한은 아래 권한의 기능을 모두 쓴다(시스템관리자 > 인사관리자 > 팀장 > 사원).
- `SYSTEM_ADMIN` 시스템관리자 — 전체 권한(관리 전용 계정 `admin` 에만 부여)
- `HR_ADMIN` 인사관리자 — 사용자/부서/연차 운영, 대리승인
- `TEAM_LEAD` 팀장 — 소속 팀원 결재/팀 캘린더
- `EMPLOYEE` 사원 — 휴가 신청/조회

## 운영 배포 (Linux · Docker · HTTPS)
운영 서버 배포는 **[DEPLOY.md](docs/operations/DEPLOY.md)** 를 참고하세요. 요약:
```bash
# 간편: Docker 설치 + 압축해제 + 시크릿 자동생성 + 기동 (OS 선택 메뉴)
sudo bash install.sh

# 또는 수동
cp .env.prod.example .env          # 접속주소·라이선스 (DB비번은 secrets/ 파일)
docker compose -f docker-compose.prod.yml up -d --build
```
- Caddy가 도메인으로 **HTTPS 인증서를 자동 발급**하고, 프론트 정적파일 + `/api` 프록시를 처리합니다.
- 외부 노출 포트는 80/443뿐이며 backend·postgres는 내부 네트워크 전용입니다.
- **DB 비밀번호는 `.env` 평문이 아니라 Docker secrets(`secrets/*`)** 로 관리합니다.
- 배포 아티팩트는 **소스 미포함(빌드한 jar)**, 컨테이너는 **비-root** 로 실행됩니다. 사내 전용 배포라 코드 난독화는 하지 않습니다([SECURITY.md](docs/security/SECURITY.md) 5장).

## 구현된 기능

- **인증/권한**: 세션 로그인·로그아웃(HttpOnly 세션 쿠키 + CSRF 보호, 세션은 DB 저장), 4단계 RBAC(시스템/인사/팀장/사원, 직원·부서·권한 매핑으로 겸직 가능·상위 권한이 하위 기능 포함), 메서드 단위 인가
  - **자동 로그아웃**: 클릭·키보드·스크롤 입력이 10분(`SESSION_TIMEOUT`) 없으면 로그아웃, 상단에 남은 시간 표시. "로그인 유지"는 없고 로그인 화면은 **아이디만** 기억(아이디 저장)
  - **새 비밀번호 규칙**(KISA 기준): 영문 대문자·소문자·숫자·특수문자만 사용(한글·공백 불가), 3종류 이상이면 8자·2종류면 10자 이상, 최대 72자, 아이디(이메일 @ 앞부분) 포함 금지(`PasswordPolicy`, 화면 `passwordSchema.ts` 도 같은 규칙)
- **부서 관리**: 트리 조회, 생성/수정/삭제, 상·하위 이동(재귀 CTE 순환 방지, 동시 이동은 DB 잠금으로 한 번에 하나씩)
- **사용자 관리**: 검색·페이지네이션, 생성/수정, 퇴사/복원, **재설정 메일 발송**, **임시 비밀번호 메일 발송(첫 로그인 시 변경)**, 엑셀 가져오기/내보내기(행별 오류 보고), 관리 전용 계정 `admin` 은 목록에 보이고 엑셀 내보내기에서만 제외
- **연차 정책**: 입사일/회계연도 기준, 반차·마이너스연차·촉진 설정(남은 연차 이월은 없음)
  - **근속 가산 정책화**: 기본일수·가산주기·가산량·상한·월차 설정(근로기준법 기본값 제공)
  - **장기근속 포상휴가**(근속 N년 자동 가산), **경조사 규정**(관계별 일수)
  - **사용 통제**: 팀 최소 보류 인원(결재 때 경고)·최소 며칠 전까지 신청·연속 사용 한도·블랙아웃 기간
  - **연차 촉진**: 수동 발송 + 자동 발송(정책에서 켤 때 매일 09:00, 사용 기한 N개월 전마다 — 기본 6개월·2개월 전, 메일 + 앱 알림) 및 미사용 연차 현황
- **연차 엔진**: 근로기준법 기반 자동 산정(1년미만 월 적치, 1년 15일, 3년+ 가산, 최대 25일), 스케줄러 자동 부여·지난 기간 소멸(매일 정책에서 정한 시각, 기본 01:00), 신규 입사자 초기 부여, 당겨 쓴(마이너스) 연차는 다음 기간에서 차감
- **휴가 신청/결재**: 연차/오전·오후 반차/시간차(정책에서 켤 때)/경조사·공가·병가, 근무일 자동 계산(주말·공휴일 제외), 중복 신청 방지, 잔액 검증, 팀장 승인/반려(한 번 결재), 관리자 대리승인·직접 등록·강제 취소, 취소·잔액 복원
  - **여러 날짜 한 번에 신청**: 달력에서 날짜를 눌러 넣고 빼며 고르고, 이어진 날짜 묶음마다 한 건씩 한 번에 신청(최대 31묶음, 하나라도 안 되면 전부 신청 안 됨)
- **캘린더**: FullCalendar 전사/부서/개인 뷰, 승인 휴가 자동 반영, 관리자·팀장 전사 일정 CRUD, 공휴일 표시, **공휴일 API 자동 동기화(매일 00:10) + 공휴일 추가 시 기존 휴가 자동 재계산·환원**
- **대시보드**: 개인(잔여 연차·결재 대기·기산일 D-DAY·오늘 팀 부재, 내 연차 사용 현황·다가오는 휴일·팀 일정), 숫자 카드를 누르면 해당 화면으로 이동
- **리포트**: 연차현황표 엑셀 다운로드 + 회사 현황(재직·오늘 휴가·결재 대기·연차 사용률, 월별/부서별 그래프, 직원별 사용 표)
- **알림**: 신청/승인/반려/취소 인앱 알림(헤더 벨)과 메일, 안 읽음 배지. 블랙아웃·캘린더 일정의 추가·변경·삭제도 알림 + 메일
- **실시간 갱신**: 다른 사용자·다른 탭이 데이터를 바꾸면 SSE(`/api/realtime`) 신호로 열린 화면이 자동으로 다시 불러옴(입력 중인 폼 내용은 지우지 않음)
- **백업/복원·자동화**: `pg_dump` 기반 수동·자동 백업(실행 시각·보관 기간 설정)과 복원(복원 중에는 점검 화면), 자동 작업(공휴일 동기화·연차 부여·촉진·자동 백업)의 상태와 실행 기록을 보는 자동화 탭
- **이벤트(감사) 로그**: 모든 생성·수정·삭제·로그인 활동을 AOP로 자동 기록, 관리자 전용 조회 화면(검색·페이지네이션·성공/실패)
- **PWA**: 홈 화면 설치, 오프라인 셸, 반응형(모바일/PC). 휴대폰에서는 전용 달력(좌우로 밀어 달 넘기기)과 좌우로 밀어 보는 표
- **보안**: 비밀번호 BCrypt·응답 미노출, 로그인 브루트포스 차단(같은 PC에서 5회 실패 시 그 PC의 로그인 15분 차단, 계정은 잠그지 않음), CSP 등 보안 헤더, DB비번을 **Docker secrets** 로 분리, HttpOnly·Secure·SameSite 세션 쿠키 + CSRF 보호, 운영 Swagger 비활성, 컨테이너 비-root, 요청 크기 제한(일반 요청 본문 1MB, 엑셀 가져오기 파일 5MB) — 상세 [SECURITY.md](docs/security/SECURITY.md)

## 테스트
```bash
# 저장소 루트에서 (Windows: .\gradlew.bat :backend:test)
./gradlew :backend:test    # 연차 산정 로직 단위 테스트 등 (Testcontainers 테스트는 Docker 필요)
```
전체 기능 스모크 테스트(앱 기동 상태에서, 로컬/테스트 DB 전용):
```powershell
.\scripts\smoke-test.ps1      # 결과 FAIL=0 (현재 PASS=59) 이면 통과 (QA_* 테스트 데이터 생성)
.\scripts\smoke-cleanup.ps1   # 실행 후 QA_* 데이터 정리(실사용자 보존)
```

## ⚠️ 한글 경로 주의 (중요)

프로젝트 경로에 한글(`김회철`)이 포함되면 **Gradle 테스트 워커가 클래스패스를 못 찾아**(`ClassNotFoundException`) 테스트가 실패합니다. 앱 실행/컴파일은 되지만 `test` 태스크가 깨집니다. 두 가지 해결책:

1. **ASCII 경로 junction 사용(권장)**: 관리자 없이 생성 가능
   ```powershell
   cmd /c mklink /J C:\alwork "C:\Users\picas\Desktop\김회철\annual-leave"
   ```
   이후 IntelliJ에서 **`C:\alwork`** 를 열거나, CLI에서 `C:\alwork` 로 이동해 `.\gradlew.bat ...` 로 빌드/테스트/실행.
2. **IntelliJ 테스트 러너 사용**: Settings → Build Tools → Gradle → *Run tests using* 를 **IntelliJ IDEA** 로 변경(Gradle 대신 IDE 러너로 테스트 실행 → 경로 문제 회피).

## 개발 참고

- **Gradle Wrapper**: 저장소 루트에 wrapper(`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, Gradle 9.8.0)가 들어 있어 Gradle을 따로 설치하지 않고 루트에서 `./gradlew :backend:...` 로 실행합니다. JDK 21 툴체인이 없으면 Gradle이 자동으로 내려받습니다(foojay).
- **PWA 아이콘**: 기본은 `favicon.svg` 를 사용합니다. 브랜드 PNG 아이콘(192/512px)을 쓰려면 `frontend/public/` 에 추가하고 `vite.config.ts` 의 manifest.icons 를 교체하세요.
- **이메일**: 계정 메일(임시 비밀번호·비밀번호 재설정 링크)과 휴가 결재(신청·승인·반려·취소)·연차 촉진·공지(블랙아웃·일정)·백업 실패 메일을 SMTP(`MAIL_*` 환경변수)로 발송하므로 SMTP 설정이 필수입니다. 메일은 처리가 커밋된 뒤 보내며, 발송에 실패해도 처리 자체는 성공합니다(인앱 알림은 그대로). 로컬 SMTP 계정·공휴일 API 키는 git에서 제외된 `backend/application-secret.yml` 에 넣습니다.
- **초기 데이터**: 최초 구동 시 관리자 계정, 기본 정책, 휴가 종류 7종(연차·오전 반차·오후 반차·시간차·경조사·병가·공가), 경조사·공가 규정이 자동 시드되며, 2026년 공휴일은 공휴일 API 키가 없을 때만 대체 데이터로 시드됩니다.
- **Flyway 마이그레이션**: 개발 중에 쌓인 `V1~V27`을 2026-10-06에 그 결과 스키마 그대로의 `V1__baseline.sql` 하나로 합쳤습니다(운영 DB가 생기기 전). 예전 단계별 변경은 git 이력에 있습니다.
  - 합친 `V1`로 만든 스키마와 기존 `V1~V27`을 차례로 적용한 스키마를 `pg_dump --schema-only`로 비교해 같음을 확인했습니다. 시드 데이터는 마이그레이션이 아니라 앱(`CoreDataInitializer`)이 넣습니다.
  - 합치기 전부터 있던 로컬 DB는 데이터를 유지하고 `flyway_schema_history`만 `V1__baseline` 한 줄로 바꿨습니다. 다른 로컬 DB도 같은 방법으로 맞추거나 지우고 새로 만듭니다.
  - 스키마 변경은 이제 `V1__baseline.sql`을 고치지 않고 `V2`부터 새 버전으로 추가합니다. 첫 배포 전에 다시 합칠지는 그때 정합니다.
  - **운영 DB가 한 번이라도 생긴 뒤에는 이미 적용된 마이그레이션을 고치거나 합치지 않습니다.** 바꿀 것은 새 버전으로 추가합니다.
- **문서**: 연차 규칙 요약 [docs/policy/policy-overview.md](docs/policy/policy-overview.md), 기술 방식(자동 작업 시각·세션 만료·로그인 제한·SSE·백업/복원 등) [docs/developer/developer-guide.md](docs/developer/developer-guide.md), 결정 기록 `docs/decisions/`, 보안 할 일 목록 [docs/security/todoList.md](docs/security/todoList.md), 운영 설치·백업 [DEPLOY.md](docs/operations/DEPLOY.md), 보안 [SECURITY.md](docs/security/SECURITY.md), 개발 PC 서버 종료·재시작 [RUN.md](docs/operations/RUN.md)

## 라이선스
사내 사용 목적.
