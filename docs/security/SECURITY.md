# 보안 가이드 — 코드 보호 & 서버 보안

> **핵심 결론:** 서버(root)를 완전히 장악당하면 코드를 100% 숨기는 것은 원리적으로 불가능합니다.
> 따라서 방어의 우선순위는 **① 서버 탈취 자체를 막기(가장 중요) → ② 탈취되더라도 데이터 보호** 입니다. 사내 전용 배포라 코드 난독화는 하지 않습니다(5장).

---

## 1. 코드 보호의 현실

| 자산 | 노출 정도 | 대응 |
|------|-----------|------|
| 백엔드 `app.jar` | 디컴파일러로 거의 복원 가능 | 서버접근 통제(2장). 사내 전용이라 난독화하지 않음(5장) |
| 프론트 JS | 브라우저로 내려가는 공개 코드 | 원래 숨길 수 없음(최소화만) |
| 실행 중 메모리·키 | root면 접근 가능 | 서버 접근 통제가 유일한 실효 방어 |

→ **가장 효과적인 "코드 보호"는 서버에 아무나 못 들어오게 하는 것**입니다.

---

## 2. 서버 보안 강화 (실질 방어 · 필수)

### 2-1. SSH 잠그기
```bash
# 키 기반 로그인만 허용, 비밀번호/루트 로그인 차단
sudo nano /etc/ssh/sshd_config
#   PasswordAuthentication no
#   PermitRootLogin no
sudo systemctl restart ssh
```
- 접속은 **SSH 키**로만. 개인키는 담당자 PC에만 보관.

### 2-2. 방화벽 최소 개방
```bash
sudo ufw default deny incoming
sudo ufw allow 22/tcp      # (가능하면 사내 IP만 허용)
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw enable
```
- **5432(DB)·8080(백엔드)은 절대 외부 개방 금지** — 현재 구성상 컨테이너 내부에서만 통신하므로 기본적으로 안전합니다.

### 2-3. 자동 보안 업데이트 & 침입 차단
```bash
sudo apt install -y unattended-upgrades fail2ban
sudo systemctl enable --now fail2ban
```

### 2-4. 최소 권한
- 설치·운영은 root 계정으로 합니다(`whoami` 가 `root` 인 셸). docker 그룹에는 아무도 넣지 않습니다. 그룹 계정은 sudo 없이 컨테이너 안의 `/run/secrets/master_key` 를 읽을 수 있기 때문입니다(2026-11-17 결정, `install.sh`, DEPLOY.md).
- 서버에 소스·비밀키를 남기지 말 것(발급용 라이선스 **비공개 키는 서버에 두지 않음**).
- 설치 묶음은 폴더 755·파일 644·주인 root 로 만들고 `tar --no-same-owner --no-same-permissions -xf` 로 풉니다. `install.sh`·`setup.sh` 는 설치 폴더·스크립트·compose·`images.tar`·`.env`·`secrets/` 가 root 소유가 아니거나 그룹·다른 사람이 쓸 수 있으면 멈춥니다(`check_install_perms`, 2026-11-20 점검 M3).
- 서버에 uid 10001(컨테이너 앱 계정과 같은 번호) 계정이 있으면 그 계정이 백업 폴더를 읽고 쓸 수 있어 스크립트가 이름을 경고합니다(멈추지는 않음, L9).

---

## 3. 저장 데이터 보호 (디스크 암호화)

서버/디스크가 물리적으로 탈취돼도 내용을 못 읽게:
- **클라우드**: 볼륨 암호화 옵션 켜기(AWS EBS Encryption, GCP CMEK 등) — 체크박스 하나.
- **온프렘**: 설치 시 **LUKS 디스크 암호화** 사용.
- 앱이 만드는 DB 백업 파일(`pg_dump`)은 따로 암호화하지 않습니다(2026-10-29 결정). 그 안의 개인정보 칸은 이미 암호문이고(6장 "개인정보 칸 암호화"), 나머지(ID·날짜·숫자·회사 설정)는 평문입니다. 백업 폴더(기본: 설치 폴더 안 `backups/`, 2026-11-12)는 `install.sh`·`setup.sh` 가 앱 계정(uid 10001) 소유·700 으로 만듭니다. 시스템 폴더·설치 폴더나 그 상위·`secrets/`·파일이 든 남의 폴더(링크로 가리켜도)는 거절하고 아무것도 바꾸지 않습니다(재점검 N1). 서버 안 백업은 서버와 함께 잃으므로 사본은 서버 밖에 둡니다(DEPLOY.md 13장).
- 앱 백업과 DEPLOY 13장의 수동 백업은 로그인 세션 표(`spring_session*`)의 데이터를 빼고 만듭니다(수동 백업은 umask 077, 2026-11-20 점검 L6). 화면 복원은 다른 마스터 키로 만든 백업을 DB 를 건드리기 전에 거절합니다(L3).

> 주의: 서버가 켜져 있고 root가 뚫리면 디스크 암호화는 무력화됩니다(이미 복호화 상태). 디스크 암호화는 **"꺼진 서버/디스크 도난"**에 대한 방어입니다.

---

## 4. 비밀정보 관리 (Docker secrets)

- **DB 비밀번호·SMTP 비밀번호·공휴일 API 키·마스터 키는 `.env` 가 아니라 Docker secret 파일로 관리**합니다.
  - `secrets/master_key`(마스터 키, 16진수 64자리, **유일한 평문 파일**), `secrets/db_password`, `secrets/mail_password`(SMTP 비밀번호), `secrets/holiday_api_key`(공휴일 API 키) → 컨테이너 내부 `/run/secrets/` 로만 주입, Spring `configtree` 로 로딩.
  - **설정값 암호화(2026-11-12):** 마스터 키 외의 secret 파일 3개와 `.env` 의 `POSTGRES_DB`·`POSTGRES_USER`·`MAIL_USERNAME`·`MAIL_FROM` 은 `ENC(v1:…)` 암호문으로 둡니다. 마스터 키에서 설정 전용 키(HMAC 라벨 `annual-leave/config-encryption/v1`)를 따로 뽑아 AES-256-GCM 으로 암호화하고, 앱이 켜질 때 `ConfigDecryptingEnvironmentPostProcessor` 가 풉니다. 풀지 못하면 앱이 켜지지 않고 설정 이름만 로그에 남깁니다(값은 남기지 않음). 넣기는 `sudo bash setup.sh encrypt-config`(평문은 표준 입력으로만). 규칙: [설정값 암호화 결정](../decisions/2026-11-12-config-encryption.md), 절차: [DEPLOY.md](../operations/DEPLOY.md) 11장.
  - postgres 에는 DB 이름·사용자·비밀번호를 넘기지 않습니다(암호문을 못 풂). 처음 한 번만 `setup.sh` 가 root 만 읽는 임시 평문 파일(600)로 DB 를 만들고 지웁니다.
  - `install.sh`·`setup.sh` 가 없으면 **자동 생성**(`master_key` 는 `install.sh`, `db_password` 는 `setup.sh` 가 무작위, `mail_password`·`holiday_api_key` 는 빈 파일로 만든 뒤 `encrypt-config` 로 입력).
  - `master_key` 는 사본을 서버 밖에 따로 보관합니다. 없거나 16진수 64자리가 아니면 백엔드가 켜지지 않고, 잃으면 DB 와 백업의 개인정보 칸과 `ENC` 설정값을 풀 수 없습니다. 예전 이름은 `data_key` 로, `install.sh`·`setup.sh` 가 같은 값으로 `master_key` 를 만들고 `data_key` 는 그대로 둡니다(앱도 `master_key` 가 없으면 `data_key` 를 읽음).
  - 메일 본문(임시 비밀번호·재설정 토큰)은 로그에 남기지 않습니다.
- `.env`(LICENSE_KEY·접속주소 등)와 `secrets/` 는 **git 커밋 금지**(`.gitignore`). 권한: `.env` 는 644(root 소유, `install.sh` 가 맞춤. 비밀번호·키를 담지 않고 비밀값은 `secrets/` 에 둠), `chmod 700 secrets && chmod 644 secrets/*`(파일 644 는 컨테이너의 비-root 사용자가 읽기 위함, 디렉터리 700 이 다른 사용자의 접근을 막음).
- 시크릿 교체: 메일 비밀번호·공휴일 키는 `encrypt-config` 후 `up -d --force-recreate backend`. DB 비번은 컨테이너에서 `ALTER USER` 로 바꾸고 새 값을 암호문으로 넣거나 볼륨을 다시 만듦(DEPLOY.md 11-4). **`master_key` 는 바꾸지 않습니다**(바꾸면 저장된 개인정보·옛 백업·`ENC` 설정값을 읽지 못함. 키 교체 기능은 아직 없음).
- 마스터 키는 지금 `secrets/` 평문 파일(폴더 700)로 둡니다. 회사 키 관리 방식(sdpKeyStore)을 들이기 전의 임시 방식입니다(2026-11-05). 서버 root 는 마스터 키를 읽을 수 있으므로 `ENC` 값도 풀 수 있습니다. `ENC` 는 `.env`·`secrets/` 가 따로 새거나 사람이 볼 때를 막습니다. 예전의 시크릿 암호화 보관 스크립트(`secrets-encrypt.sh`·`secrets-decrypt.sh`)는 쓰지 않기로 해 2026-11-10 삭제했습니다(점검 M3: 평문 없이 다시 돌리면 `data_key` 를 묻지 않고 새 값으로 덮어쓸 수 있었음).
- **디스크 암호화(LUKS/클라우드 볼륨)** 를 함께 쓰면 "꺼진 서버/디스크 도난"까지 방어됩니다(3장).
- 라이선스 **발급용 비공개 키**는 서버가 아니라 **별도 안전한 곳**(암호관리자/오프라인)에 보관.

---

## 5. 코드 난독화 — 사용하지 않음

- **사내 전용 배포**(고객사 납품 없음)라 난독화하지 않고 일반 `bootJar` 로 만든 jar 를 배포합니다(2026-10-20 결정). 서버에 접근할 수 있는 사람이 내부 관리자뿐이라 얻는 것이 적고, 이름이 바뀌어 깨질 위험과 배포마다 검증하는 부담만 남기 때문입니다.
- 코드 보호는 서버 접근 통제(2장)와 데이터 보호(3·4장)로 합니다. 난독화는 원래도 디컴파일을 막지 못하고 읽기 어렵게만 하는 보조 수단입니다.
- 쓰지 않던 ProGuard 빌드 작업(`bootJarObf`)과 규칙 파일(`proguard-rules.pro`)은 2026-11-16 지웠습니다. 고객사 배포가 생기면 처음부터 다시 검토합니다(예전 설정·절차는 git 이력에 있음).

---

## 6. 애플리케이션 레벨 보안 (이미 적용됨)

- 비밀번호 **BCrypt** 해시 저장, API 응답에 비밀번호/해시 **미노출**
- **서버 세션 인증**(Spring Session JDBC, 세션은 PostgreSQL 저장) + 역할기반 접근제어(RBAC), 메서드 단위 인가
  - 세션 쿠키 `SESSION`: **HttpOnly · SameSite=Lax** (JS에서 읽을 수 없음). Secure 는 `SESSION_COOKIE_SECURE` 값을 따른다(기본 `true`). 폐쇄망 HTTP 방식(DEPLOY.md 모드 B)은 `false` 로 두므로 그때는 Secure 가 꺼진다
  - **CSRF 보호**: `GET /api/auth/csrf` 로 `XSRF-TOKEN` 쿠키 발급 → POST/PUT/PATCH/DELETE 는 `X-XSRF-TOKEN` 헤더 필수(없으면 403). `XSRF-TOKEN` 쿠키는 **SameSite=Lax**(2026-11-03 ZAP Z5), Secure 는 HTTPS 요청일 때. 화면이 값을 읽어 헤더로 보내야 하므로 HttpOnly 는 일부러 끈다(다른 사이트의 스크립트는 이 쿠키를 읽을 수 없어 헤더를 만들 수 없다)
  - **로그인 시 세션 ID 재발급**(세션 고정 방어), 로그아웃(`POST /api/auth/logout`) 시 **그 사용자의 모든 세션 폐기**(모든 기기). 세션을 지우면(로그아웃·비밀번호 변경·재설정·퇴사) 그 사용자의 열린 실시간 연결에 `signed-out` 을 보내 화면이 로그인 상태를 다시 확인한다
  - **자동 로그아웃 10분**(`SESSION_TIMEOUT`, 기본 10m): 화면이 클릭(터치)·키보드·스크롤 입력을 세어(마우스 이동은 제외) 그 시간 동안 없으면 `POST /api/auth/idle-logout` 으로 그 브라우저의 세션만 끝내고 로그인 화면으로 보낸다(1분 전 안내, 같은 브라우저의 탭끼리 공유). 화면이 스스로 하는 요청(알림 새로 고침·실시간 갱신)은 사용으로 치지 않는다. 시간은 `/api/auth/me` 의 `idleTimeoutSeconds` 로 화면에 알린다. 운영은 `.env` 의 `SESSION_TIMEOUT` 으로 바꾼다(2026-11-16, `docker-compose.prod.yml` 이 넘기고 없으면 `10m`). 값은 `10m`·`1h` 처럼 단위를 붙여야 하며, 단위 없는 숫자(초로 읽힘) 등 틀린 모양이면 `setup.sh` 가 멈추고 앱도 켜지지 않는다(`SessionTimeoutSettingCheck`)
  - 서버 세션도 같은 시간 동안 요청이 없으면 만료된다(브라우저를 닫은 경우). 쓰고 있는 동안에는 화면이 2분마다 알려 서버 세션이 먼저 끝나지 않는다. 서버 재시작 후에도 세션 유지(DB 저장). 세션 쿠키는 브라우저를 닫으면 지워진다
  - 로그인 유지(브라우저를 닫아도 로그인된 채로)는 없다. 로그인 화면의 "아이디 저장"은 아이디만 브라우저(localStorage)에 기억한다
  - 실시간 갱신 연결(`GET /api/realtime`, SSE)은 로그인한 사람만 열 수 있고, "바뀜" 신호만 보낸다(데이터 없음). 화면은 기존 API(권한 검사 그대로)로 다시 불러온다. 숨은 탭은 연결을 끊는다. 로그인·로그아웃은 신호를 보내지 않는다
  - 실시간 연결은 **직원당 10개까지**. 넘으면 그 직원의 가장 오래된 연결에 `replaced` 를 보내고 닫으며, 화면은 그 탭이 다시 보일 때만 다시 연결한다(연결을 수천 개 열어 서버 자원을 묶어 두는 것 방지)
  - **퇴사 처리 시 해당 직원의 세션 즉시 폐기**
  - **휴직 중 로그인·화면 차단**(2026-11-19): 오늘이 확정된 휴직 기간 안이면 아이디·비밀번호가 맞을 때만 휴직 기간을 넣은 안내(403 `ABSENCE_LOGIN_BLOCKED`)로 로그인을 거부하고, 틀리면 평소 실패 안내만 해 휴직 사실을 드러내지 않는다. 맞는 비밀번호도 퇴사자처럼 로그인 실패 횟수에 센다. 이미 열린 세션도 휴직 시작일부터 `AccountStateFilter` 가 허용 목록(login·csrf·logout·자동 로그아웃·비밀번호 재설정 세 경로 `POST /api/auth/password-reset/request|check|confirm`, 2026-11-20 점검 L2) 외 요청을 같은 403 으로 막고, 화면은 전체 화면 안내로 바뀐다. 휴직이 확정(승인·자동 승인·직접 등록)되거나 기간이 바뀌어 오늘을 덮으면 커밋 직후 그 직원의 모든 세션을 끊는다(`LeaveOfAbsenceService`, `SessionTerminator`). 열린 화면은 실시간 신호로 바로 로그인 화면으로 간다
- **비밀번호 수명주기**
  - 계정 생성·엑셀 가져오기 시 **서버가 임시 비밀번호를 생성**하고 계정 생성 메일로만 전달합니다(관리자에게 비공개). 신규 계정은 **첫 로그인 시 비밀번호 변경 강제**(변경 전에는 login·csrf·me·logout·자동 로그아웃·비밀번호 변경·비밀번호 재설정 세 경로(`POST /api/auth/password-reset/request|check|confirm`, 2026-11-19 점검 L1)·라이선스 조회 외 API 차단, 403 PASSWORD_CHANGE_REQUIRED)
  - **재설정 링크**: 토큰은 SHA-256 해시만 저장, 30분 유효·1회용, 새 토큰 발급 시 이전 토큰 무효화, 비밀번호 찾기 응답은 계정 존재 여부와 무관하게 동일(계정 존재 비노출), 이메일당 30분 1회·접속 IP당 1시간 20회 제한
  - **새 비밀번호 규칙**(내 비밀번호 변경·재설정 링크, `PasswordPolicy`, 화면 `passwordSchema.ts` 도 같은 규칙): KISA 기준. 영문 대문자·소문자·숫자·특수문자(ASCII 기호)만 쓸 수 있고(한글·공백 불가), 그중 3종류 이상이면 8자·2종류면 10자 이상, 72자 이하(BCrypt 한도 72바이트. 넘으면 500 대신 안내), 아이디(이메일 @ 앞부분) 포함 금지. 내 비밀번호 변경에서 지금과 같은 비밀번호는 서버에서도 거부한다. 이미 쓰고 있는 비밀번호는 다시 검사하지 않는다. 규칙에 안 맞으면 재설정 링크를 쓰지 않은 채로 둔다
  - 비밀번호 변경·재설정 시 **다른 세션 종료**(변경 시 현재 세션 ID 재발급, 재설정 시 해당 사용자의 모든 세션 종료)
  - 내 비밀번호 변경에서 현재 비밀번호를 5번 틀리면 10분 동안 변경을 막는다(직원별, 메모리 기록, 맞히면 초기화). 로그인된 세션을 가로챈 사람이 현재 비밀번호를 계속 맞혀 보지 못하게 한다
  - 내 비밀번호 변경(`EmployeeService.changeMyPassword`)도 로그인처럼 트랜잭션으로 감싸지 않는다. 비밀번호 비교·해시 계산 동안 DB 연결을 붙잡지 않고, 조회·저장만 각각 짧게 한다(2026-11-10 점검 M2). 새 비밀번호가 지금과 같으면 비교 전에 먼저 거절한다
- **경로 인코딩 우회 방지**: 계정 상태·라이선스·점검 필터와 감사 기록·실시간 신호는 디코딩한 경로(`RequestPaths`)로 판단한다. 경로에 영문·숫자·`-._~` 를 퍼센트 인코딩한 요청(`/%61pi/...`, `/%65xport`)은 400(`EncodedPathRejectFilter`)
- **로그인 브루트포스 방어**: 접속 IP당 5회 연속 실패 시(틀릴 때마다 "(n / 5)" 안내) 그 IP의 로그인 시도를 10분 차단(HTTP 429, "로그인 시도가 너무 많습니다. 나중에 다시 시도해주세요." 안내, 남은 시간은 보이지 않음). 계정은 잠그지 않아 다른 사람이 남의 아이디로 일부러 틀려도 본인 로그인은 막히지 않는다. IP 는 Caddy 의 X-Forwarded-For 기준이며 서버 재시작 시 기록이 지워진다. 마지막 실패 뒤 10분 동안 더 틀리지 않으면 실패 횟수를 잊는다. 로그인에 성공하면 그 아이디로 틀린 횟수만 지운다(다른 아이디로 틀린 횟수는 남아, 남의 비밀번호를 틀리다가 자기 계정으로 로그인해 횟수를 지우는 우회를 막는다)
  - 시도는 비밀번호를 비교하기 **전에** 먼저 센다(`LoginAttemptService.tryAcquire`, 맞으면 되돌림) — 한꺼번에 보낸 요청도 5번까지만 들어간다. 막힌 동안의 요청은 처음 한 번만 감사 기록에 남기고 나머지는 DB 를 쓰지 않는다
  - 로그인·비밀번호 찾기(`AuthService.login`, `PasswordResetService.requestReset`)는 요청 전체를 트랜잭션으로 감싸지 않고 DB 작업만 짧게 나눈다. BCrypt 비교 동안 DB 연결을 붙잡지 않아, 틀린 로그인을 동시에 많이 보내도 다른 사람의 요청이 멈추지 않는다
  - 퇴사 등 비활성 계정도 같은 비용의 비밀번호 비교를 한 번 해 응답 시간으로 "있었던 계정"을 구분하지 못하게 한다
  - 접속 IP 판단: `forward-headers-strategy: native`(Tomcat RemoteIpValve)라 사설망 프록시(Caddy)가 보낸 X-Forwarded-For 만 믿는다. 클라이언트가 넣은 `Forwarded` 헤더는 쓰지 않고, Caddy 도 지운다(`header_up -Forwarded`) — IP 를 바꿔 가며 차단을 피하거나 남의 IP 를 잠그는 것을 막는다
- **보안 응답 헤더**: Content-Security-Policy, Referrer-Policy, Permissions-Policy, X-Frame-Options: DENY, X-Content-Type-Options: nosniff
  - CSP(`SecurityConfig.CONTENT_SECURITY_POLICY`): 스크립트·연결·글꼴·그림은 같은 출처만(그림·글꼴은 data: 도), `object-src 'none'`, `base-uri 'self'`, `frame-ancestors 'none'`, `form-action 'self'`(default-src 로 대신 정해지지 않아 따로 적음, 2026-11-03 ZAP Z4). `style-src` 는 UI 라이브러리의 인라인 style 때문에 `'unsafe-inline'` 을 둔다
- **비밀정보 Docker secrets 분리**
- **개인정보 칸 암호화**(AES-256-GCM, 2026-10-30, V33~V35): 직원 이메일·이름·전화번호, 휴가의 신청·반려·취소 사유, 포상의 신청·반려·회수 사유, 휴직의 신청·반려·취소 사유(V38), 일정 제목·내용, 알림 제목·문구, 이벤트 로그의 처리자 이름·상세, 촉진 안내 메일 주소(19칸)를 백엔드가 암호화해 저장한다(엔티티 칸의 `@Convert(converter = EncryptedStringConverter.class)`, `common/crypto`). 직원 입사일·퇴사일도 같은 방식(`EncryptedLocalDateConverter`)이고, 로그인 세션 내용(`spring_session_attributes`)도 저장할 때 암호화한다(`SessionEncryptionConfig`)
  - 암호화할 때마다 새 nonce(12바이트)를 써서 같은 값도 매번 다른 암호문이 된다. 그래서 이 칸들로는 DB 에서 찾거나 정렬하지 않는다. 로그인·이메일 중복 검사는 HMAC-SHA256 지문 칸 `email_hash` 로 하고, 이름 등 글자 검색은 읽어 온 뒤 자바에서 한다
  - 키는 `app.crypto.key`(16진수 64자리, 운영·testenv 는 Docker secret `master_key`, 2026-11-12 전 이름 `data_key`). 같은 마스터 키가 운영 설정값 `ENC(…)` 도 연다(용도별로 다른 키를 뽑음, 4장). 없거나 형식이 틀리면 앱이 켜지지 않는다. 키를 바꾸면 저장된 값과 옛 백업을 풀 수 없으므로 바꾸지 않는다. 기준·분류: [개인정보 칸 암호화 결정](../decisions/2026-10-29-personal-data-encryption.md)
  - 비밀번호(BCrypt)·재설정 토큰(SHA-256)은 이미 일방향 해시라 암호화 대상이 아니다. 네이티브 SQL·JdbcTemplate 은 변환기를 거치지 않는다
- **엑셀 내려받기 보호**(`excel/ProtectedExportService`, 2026-10-30): 연차현황표 엑셀(`POST /api/reports/leave-usage/export`)과 사용자 엑셀(`POST /api/employees/export`)은 사유(필수, 200자까지)를 받고, 내려받을 때마다 새 무작위 비밀번호(12자, `SecureRandom`)로 파일을 암호화한다(오피스 Agile 암호화, AES-256)
  - 비밀번호는 내려받은 사람 본인에게 요청 안에서 바로 메일로 보낸다. 메일 주소가 없는 `admin` 은 화면에서 고른 재직자에게 보낸다. 메일이 실패하면 파일을 주지 않는다(502 `EXPORT_MAIL_FAILED`)
  - 비밀번호는 메일 본문에만 쓰고 DB·서버 로그·이벤트 로그·응답에 남기지 않는다. 이벤트 로그 상세에는 사유·받는 사람·조회 범위(리포트 엑셀만)만 붙인다
- **한 줄 입력 칸의 제어 문자 거부**(`common/validation/SingleLine`, 2026-11-03 ZAP Z1): 이름·전화번호·부서명·직급명·휴가 종류 이름과 코드·일정 제목 등 한 줄 칸에 줄바꿈·탭 같은 제어 문자(`Character.isISOControl`)가 있으면 400("{칸 이름}에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다."). 이름의 `\r` 하나로 리포트 엑셀이 모두 500 이 되던 문제를 막는다. 사유·일정 내용·메일 본문처럼 여러 줄인 칸은 해당 없다. 직원 엑셀 가져오기도 같은 검사를 한다
- **메일 전송 암호화(STARTTLS)**: 운영 compose 는 `MAIL_STARTTLS`·`MAIL_STARTTLS_REQUIRED` 를 기본 `true` 로 넘겨, 메일 서버와 암호화 연결이 안 되면 평문으로 보내지 않고 발송 실패로 둔다(2026-11-03 ZAP Z3). 앱 기본값(로컬·testenv 의 mailpit)은 끔이고, `MAIL_STARTTLS_REQUIRED` 를 따로 정하지 않으면 `MAIL_STARTTLS` 를 따른다
- 운영 프로파일에서 **Swagger/OpenAPI 문서 비활성**(API 명세 비노출)
- 액추에이터는 `health`·`info` 둘만 연다. `/actuator/health` 는 컨테이너 상태 검사용으로 공개(`{"status":"UP"}` 만), `/actuator/info`(앱 이름·설명·빌드 시각)는 **로그인한 시스템 관리자만**(로그인 없으면 401, 인사관리자 이하 403, `SecurityConfig`, 2026-11-16)
- 운영 컨테이너 로그는 컨테이너마다 10MB × 3개(30MB)까지만 남긴다(`docker-compose.prod.yml` 의 `x-logging`). 로그가 디스크를 채우지 않지만 오래된 로그는 지워진다
- **Docker 컨테이너 비-root 실행**(uid 10001)
- **요청 크기 제한**(메모리 소진/DoS 완화)
  - 파일 업로드가 아닌 요청 본문은 1MB 까지(길이를 미리 알리지 않는 chunked 요청 포함). 넘으면 413 `REQUEST_TOO_LARGE`(`RequestBodyLimitFilter`)
  - 폼 본문(`application/x-www-form-urlencoded`)은 Tomcat 이 직접 읽어 위 필터가 셀 수 없으므로 Tomcat 설정으로 같은 1MB 를 건다(`server.tomcat.max-http-form-post-size`, 기본 2MB, 2026-11-12 재점검 N3). 화면은 폼 본문을 보내지 않는다
  - 직원 엑셀 등록(multipart)은 파일 5MB·요청 8MB(`spring.servlet.multipart`). 이 주소(`POST /api/employees/import`)는 보안 설정이 URL 단계에서 인사관리자 이상인지 먼저 보므로, 사원·팀장은 본문을 읽기 전에 403 이다(`SecurityConfig`, 2026-11-20 점검 M2). 압축 폭탄은 항목 20MB·압축 비율로 막고, 한 번에 2000명까지, 엑셀이 아닌 파일은 400. 비밀번호가 걸린 파일(내보낸 엑셀을 그대로 올린 경우)도 풀고 올리라는 안내와 함께 400 이다(서버가 비밀번호를 받아 풀지 않음)
  - 올린 파일은 5MB(파일 한도와 같음)까지 메모리에서만 다룬다(`file-size-threshold`, 2026-11-03 ZAP Z6). 직원 명단이 디스크 임시 폴더에 남지 않는다. 엑셀을 읽는 POI 도 메모리에서 푼다(임시 파일 없음)
  - 운영 Caddy 는 모든 요청 본문을 10MB 까지만 앱으로 넘긴다(`Caddyfile` 의 `request_body`)
  - 올리는 요청에만 적용하며, 내려받기(리포트 엑셀·백업)는 제한하지 않는다
- 목록 API 의 page·size 범위 제한(page 0~100000, size 1~100, 사용자 목록은 리포트 화면 때문에 1~1000). 범위를 넘는 값은 400 이 아니라 범위 끝 값으로 맞춘다(`PageRequests`)
- 목록 검색어는 100자·서로 다른 단어 10개까지(넘으면 400, `common/search/SearchKeywords`, 2026-11-10 점검 L6). 단어마다 검색 조건이 붙어 단어 수천 개로 응답을 수십 초 묶거나 500 을 내던 것을 막는다. 화면 검색칸도 `maxLength` 100
- 휴직 한 건은 어떤 종류든 최대 10년(시작일 + 10년 − 1일, 2026-11-19 휴직 점검 H). 신청·직접 등록·연장·승인과 모든 미리보기에서 계산 전에 막는다. 9999-12-31 같은 종료일로 연차 미리보기가 연도마다 계산하며 서버를 붙잡던 것을 막는다
- **사용자 관리 비밀번호 입력 마스킹**
- 관리 전용 계정(`admin`)은 퇴사 처리·역할 변경을 막는다. 휴가는 직원처럼 쓸 수 있지만 리포트 엑셀·사용자 엑셀 내보내기·라이선스 인원 수에서는 뺀다
- **동료의 병가·경조사 종류 숨김**: 휴가 종류마다 "동료에게 휴가 종류 비공개" 스위치가 있고(기본 데이터는 병가·경조사가 켜짐), 켠 종류는 본인·인사관리자·시스템 관리자·그 직원을 맡은 팀장이 아니면 캘린더·대시보드에서 "이름 - 휴가"로만 보인다(건강·가족사 노출 방지)
- 로그인 후 돌아갈 주소·알림 링크는 같은 사이트 주소일 때만 이동한다(제어 문자·`\` 거부)
- 부서 추가·수정 API 는 부서장을 받지 않는다. 부서장은 사용자 관리("맡을 부서")나 부서 수정 창의 팀장 지정(`PUT /api/departments/{id}/lead`, 인사관리자·시스템 관리자)으로만 정하고, 두 길 모두 같은 규칙(`TeamLeadAssigner.assign`)을 거친다(결재자를 엉뚱하게 지정할 수 없게)
- 팀장이 등록하는 일정은 참석 대상과 안내 메일 받는 사람을 맡은 팀(하위 포함)으로만 고를 수 있다(2026-10-28 점검 M1·M4). 안내(notice) 없이 API 로 보낸 참석 대상 일정도 앱 알림은 참석 대상에게만 가고 자동 메일은 없다(2026-11-10 점검 M1, 전에는 재직자 전원에게 갔음)
- 전역 예외 처리로 **스택트레이스 미노출**, DB 제약 위반은 재시도 가능한 409로 매핑. 잘못된 주소 조건(`?=abc`)은 500 이 아니라 400, 목록 조건의 빈 값(`?statuses=,`)은 "조건 없음"으로 본다(2026-11-03 ZAP Z2)
- 관리 전용 계정은 처음에 `admin` / `admin1234!` 로 만들어지고(마이그레이션 V1), **첫 로그인 때 아이디와 비밀번호를 함께 바꾸기 전에는 다른 API 를 쓸 수 없다**(로컬·운영 모두, `AccountStateFilter` 403 `INITIAL_ACCOUNT_CHANGE_REQUIRED`, 2026-11-12). 새 아이디로 `admin` 은 쓸 수 없어 누구나 아는 아이디·비밀번호 짝이 남지 않는다. 기본 실행 프로파일 **prod**(개발용 시크릿 폴백 차단)
  - ❓ 초기 비밀번호가 고정값인 문제는 운영 항목으로 보류 중 → 7장. 설치 직후 바로 바꾸세요
- 모든 변경·로그인 **감사 로그** 기록(이벤트 로그 화면). 엑셀 내보내기·백업 파일 내려받기와 예약 작업의 자동 실행 결과도 남긴다. 단순 조회는 남기지 않는다
- **감사 로그 실패 사유**: 실패한 요청의 사유는 화면에 보인 안내(업무 예외)만 남기고, 그 밖의 예외는 종류 이름만 남긴다. SQL·테이블·제약 이름 같은 원문은 서버 로그에만 둔다(2026-11-20 점검 L4)
- **감사 로그 누락 방지**: 저장 직전 모든 칸을 칸 길이에 맞춰 자르고(상세는 "…(잘림)" 표시) NUL 문자를 지운다(`AuditService.save`). 대상 번호는 경로 변수를 숫자로 풀어 쓴다(`0000…02` → 2). 넘치는 값으로 INSERT 를 실패시켜 기록 없이 변경·내려받기를 하던 길(M4)을 막는다. 기록 실패는 요청을 막지 않고 ERROR 로그를 남긴다
- **라이선스 키** 집행(만료·사용자수·설치처) — [DEPLOY.md](../operations/DEPLOY.md) 라이선스 장 참고

### 6-1. 배포/컨테이너 하드닝
- Docker 이미지 **비-root 실행**(uid 10001), 베이스 태그 고정(temurin `21-jre-jammy`·caddy `2.8-alpine`), **HEALTHCHECK**
- compose 서비스별 **메모리 제한** + `security_opt: no-new-privileges`, JVM `-XX:MaxRAMPercentage=75.0`
- backend(8080)·postgres(5432) **외부 미노출**(내부 네트워크 전용), web(80/443)만 공개
- 백엔드 이미지는 PostgreSQL 저장소(PGDG) 서명 키를 받은 뒤 지문(`PGDG_KEY_FINGERPRINT`, `backend/Dockerfile`)을 확인하고 다르면 빌드를 멈춘다(L10)
- 개발용 npm 의존성 `glob` 은 `frontend/package.json` `overrides` 로 `^14.0.6` 에 고정(workbox-build 가 옛 버전을 묶어 둠, 2026-11-20)
- **망 나누기**(2026-11-20 점검 L8): web ─`front`─ backend ─`back`─ postgres. `back` 은 `internal: true` 라 DB 는 인터넷으로 나가지 못하고, web(Caddy)이 뚫려도 DB 로 바로 가는 길이 없다. 메일·공휴일 API 는 backend 가 `front` 로 나간다
- **특수 권한 빼기**(L8): backend·web 은 `cap_drop: [ALL]`, web 만 `NET_BIND_SERVICE`(80·443 열기)를 다시 준다. postgres 는 진입 스크립트가 root 로 시작해 폴더 주인을 맞춘 뒤 postgres 계정으로 바꾸므로 그대로 둔다. `read_only` 파일 시스템은 쓰지 않는다
- 의존성 최신 유지: Spring Boot **4.1.1**(Spring Security 7.1.1)·POI 5.4.0·springdoc 3.1.1
  - Boot 4.1.1 이 관리하는 Tomcat 11.0.24 · Jackson 3.1.5/2.21.5 에 알려진 CVE 가 있어 `backend/build.gradle.kts` 에서 **Tomcat 11.0.26 · Jackson 3.1.7 / 2.21.7** 로 덮어쓴다(2026-10-20, OSV 재조회 결과 남은 항목 없음). Boot 를 4.1.2 이상으로 올릴 때 그 관리 버전이 이보다 같거나 높으면 덮어쓰기 세 줄을 지운다.
- `.gitignore` 에 `secrets/`·`secrets.enc/`·`*.key`·`master.key`·`*.pem`·`application-secret.yml`·`.env*`·DB 덤프(`*.dump`)·배포 산출물 제외

### 6-2. 신뢰성/정합성 통제
- 연차 잔액 **낙관적 락(@Version)** + 승인 시점 잔액 재검증 → 동시 승인 over-spend/lost-update 방지
- 휴가 **차감액(deductedDays)** 을 기간(days)과 분리 저장 → 유형별 차감 정확
- **활성 정책 단일 보장**(부분 유니크 인덱스), 사용자 생성 **직렬화**(advisory lock)로 라이선스 인원 초과 방지
- 부서 구조 변경(상위 부서 이동 등) **직렬화**(advisory lock, `DepartmentRepository.lockTree`) → 두 관리자가 동시에 부서를 서로의 하위로 옮겨 생기던 순환 방지. 하위 부서 재귀 쿼리(`UNION`)·상위 부서를 따라가는 탐색(`Department.selfAndAncestors`)은 혹시 순환이 있어도 끝난다

> 정적(SonarQube)·동적(OWASP ZAP) 기준 취약점 점검과 코드 점검을 여러 차례 수행하고 발견 항목을 조치했습니다(SonarQube 2026-10-29, ZAP Active Scan 2026-11-03, 코드 점검 2026-11-10 기준). SQL 인젝션(파라미터 바인딩)·RCE·로그 인젝션 소지 없음 확인. 정확한 의존성 CVE 전수 확정은 Trivy/OWASP-Dependency-Check 스캔을 권장합니다.

---

## 7. 보안 점검 기록 · 남은 항목

- [2026-10-13 보안 점검](../decisions/2026-10-13-security-review.md), [2026-10-14 취약점 분석](../decisions/2026-10-14-security-review.md)에서 고친 항목(경로 인코딩 우회 H1, 로그인 DB 연결 고갈 M1·L6, 요청 크기 M2, 부서 순환 M3 등)은 6장에 반영했습니다.
- 항목마다 고쳤는지·하지 않기로 했는지는 [2026-10-14 취약점 분석](../decisions/2026-10-14-security-review.md)의 결정·진행 표에 적습니다.
- [2026-10-28 취약점 점검](../decisions/2026-10-28-security-review.md)(그 뒤 변경분)은 중간 4건·낮음 7건을 고쳤고 그 문서의 결정·진행 표에 적었습니다(팀장 담당 범위 M2, 일정 참석 대상·안내 메일 받는 사람 M1·M4, 업로드 경로 외 multipart L3 등).
- [2026-11-03 ZAP Active Scan](../decisions/2026-11-03-zap-active-scan.md)의 Z1~Z6(한 줄 칸 제어 문자, 400 이어야 할 요청, 메일 STARTTLS 필수, CSP `form-action`, XSRF-TOKEN SameSite, 업로드 임시 파일)은 모두 고쳐 6장에 반영했습니다. 오탐·의도한 설정·운영 항목은 그 문서의 "하지 않음" 표에 있습니다.
- [2026-11-10 문서 대조·취약점 점검](../decisions/2026-11-10-fable-review.md)에서 고친 것: M1 일정 알림 범위(`4b87c6f2`), M2 내 비밀번호 변경 트랜잭션(`f39abf3b`), M3 시크릿 암호화 스크립트 삭제(`d76dd229`), L6 검색어 상한(`f44314a5`), L7 리포트 엑셀 요청의 빈 값(`f1cda1a1`).
- ❓ 운영(설치·배포) 항목은 2026-10-13 에 보류했습니다: admin 초기 비밀번호 고정값, 앱의 DB 슈퍼유저 접속, HTTP 평문(모드 B), Caddy 컨테이너 root 실행, pg 클라이언트 최소 버전. 시크릿·개인정보 키 보관도 지금은 `secrets/` 평문 파일이며, 회사 키 관리 방식을 들일 예정입니다(4장).

---

## 보안 점검 체크리스트
- [ ] SSH 키 로그인만, 루트/비번 로그인 차단
- [ ] 방화벽 22/80/443만, DB/백엔드 포트 외부 차단
- [ ] 디스크/볼륨 암호화
- [ ] `.env` 권한 644(root 소유, 비밀값 없음), git 미포함 / `secrets/` 권한 디렉터리 700·파일 644, git 미포함
- [ ] DB 비번은 **Docker secrets(`secrets/*`)** 로 관리(무작위·강력)
- [ ] 라이선스 비공개 키 서버 밖 보관
- [ ] `secrets/master_key`(마스터 키, 예전 `data_key`) 사본 서버 밖 보관
- [ ] `.env`·`secrets/` 의 DB 이름·사용자·비밀번호, 메일 계정·발신 주소·비밀번호, 공휴일 키가 `ENC(…)` 인지(`setup.sh` 를 다시 실행하면 평문을 찾아 물음)
- [ ] 정기 백업(백업 폴더 앱 계정 소유·700) + 자동 보안 업데이트
