# 서버 종료 · 재시작 가이드

> 이 PC에는 JDK 21, Node.js, Docker Desktop이 설치되어 있고, 프로젝트는 **`C:\projects\annual-leave`** 에 있습니다. 경로에 한글이 없어 junction 없이 그대로 씁니다. 모든 명령은 `C:\projects\annual-leave` 기준입니다.

구성 요소와 포트
- **PostgreSQL 16** — Docker 컨테이너(`annual-leave-db`, `docker compose up -d postgres`), 포트 **5432**(이 PC에서만 접속). 보통 계속 켜둡니다.
- **백엔드(Spring Boot)** — 포트 **8080**
- **프론트엔드(Vite)** — 포트 **5173**

---

## 1. 종료 (Stop)

### 가장 쉬운 방법: 실행 중인 터미널에서 `Ctrl + C`
백엔드/프론트를 터미널이나 IntelliJ에서 띄웠다면 해당 창에서 `Ctrl + C` (IntelliJ는 ■ 정지 버튼).

### 포트로 강제 종료 (PowerShell)
```powershell
# 8080(백엔드) 종료
Stop-Process -Id (Get-NetTCPConnection -LocalPort 8080 -State Listen).OwningProcess -Force -ErrorAction SilentlyContinue
# 5173(프론트) 종료
Stop-Process -Id (Get-NetTCPConnection -LocalPort 5173 -State Listen).OwningProcess -Force -ErrorAction SilentlyContinue
```

### Gradle 데몬까지 정리 (선택)
```powershell
C:\projects\annual-leave\gradlew.bat --stop
```

### PostgreSQL 컨테이너 (보통 끌 필요 없음)
```powershell
cd C:\projects\annual-leave
docker compose stop postgres       # 중지 (데이터는 볼륨에 남음)
docker compose up -d postgres      # 시작
docker compose ps postgres         # 상태 확인
```

---

## 2. 재시작 (Start)

### (0) DB 확인 — Docker Desktop이 켜져 있으면 보통 그대로 OK
```powershell
cd C:\projects\annual-leave
docker compose ps postgres         # STATUS가 Up (healthy)면 됨
docker compose up -d postgres      # 꺼져 있으면 시작
```

### (A) 백엔드
```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.11'   # JDK 17도 설치되어 있어 21을 지정
cd C:\projects\annual-leave
.\gradlew.bat :backend:bootRun
```
- `bootRun` 은 자동으로 `local` 프로파일로 실행됩니다(로컬 비밀값은 git 제외 파일 `backend/application-secret.yml`).
- 마스터 키 `app.crypto.key`(16진수 64자리, `openssl rand -hex 32`)를 `backend/application-secret.yml` 에 넣어야 켜집니다. 한 번 정하면 바꾸지 않습니다(바꾸면 개발 DB 의 암호문을 풀 수 없음). 이 키가 개인정보 칸과 설정값 `ENC(…)` 를 모두 엽니다.
- `application-secret.yml` 의 공휴일 키·메일 계정 등은 평문 그대로 둬도 됩니다(`ENC(` 로 시작하지 않으면 평문). 운영처럼 `ENC(…)` 로 적어도 같은 키로 풀립니다. 만드는 법: 개발자 문서(`docs/developer/developer-reference.html`) 4-1 장의 설정값 암호화 도구(`java -Dloader.main=…ConfigCipherTool -cp app.jar …`).
- 백업·복원 화면은 PostgreSQL 16 클라이언트(`pg_dump`·`pg_restore`·`psql`)를 씁니다. 로컬 기본 폴더는 `C:/tool/pgsql/bin`(다르면 환경변수 `BACKUP_PG_BIN`), 백업 파일은 `C:/annual-leave-backup`(`BACKUP_DIR`)에 생깁니다.
- 기동 완료 로그: `Started LeaveManagementApplication`
- 확인: http://localhost:8080/swagger-ui

### (B) 프론트엔드 (새 터미널)
```powershell
cd C:\projects\annual-leave\frontend
npm run dev
```
- 확인: http://localhost:5173  (새 DB 의 처음 로그인 `admin` / `admin1234!`, 첫 로그인 때 아이디·비밀번호를 함께 바꾸고 그 뒤로는 새 아이디로, 입력이 10분 없으면 자동 로그아웃)
- 휴대폰 테스트: 같은 와이파이(공유기)에 연결한 휴대폰에서 `http://<PC의 IP 주소>:5173` (Vite 실행 시 `Network:` 줄에 나오는 주소).
  안 열리면 Windows 방화벽이 막은 것이므로 "Windows 보안 경고" 창에서 **개인 네트워크** 허용, 또는 관리자 PowerShell에서
  `New-NetFirewallRule -DisplayName "Vite 5173 (개발)" -Direction Inbound -Protocol TCP -LocalPort 5173 -Action Allow -Profile Private`

---

## 3. IntelliJ 로 실행 (권장)
1. **`C:\projects\annual-leave`** 폴더 열기
2. Gradle JVM = JDK 21 확인 (Settings → Build Tools → Gradle)
3. 실행 구성 **`backend (local)`** ▶ 실행 → 백엔드 8080 (저장소의 `.run/` 에 들어 있는 구성으로, `local` 프로파일을 켭니다. `backend bootRun (local)` 도 같음)
   - `LeaveManagementApplication` 을 프로파일 없이 바로 실행하면 기본값인 `prod` 설정으로 켜지므로 로컬 개발에 쓰지 않습니다.
4. 실행 구성 `frontend dev` ▶ 실행, 또는 하단 Terminal에서 `cd frontend; npm run dev` → 프론트 5173
- 이미 8080/5173이 떠 있으면 위 "종료"로 먼저 내리고 실행하세요.

---

## 4. 자주 겪는 문제
- **포트 사용 중(8080/5173)**: 위 "포트로 강제 종료" 실행 후 다시 시작.
- **`gradlew` 가 JDK를 못 찾음**: `JAVA_HOME` 을 JDK 21로 지정했는지 확인.
- **테스트가 `ClassNotFoundException`**: 프로젝트를 한글이 들어간 경로로 옮긴 경우의 문제 → ASCII 경로 junction(예: `C:\alwork`)에서 실행(또는 IntelliJ 테스트 러너 사용). 자세한 내용은 [README.md](../../README.md) 참고.
- **테스트 중 Testcontainers 오류**: DB를 띄우는 테스트(`*IntegrationTest`·`*MigrationTest`)는 Docker가 필요 → Docker Desktop이 켜져 있는지 확인. 이 PC는 메모리가 부족해 평소에는 이 둘을 빼는 Gradle init 스크립트(`-I`)로 테스트를 돌리고, main 병합 전에만 한 번 함께 돌립니다(CLAUDE.md 참고).
- **기동 직후 암호화 키 오류로 꺼짐**: `backend/application-secret.yml` 에 `app.crypto.key` 가 없거나 64자리가 아닌 경우 → 위 (A) 참고.
- **DB 연결 실패**: Docker Desktop이 켜져 있는지, `docker compose ps postgres` 로 컨테이너가 Up인지 확인.
