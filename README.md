# 연차관리 시스템 (Annual Leave Management System)

회사에서 실제 운영할 수 있는 상용 수준의 연차/반차 관리 시스템입니다. 근로기준법 기반의 연차 자동 부여·소멸, 부서/사용자 관리, 권한 분리(RBAC), 결재 워크플로우, 전사 캘린더, 대시보드를 제공하며 웹과 모바일(반응형 + PWA)에서 동작합니다.

## 기술 스택

| 구분 | 스택 |
|------|------|
| Backend | Java 21, Spring Boot 4.1, Spring Security(서버 세션·Spring Session JDBC), Spring Data JPA, Flyway |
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
- 최초 실행 시 Flyway가 스키마를 만들고 시드 데이터를 넣습니다. 처음 관리 계정(`admin`)과 최상위 부서는 마이그레이션 `V1__baseline.sql` 이, 기본 정책·휴가 종류·경조사·공가 규정은 앱의 `config/init/LeaveDataInitializer` 가, 공휴일은 `HolidayStartupSync` 가(올해 공휴일이 없을 때, 또는 공휴일 API 키가 없고 고정 양력 공휴일이 빠졌을 때) 넣습니다.

### 3) 프론트엔드 실행
```bash
cd frontend
npm install
npm run dev
```
- 웹: http://localhost:5173 (개발 프록시로 `/api` → 백엔드 8080 연결)
- 개발 서버는 모든 네트워크 주소에서 받으므로(`server.host: true`) 같은 와이파이의 휴대폰에서 `http://<PC의 IP 주소>:5173` 으로 열 수 있습니다 — 방화벽 허용 방법은 [RUN.md](docs/operations/RUN.md)

### 기본 관리자 계정
- 처음 설치(빈 DB)하면 아이디 `admin` / 비밀번호 `admin1234!` 로 로그인합니다(로컬·운영 같음, DB 마이그레이션 V1 이 만듦).
- **첫 로그인 때 아이디와 비밀번호를 함께 바꿔야** 다른 기능을 쓸 수 있습니다(2026-11-12). 새 아이디와 새 비밀번호에는 `admin` 이 들어갈 수 없고, 바꾸면 다시 로그인합니다. 다음부터는 새 아이디로 로그인합니다. — 자세한 내용 [DEPLOY.md](docs/operations/DEPLOY.md) 10-2
> 이 계정(처음 아이디 `admin`)은 **관리 전용 계정**(이메일 대신 아이디로 로그인)이지만 직원처럼 사용자 목록·연차 부여·휴가 신청·대시보드에 나타나 새 기능을 시험할 수 있습니다. 리포트 엑셀, 리포트 회사 현황, 사용자 엑셀 내보내기, 라이선스 인원 수에서만 빠지고, 퇴사 처리·권한 변경은 막혀 있습니다. 비밀번호는 개인 설정 › 비밀번호에서 변경합니다.

## 프로젝트 구조
```
annual-leave/
├── docker-compose.yml       # PostgreSQL (+ 선택적 backend)
├── backend/                 # Spring Boot REST API
│   └── src/main/
│       ├── java/com/company/leave/
│       │   ├── auth/ employee/ department/ position/ leave/ policy/ award/ absence/
│       │   ├── calendar/ dashboard/ report/ excel/ notification/ mail/
│       │   ├── batch/ backup/ realtime/ audit/ license/
│       │   └── config/ common/ security/
│       └── resources/db/migration/   # Flyway 마이그레이션
└── frontend/                # React SPA (PWA)
    └── src/{api,components,features,layouts,routes,store,lib,types}
```

## 권한 구조 (RBAC)
권한은 "직원 · 부서 · 권한" 한 줄씩(`role_assignments` 표) 저장하고, 줄이 없으면 사원입니다. 한 사람이 여러 권한을 함께 가질 수 있습니다(예: 인사관리자 + 경영지원팀 팀장). 팀장은 부서마다 한 명이고, 인사관리자·시스템관리자 줄은 최상위 부서에 둡니다. 권한 검사는 가진 권한 중 가장 높은 것으로 하며, 위 권한은 아래 권한의 기능을 모두 쓴다(시스템관리자 > 인사관리자 > 팀장 > 사원).
- `SYSTEM_ADMIN` 시스템관리자 — 전체 권한(관리 전용 계정 `admin` 에만 부여, 휴가 결재는 인사관리자와 같음)
- `HR_ADMIN` 인사관리자 — 사용자/부서/정책 운영, 모든 휴가 결재·강제 취소·직접 등록, 포상 결재, 모든 휴직 결재·직접 등록·기간 변경·취소
- `TEAM_LEAD` 팀장 — 맡은 부서(하위 부서 포함) 직원의 휴가·휴직 결재/팀 일정 등록
- `EMPLOYEE` 사원 — 휴가·포상·휴직 신청/조회

화면 메뉴는 업무(대시보드·캘린더·내 휴가·팀), 운영(관리·리포트·이벤트 로그·시스템 관리), 계정 묶음입니다. 운영 › 관리를 누르면 두 번째 사이드바(좁은 화면은 가로 탭)에 두 묶음이 역할에 맞게 보입니다(2026-11-19, 예전 결재함과 시스템 설정의 휴가 종류·휴직 종류·포상 · 경조사 · 공가 탭을 옮김, 예전 주소도 새 화면으로 열림. 블랙아웃은 함께 옮겼다가 2026-11-27 시스템 관리로 되돌림).
- **결재**: 휴가 결재(팀장 이상), 포상 결재(인사관리자·시스템관리자), 휴직 결재(팀장 이상, 결재 대기 신청만 보이고 그 줄에서 승인·반려. 확정·반려·취소된 휴직은 휴직 관리에서 봄)
- **관리**(인사관리자·시스템관리자): 휴가 관리(탭: 휴가 종류·포상 · 경조사 · 공가·휴가 목록), 포상 관리(지급·기록 · 회수·포상 항목·자동 승인), 휴직 관리(탭: 휴직 관리·휴직 종류). 팀장에게는 휴가 관리의 휴가 목록 탭(맡은 팀)만 보입니다.
- 운영 › 시스템 관리(인사관리자·시스템관리자, 예전 이름 시스템 설정)도 두 번째 사이드바를 엽니다. **조직** 묶음에 사용자 관리·부서 관리·직급, **설정** 묶음에 연차 정책·블랙아웃·공휴일·촉진 · 미사용·자동화·백업이 있습니다. 금지 기간과 겹치는 기존 휴가 처리 방식은 연차 정책 › 사용 통제의 스위치입니다.

역할별 사용법은 [사원](docs/user/employee-guide.html)·[팀장](docs/user/team-lead-guide.html)·[인사관리자](docs/user/hr-admin-guide.html) 안내서를 보세요.

## 운영 배포 (Linux · Docker · HTTPS)
운영 서버 배포는 폐쇄망 설치만 지원합니다. 자세한 순서는 개발자 문서([developer-reference.html](docs/developer/developer-reference.html)) 3장과 **[DEPLOY.md](docs/operations/DEPLOY.md)** 를 참고하세요. 요약(서버 명령은 root 계정 기준):
```bash
# [작업 PC, PowerShell] Docker Desktop 을 켜고 설치 묶음 하나를 만든다 → 바탕화면\annual-leave-release.tar
cd frontend; npm ci; cd ..
.\scripts\package-deploy.ps1

# [서버] Docker 가 없으면 PC 에서 받은 Docker 설치 파일 5개로 먼저 설치한다(install.sh 는 Docker 를 설치하지 않음)
cd /home/annual-leave && tar --no-same-owner --no-same-permissions -xf annual-leave-release.tar && cd annual-leave

# 1단계(서버마다 한 번): images.tar 를 Docker 에 넣고 지우기 + 마스터 키 + 백업 폴더 + .env 만들기
bash install.sh
nano .env                             # 접속 주소·라이선스·메일 서버 등을 고친다(줄마다 설명)

# 2단계(.env 를 고친 뒤, 새 버전으로 바꿀 때마다): images.tar 넣기 + DB 처음 만들기 + 설정값 암호화(ENC) + 기동
bash setup.sh
bash setup.sh encrypt-config          # 나중에 메일 계정·비밀번호·공휴일 키 넣기·바꾸기(평문 입력 → ENC 저장)
```
- Caddy가 도메인으로 **HTTPS 인증서를 자동 발급**하고, 모든 요청을 backend로 넘깁니다(프론트 화면은 backend jar 안에 들어 있음). 도메인이 없으면 서버 IP + HTTP 로도 운영할 수 있습니다(DEPLOY.md 모드 B).
- 외부 노출 포트는 80/443뿐이며 backend·postgres는 내부 네트워크 전용입니다.
- **DB 비밀번호·SMTP 비밀번호·공휴일 API 키·마스터 키는 `.env` 가 아니라 Docker secrets(`secrets/*`)** 로 관리합니다. 평문은 마스터 키(`secrets/master_key`, 예전 이름 `data_key`) 하나이고, 나머지와 `.env` 의 DB 이름·사용자·메일 계정·발신 주소는 `ENC(…)` 암호문입니다(앱이 켜질 때 풂, DEPLOY.md 11장). 마스터 키는 `install.sh` 가 처음 한 번 만들며, 잃거나 바꾸면 DB와 백업의 개인정보와 설정값을 풀 수 없습니다.
- 백업 파일은 기본으로 설치 폴더 안 `backups/` 에 쌓입니다(새 설치 묶음을 풀어도 남지만 설치 폴더를 지우면 함께 사라지므로 서버 밖에 사본 보관, DEPLOY.md 13장).
- 컨테이너 로그는 컨테이너마다 10MB × 3개(최대 30MB)까지만 남고 오래된 것부터 지워집니다(DEPLOY.md 12장).
- 설치 묶음(`annual-leave-release.tar`)은 `images.tar`(백엔드·웹·postgres 이미지)와 `docker-compose.prod.yml`, 설치 스크립트 세 개뿐이며 **소스는 들어가지 않습니다**(백엔드 이미지 안에 빌드한 jar). 서버는 이미지를 만들거나 내려받지 않습니다. 백엔드 컨테이너는 **비-root**(uid 10001 전용 계정)로 실행됩니다. 웹(Caddy) 이미지는 실행 계정을 따로 정하지 않아 root 로 실행되며, 이 항목은 아직 정하지 않은 운영 항목입니다([DEPLOY.md](docs/operations/DEPLOY.md) 17장). 사내 전용 배포라 코드 난독화는 하지 않습니다([DEPLOY.md](docs/operations/DEPLOY.md) 17장).
- `package-deploy.ps1` 이 jar 만들기(`bootJar` → `backend\app.jar`), 이미지 세 개 만들기·받기, 묶기를 모두 합니다. 따로 `bootJar` 를 돌릴 필요는 없습니다.

## 구현된 기능

- **인증/권한**: 세션 로그인·로그아웃(HttpOnly 세션 쿠키 + CSRF 보호, 세션은 DB 저장), 4단계 RBAC(시스템/인사/팀장/사원, 직원·부서·권한 매핑으로 겸직 가능·상위 권한이 하위 기능 포함), 메서드 단위 인가
  - **자동 로그아웃**: 클릭·키보드·스크롤 입력이 10분(운영 `.env` 의 `SESSION_TIMEOUT`, `10m`·`1h` 처럼 단위 필수) 없으면 로그아웃, 상단에 남은 시간 표시. "로그인 유지"는 없고 로그인 화면은 **아이디만** 기억(아이디 저장)
  - **새 비밀번호 규칙**(KISA 기준): 영문 대문자·소문자·숫자·특수문자만 사용(한글·공백 불가), 3종류 이상이면 8자·2종류면 10자 이상, 최대 72자, 아이디(이메일 @ 앞부분) 포함 금지(`PasswordPolicy`, 화면 `passwordSchema.ts` 도 같은 규칙)
- **부서 관리**: 트리 조회(최상위 부서는 회사 하나), 생성/수정/삭제, 상·하위 이동(재귀 CTE 순환 방지, 동시 이동은 DB 잠금으로 한 번에 하나씩), 부서 팀장 지정
- **사용자 관리**: 검색·페이지네이션, 생성/수정, 퇴사/복원, **재설정 메일 발송**, **임시 비밀번호 메일 발송(첫 로그인 시 변경)**, 엑셀 가져오기/내보내기(행별 오류 보고), 관리 전용 계정 `admin` 은 목록에 보이고 엑셀 내보내기에서만 제외
  - **직급**: 시스템 관리 › 직급에서 목록을 관리(추가·이름 변경·삭제·끌어서 순서 바꾸기)하고 사용자 관리에서 부여
  - 사용자 엑셀 내보내기 끝의 두 칸은 상태(재직·휴직·퇴사)와 퇴사일. 일괄 등록은 상태 칸을 읽어 퇴사 줄은 퇴사자로(메일·초기 연차 없음), 휴직 줄은 재직으로 등록한다
  - **엑셀 내보내기 보호**(사용자 엑셀·연차현황표 공통): 사유 입력 필수, 내려받을 때마다 새 12자 비밀번호로 파일을 암호화하고 비밀번호는 내려받는 사람에게 메일로 보냄(메일 발송에 실패하면 파일을 주지 않음)
- **연차 정책**: 입사일/회계연도 기준, 반차·연차 당겨쓰기(한도)·촉진 설정(남은 연차 이월은 없음)
  - **근속 가산 정책화**: 기본일수·가산주기·가산량·상한·월차 설정(근로기준법 기본값 제공)
  - **장기근속 포상휴가**(근속 N년 자동 가산), **경조사·공가 규정**(규정별 일수, 0.5일·연간 횟수 제한 가능)
  - **사용 통제**: 팀 최소 보류 인원(결재 때 경고)·최소 며칠 전까지 신청·연속 사용 한도·블랙아웃 기간
  - **연차 촉진**: 수동 발송 + 자동 발송(기본값으로 켜져 있음, 촉진 · 미사용 › 자동 설정에서 끌 수 있음. 매일 09:00, 사용 기한 N개월 전마다 — 기본 6개월·2개월 전, 메일 + 앱 알림) 및 미사용 연차 현황
- **연차 엔진**: 근로기준법 기반 자동 산정(1년미만 월 적치, 1년 15일, 3년+ 가산, 최대 25일), 스케줄러 자동 부여·지난 기간 소멸(매일 정책에서 정한 시각, 기본 01:00), 신규 입사자 초기 부여, 당겨쓴 연차는 다음 기간에서 차감
- **일반 포상휴가**: 인사가 정한 포상 항목을 직원이 신청하면 인사가 결재(운영 › 관리 › 포상 결재, 자동 승인 스위치는 포상 관리 › 자동 승인)하거나 인사가 바로 지급, 현재 기간 안에서 회수 가능. 받은 일수는 그 기간 연차에 더해지고 기간이 끝나면 함께 소멸
- **휴직**: 휴직 종류(법정·약정, 연차 계산 출근 인정/비율 차감, 한 번 최대 기간, 사유 필수, 기본 5종)를 관리 › 휴직 관리 › 휴직 종류 탭에서 관리. 한 건은 어떤 종류든 최대 10년(종류의 최대 기간이 더 짧으면 그것, 비우면 10년), 시작일은 오늘부터 10년 안. 직원이 신청·철회(결재 대기일 때만)하면 휴가와 같은 결재자가 관리 › 휴직 결재에서 승인·반려(팀 자동 승인 적용, 승인 때 입사일·최대 기간 규칙을 다시 검사), 인사가 직접 등록(지난 날짜 가능, 입사일 전 불가)·기간 변경(조기 복직·연장)·취소. 확정되면 겹치는 결재 대기 휴가는 반려, 오늘 이후 승인 휴가는 취소·연차 환원. 휴직 기간(휴가 신청은 결재 대기 휴직 기간도)에는 로그인·휴가 신청 불가(전체 화면 안내), 휴직 중 팀장은 공석 처리, 촉진 메일 제외. 비율 차감 휴직은 다음 기산일 연차를 근무일 비율로 줄이고(1년 미만은 그 달 월차 없음, 이미 연차·반차·시간차를 쓴 날은 휴직 근무일에서 하루 전체 제외) 확정·변경·취소 때 다시 부여, 미리보기 제공. 리포트 엑셀 직원 시트에 휴직 내역 표
- **휴가 신청/결재**: 연차/오전·오후 반차/시간차(정책에서 켤 때)/경조사·공가·병가, 근무일 자동 계산(주말·공휴일 제외), 중복 신청 방지, 잔액 검증, 팀장 승인/반려(한 번 결재), 관리자 대리승인·직접 등록·강제 취소, 취소·잔액 복원
  - **여러 날짜 한 번에 신청**: 달력에서 날짜를 눌러 넣고 빼며 고르고, 이어진 날짜 묶음마다 한 건씩 한 번에 신청(최대 31묶음, 하나라도 안 되면 전부 신청 안 됨)
- **캘린더**: FullCalendar 전사/부서/개인 뷰, 승인 휴가 자동 반영, 관리자·팀장 전사 일정 CRUD, 공휴일 표시, **공휴일 API 자동 동기화(매일 00:10) + 공휴일 추가 시 기존 휴가 자동 재계산·환원**
- **대시보드**: 개인(잔여 연차·결재 대기·기산일 D-DAY·오늘 팀 부재, 내 연차 사용 현황·다가오는 휴일·팀 일정), 숫자 카드를 누르면 해당 화면으로 이동
- **리포트**: 연차현황표 엑셀 다운로드 + 회사 현황(재직·오늘 휴가·결재 대기·연차 사용률, 월별/부서별 그래프, 직원별 사용 표)
- **알림**: 신청/승인/반려/취소 인앱 알림(헤더 벨)과 메일, 안 읽음 배지. 블랙아웃·캘린더 일정의 추가·변경·삭제도 알림 + 메일
- **실시간 갱신**: 다른 사용자·다른 탭이 데이터를 바꾸면 SSE(`/api/realtime`) 신호로 열린 화면이 자동으로 다시 불러옴(입력 중인 폼 내용은 지우지 않음)
- **백업/복원·자동화**: `pg_dump` 기반 수동·자동 백업(실행 시각·보관 기간 설정)과 복원(복원 중에는 점검 화면), 자동 작업(공휴일 동기화·연차 부여·비밀번호 재설정 토큰 정리(매일 04:30)·이벤트 로그 연도 칸 준비(매일 00:20, 서버 시작 때도 없는 칸이 있으면)·촉진·자동 백업)의 상태와 실행 기록을 보는 자동화 탭
- **이벤트(감사) 로그**: 모든 생성·수정·삭제와 엑셀 내보내기·백업 파일 내려받기를 AOP로 자동 기록(로그인 활동은 인증 서비스가 직접 기록), 관리자 전용 조회 화면(검색·페이지네이션·성공/실패). 조회에는 늘 기간이 붙어 처음에는 최근 6개월을 보이고, 한 번에 최대 1년까지 고르며, 연도를 고르면 그해 1월 1일 ~ 12월 31일을 채움. 기록은 한국 시간 연도별 칸(파티션, `V39`)에 나눠 저장
- **PWA**: 홈 화면 설치, 오프라인 셸, 반응형(모바일/PC). 휴대폰에서는 전용 달력(좌우로 밀어 달 넘기기)과 좌우로 밀어 보는 표
- **보안**: 비밀번호 BCrypt·응답 미노출, 로그인 브루트포스 차단(같은 PC에서 5회 실패 시 그 PC의 로그인 10분 차단, 계정은 잠그지 않음), CSP 등 보안 헤더, DB비번을 **Docker secrets** 로 분리, 개인정보 칸(이름·이메일·전화·사유·입사일 등)과 세션을 AES-256-GCM으로 암호화해 저장, HttpOnly·Secure·SameSite 세션 쿠키 + CSRF 보호, 운영 Swagger 비활성, 백엔드 컨테이너 비-root(웹 Caddy 컨테이너는 root), 요청 크기 제한(일반 요청 본문 1MB, 엑셀 가져오기 파일 5MB) — 상세는 개발자 문서 6장, 서버 보안은 [DEPLOY.md](docs/operations/DEPLOY.md) 17장

## 테스트
```bash
# 저장소 루트에서 (Windows: .\gradlew.bat :backend:test)
./gradlew :backend:test    # 연차 산정 로직 단위 테스트 등 (Testcontainers 테스트는 Docker 필요)
```
- Docker를 쓰는 테스트는 `*IntegrationTest`·`*MigrationTest` 입니다(PostgreSQL 컨테이너 하나를 함께 씀). Docker 없이 돌리려면 이 둘을 빼는 Gradle init 스크립트를 `-I` 로 넘깁니다(`--tests` 로는 뺄 수 없음, CLAUDE.md 참고).
- 커버리지: `./gradlew :backend:test :backend:jacocoTestReport` → `backend/build/reports/jacoco/test/html/index.html`
- 프론트엔드에는 테스트 러너와 린터가 없습니다. `cd frontend && npm run build`(`tsc && vite build`)가 타입 검사입니다.

## ⚠️ 한글 경로 주의 (중요)

프로젝트 경로에 한글(예: 한글 이름 폴더)이 포함되면 **Gradle 테스트 워커가 클래스패스를 못 찾아**(`ClassNotFoundException`) 테스트가 실패합니다. 앱 실행/컴파일은 되지만 `test` 태스크가 깨집니다. 두 가지 해결책:

1. **ASCII 경로 junction 사용(권장)**: 관리자 없이 생성 가능
   ```powershell
   cmd /c mklink /J C:\alwork "C:\Users\<사용자>\Desktop\<한글 폴더>\annual-leave"
   ```
   이후 IntelliJ에서 **`C:\alwork`** 를 열거나, CLI에서 `C:\alwork` 로 이동해 `.\gradlew.bat ...` 로 빌드/테스트/실행.
2. **IntelliJ 테스트 러너 사용**: Settings → Build Tools → Gradle → *Run tests using* 를 **IntelliJ IDEA** 로 변경(Gradle 대신 IDE 러너로 테스트 실행 → 경로 문제 회피).

## 개발 참고

- **Gradle Wrapper**: 저장소 루트에 wrapper(`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, Gradle 9.8.0)가 들어 있어 Gradle을 따로 설치하지 않고 루트에서 `./gradlew :backend:...` 로 실행합니다. JDK 21 툴체인이 없으면 Gradle이 자동으로 내려받습니다(foojay).
- **PWA 아이콘**: 기본은 `favicon.svg` 를 사용합니다. 브랜드 PNG 아이콘(192/512px)을 쓰려면 `frontend/public/` 에 추가하고 `vite.config.ts` 의 manifest.icons 를 교체하세요.
- **이메일**: 계정 메일(임시 비밀번호·비밀번호 재설정 링크)과 휴가 결재(신청·승인·반려·취소)·포상(신청·승인·반려·지급·회수)·연차 촉진·공지(블랙아웃·일정)·백업 실패·엑셀 비밀번호 메일을 SMTP(`MAIL_*` 환경변수)로 발송하므로 SMTP 설정이 필수입니다. 메일은 처리가 커밋된 뒤 보내며, 발송에 실패해도 처리 자체는 성공합니다(인앱 알림은 그대로). 엑셀 비밀번호 메일만 바로 보내고, 실패하면 파일을 내려주지 않습니다. 로컬 SMTP 계정·공휴일 API 키·개인정보 암호화 키(`app.crypto.key`, 16진수 64자리, 없으면 앱이 켜지지 않음)는 git에서 제외된 `backend/application-secret.yml` 에 넣습니다.
- **초기 데이터**: 처음 관리 계정(`admin`)과 최상위 부서 "전체" 는 마이그레이션 `V1__baseline.sql` 이 넣습니다(2026-11-12). 최초 구동 시 기본 정책, 휴가 종류 7종(연차·오전 반차·오후 반차·시간차·경조사·병가·공가), 경조사·공가 규정이 자동 시드됩니다. 공휴일은 올해 공휴일이 없으면 기동 시 공휴일 API 로 받고, 키가 없거나 API 가 실패하면 올해의 날짜 고정 양력 공휴일 8일(음력·대체공휴일 제외)을 넣습니다.
- **Flyway 마이그레이션**: 개발 중에 쌓인 `V1~V27`을 2026-10-06에 그 결과 스키마 그대로의 `V1__baseline.sql` 하나로 합쳤습니다(운영 DB가 생기기 전). 예전 단계별 변경은 git 이력에 있습니다.
  - 합친 `V1`로 만든 스키마와 기존 `V1~V27`을 차례로 적용한 스키마를 `pg_dump --schema-only`로 비교해 같음을 확인했습니다. 시드 데이터는 처음 관리 계정·최상위 부서만 `V1` 이 넣고(아래), 나머지는 앱(`LeaveDataInitializer`)이 넣습니다.
  - 합치기 전부터 있던 로컬 DB는 데이터를 유지하고 `flyway_schema_history`만 `V1__baseline` 한 줄로 바꿨습니다. 다른 로컬 DB도 같은 방법으로 맞추거나 지우고 새로 만듭니다.
  - 스키마 변경은 이제 `V1__baseline.sql`을 고치지 않고 `V2`부터 새 버전으로 추가합니다. 지금은 `V2~V40` 이 쌓여 있고(`V34`·`V35` 는 암호화 키가 필요해 자바 마이그레이션, `V37` 은 쓰지 않던 옛 칸 정리, `V38` 은 휴직, `V39` 는 이벤트 로그 연도별 파티셔닝, `V40` 은 휴가 직접 등록 표시), 첫 배포 때도 다시 합치지 않고 그대로 둡니다(2026-11-03 결정). 다음 변경은 `V41` 부터입니다.
  - 예외 한 번(2026-11-12, 선임 지시): 처음 관리 계정 INSERT 를 `V1__baseline.sql` 끝에 직접 넣었습니다. 체크섬이 바뀌어 그 전에 만든 로컬·testenv DB 와 백업은 Flyway 확인에서 멈추므로 DB 를 새로 만들어야 합니다. 자세한 것은 `backend/src/main/resources/db/migration/README.md`.
  - **운영 DB가 한 번이라도 생긴 뒤에는 이미 적용된 마이그레이션을 고치거나 합치지 않습니다.** 바꿀 것은 새 버전으로 추가합니다.
- **문서**: 연차 규칙 요약 [docs/policy/policy-overview.md](docs/policy/policy-overview.md), 연차 정책 확인서(설정별 설명·계산식·휴직 계산기·회사 확인 목록) [docs/policy/leave-policy-check.html](docs/policy/leave-policy-check.html), 개발자 문서(구조·빌드와 배포·설정·보안과 암호화·권한·자동 작업·SSE·백업/복원·오류 코드 등) [docs/developer/developer-reference.html](docs/developer/developer-reference.html), 결정 기록 `docs/decisions/`, 운영 설치·백업 [DEPLOY.md](docs/operations/DEPLOY.md), 서버 보안 [DEPLOY.md](docs/operations/DEPLOY.md) 17장, 개발 PC 서버 종료·재시작 [RUN.md](docs/operations/RUN.md), 테스트 환경 [testenv/README.md](testenv/README.md), 권한별 사용 안내서 `docs/user/`(사원·팀장·인사관리자), 11월 화면 변경 눈 확인 목록 [docs/testing/visual-check-2026-11.md](docs/testing/visual-check-2026-11.md)

## 라이선스
사내 사용 목적.
