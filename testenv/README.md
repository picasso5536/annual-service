# 테스트 환경

기능 테스트와 취약점 점검을 위한 환경입니다. 운영과 같은 구성으로 돌립니다.
- 배포용 jar, `prod` 설정, 앞단 Caddy를 그대로 씁니다.
  - 접속은 HTTP입니다. 운영의 HTTP 모드(`docs/operations/DEPLOY.md` 모드 B)와 같습니다.
  - 자체 인증서 경고가 번거로워서 2026-10-22에 HTTPS를 껐습니다.
- 개발 환경과는 완전히 따로 돌아갑니다. 개발 DB(5432), API(8080), Vite(5173)를 건드리지 않습니다.
- **메일은 밖으로 나가지 않습니다.** 앱이 보내는 메일은 모두 가짜 메일 서버(mailpit)에 모입니다.

| 무엇 | 주소 |
|---|---|
| 앱 | http://localhost:8088 |
| 받은 메일 | http://localhost:8025 |

- 두 주소 모두 이 PC에서만 열립니다.
- DB 프로그램(HeidiSQL 등)으로 볼 때는 `127.0.0.1:15432`(DB `annual_leave`, 사용자 `leave`, 비밀번호는 `testenv/secrets/db_password`)로 접속합니다. 이 PC에서만 열리고, 개발 DB(5432)와 겹치지 않습니다. 개인정보 칸은 암호문으로 보입니다.
- HTTP라서 세션 쿠키의 `Secure`(HTTPS에서만 전송) 설정을 껐습니다.
- 취약점 점검을 하면 "암호화되지 않은 접속"과 "Secure 없는 쿠키"가 나옵니다. 둘 다 HTTP 모드라서 생기는 것으로, 이미 알고 있는 항목입니다.

## 명령

저장소 맨 위 폴더에서 PowerShell로 실행합니다. Docker가 켜져 있어야 합니다.

```powershell
.\testenv\setup.ps1              # 지금 코드로 jar 를 빌드하고 띄운다(데이터는 그대로)
.\testenv\setup.ps1 -SkipBuild   # 빌드 없이 지난번 jar 로 띄운다
.\testenv\setup.ps1 -Reset       # DB·백업·메일을 모두 지우고 빈 DB 로 처음부터(서버 첫 설치와 같음, admin 첫 로그인부터)
.\testenv\setup.ps1 -Reset -Seed # 위와 같지만 가짜 조직·직원·휴가 테스트 데이터를 넣는다(관리 계정 sysop)
docker compose -f testenv\docker-compose.yml stop      # 잠시 멈춤(데이터 유지)
docker compose -f testenv\docker-compose.yml down -v   # 완전히 지움
docker compose -f testenv\docker-compose.yml logs -f backend   # 서버 로그
```

- 코드를 고친 뒤 `setup.ps1`을 다시 실행하면 새 jar로 바뀝니다.
- main 코드가 바뀌면 다시 빌드합니다. 그 전에 DB를 덤프해 둡니다.
  ```powershell
  docker exec annual-leave-test-postgres-1 pg_dump -U leave -d annual_leave -Fc -f /tmp/testenv.dump
  docker cp annual-leave-test-postgres-1:/tmp/testenv.dump <저장 폴더>\testenv-<날짜>.dump
  ```
  PowerShell 5.1 에서 `>` 로 받으면 파일이 깨지므로 컨테이너 안에서 만든 뒤 `docker cp` 로 꺼냅니다.
  되돌릴 때는 backend 컨테이너를 멈춘 상태에서 `pg_restore --clean --if-exists --no-owner --single-transaction` 으로 복원합니다. 덤프 파일은 저장소 안에 두지 않습니다.
- 처음 실행할 때는 이미지를 받고 빌드하느라 몇 분 걸립니다.

### 휴대폰·다른 PC에서 접속 (사내망에 열기)

```powershell
.\testenv\setup.ps1 -SkipBuild -Lan   # 사내망에 연다 → http://<이 PC IP>:8088 (끝에 주소를 알려 줌)
.\testenv\setup.ps1 -SkipBuild -LanIp 192.168.0.10   # IP 를 못 찾거나 직접 정할 때
.\testenv\setup.ps1 -SkipBuild        # 다시 이 PC 전용으로 닫는다
```

- 메일 속 링크도 그 IP 주소로 바뀌어서, 휴대폰에서 받은 메일의 링크가 열립니다.
- 테스트 계정 비밀번호가 모두 같습니다. **테스트하는 동안만 열고, 끝나면 닫으세요.**
- **첫 로그인 전인 빈 DB(`-Reset` 직후)는 `-Lan` 으로 열지 마세요.** 처음 관리 계정의 아이디·비밀번호는 문서에 적혀 있어, 사내망의 다른 사람이 먼저 첫 로그인을 하면 관리 계정을 가져갈 수 있습니다. `-Lan` 없이 이 PC 에서 첫 로그인(아이디·비밀번호 바꾸기)을 마친 뒤 `-Lan` 으로 여세요. 첫 로그인 전에 `-Lan` 으로 열면 `setup.ps1` 이 마지막에 빨간 경고를 띄웁니다.
- 휴대폰에서 열리지 않으면 Windows 방화벽이 8088 포트를 막고 있을 수 있습니다.
- **IP 차단 확인에는 쓸 수 없습니다.** Windows Docker Desktop은 밖에서 들어온 접속도 도커 게이트웨이 주소(예: `172.21.0.1`)로 바꿔 넘깁니다. 그래서 휴대폰과 이 PC가 같은 IP로 보이고, 한쪽에서 5번 틀리면 모두 함께 막힙니다(2026-10-22 확인). 운영 서버(리눅스)에서는 PC마다 실제 IP가 보입니다.

## 계정

**새 DB 는 기본으로 빈 DB 입니다(2026-11-24).** `-Reset`(또는 처음 실행)으로 만들면 서버 첫 설치와 같습니다: 관리 계정은 `admin` / `admin1234!` 하나이고, 첫 로그인에서 아이디·비밀번호를 바꾼 뒤 부서·직급을 화면에서 만들고 사용자 엑셀로 직원을 올립니다. 올린 직원은 각자 메일(mailpit)로 받은 임시 비밀번호로 들어갑니다. 아래 테스트 계정 표와 `qwer1234`는 `-Seed`로 테스트 데이터를 넣었을 때만 맞습니다. 테스트 데이터는 `-Seed`를 줄 때, 그리고 첫 로그인 전인 빈 DB 일 때만 들어갑니다(그냥 `setup.ps1` 을 다시 실행해도 데이터는 바뀌지 않습니다).

`-Seed` 로 넣은 모든 테스트 계정(관리 계정 `sysop` 포함)의 비밀번호는 `qwer1234`입니다.
- 새 비밀번호 규칙(2종류만 섞으면 10자 이상)에는 맞지 않습니다. 테스트 데이터를 넣을 때 DB에 직접 넣어서 로그인은 됩니다.
- 그래서 화면에서 비밀번호를 `qwer1234`로 바꾸려고 하면 거부됩니다.
- **관리 계정 아이디는 `admin`이 아니라 `sysop`입니다.** 새 아이디에 `admin`이 들어가면 거절되므로(2026-11-23) 예전의 `sysadmin`도 쓸 수 없습니다. 2026-11-23 전에 데이터를 넣은 testenv 는 `-Reset` 하기 전까지 그대로 `sysadmin`입니다. 처음 관리 계정(`admin` / `admin1234!`)은 첫 로그인 때 아이디와 비밀번호를 함께 바꿔야 합니다. 테스트 데이터를 넣을 때 `seed.ps1`이 이 변경을 API로 먼저 해서(`admin` → `sysop`, 잠깐 `Testenv-1234!`) 그 뒤 비밀번호만 DB에서 `qwer1234`로 맞춥니다.
- `-Reset` 만 하면(빈 DB) 관리 계정은 `admin`, 직원·부서(최상위 "전체" 말고)·직급·휴가 신청은 하나도 없습니다. `-Reset -Seed` 는 테스트 데이터를 넣으면서 관리 계정을 `sysop` 으로 바꿔 둡니다.
- `-Reset`은 백업 폴더(`backups` 볼륨)도 지웁니다. 지금 데이터로 돌아오려면 그 전에 시스템 관리 › 백업에서 백업을 만들고 "내려받기"로 PC에 받아 두세요. 새 DB에서 다시 쓰려면 `docker cp <받은 파일> annual-leave-test-backend-1:/backups/`로 넣은 뒤 백업 목록에서 복원합니다(같은 `master_key`라 풀립니다). 처음 관리 계정을 바꾸기 전 상태에서 만든 백업은 복원이 거절됩니다.

| 아이디 | 이름 | 권한 | 부서 | 입사일 |
|---|---|---|---|---|
| `sysop` | 시스템관리자 | 시스템 관리자 | 전체 | 데이터를 넣은 날 |
| `hr@example.com` | 김인사 | 인사 관리자 + 팀장(경영지원팀) | 경영지원팀 | 2019-03-04 |
| `finance.staff@example.com` | 박재무 | 사원 | 경영지원팀 | 2023-06-12 |
| `dev.lead@example.com` | 이개발 | 팀장 | 개발팀 | 2016-01-04 (장기 근속) |
| `platform.lead@example.com` | 최플랫폼 | 팀장 | 개발팀 › 플랫폼파트 | 2021-07-05 |
| `platform.staff@example.com` | 정백엔드 | 사원 | 플랫폼파트 | 2024-05-13 |
| `platform.new@example.com` | 한신입 | 사원 | 플랫폼파트 | 데이터를 넣은 날의 3개월 전 (1년 미만) |
| `service.lead@example.com` | 강서비스 | 팀장 | 개발팀 › 서비스파트 | 2022-02-14 |
| `service.staff@example.com` | 윤프론트 | 사원 | 서비스파트 | 2025-01-06 |
| `design.lead@example.com` | 오디자인 | 팀장 | 디자인팀 | 2020-09-01 |
| `design.staff@example.com` | 문디자인 | 사원 | 디자인팀 | 2024-10-07 |
| `sales.lead@example.com` | 송영업 | 팀장 | 영업팀 | 2022-11-21 |
| `sales.staff@example.com` | 배영업 | 사원 | 영업팀 | 2025-08-04 |

**처음 상태**
- 휴가 신청이 몇 건 들어 있습니다(신청한 날로부터 1~2주 뒤 날짜).
  - 결재 대기 3건
  - 승인 1건
  - 승인 뒤 취소 요청 1건
- 직원은 앱의 API로 만들었습니다. 그래서 연차는 앱이 실제로 계산한 값입니다.
- 직급 목록(인사팀장·재무 담당·개발팀장·파트장·엔지니어 등)도 API로 만들어 계정마다 하나씩 부여했습니다.
- 팀장 계정은 표의 부서를 맡고 있습니다. `hr@example.com`은 인사 관리자 권한과 경영지원팀 팀장 권한을 함께 가집니다.
- 비밀번호만 DB에 직접 넣었습니다. 그래서 테스트 계정은 첫 로그인 때 비밀번호를 바꾸라고 하지 않습니다.
- 계정 생성 안내 메일(임시 비밀번호)은 받은 메일 화면에 그대로 남아 있습니다.

**새 계정 흐름 테스트:** 사용자 관리에서 직원을 새로 만들면 임시 비밀번호가 받은 메일 화면에 옵니다. 그 비밀번호로 로그인하면 비밀번호 변경을 강제합니다.

## 알아 둘 점
- **공휴일 동기화:** 개발용 `backend/application-secret.yml`에 공휴일 API 키가 있으면 같은 키를 씁니다(`testenv/secrets/holiday_api_key`가 없을 때 한 번만 복사). 키가 없으면 운영 폐쇄망과 같이 올해 고정 양력 공휴일 8일 중 빠진 날짜를 채우고, 자동화 탭에는 성공으로 남습니다(설·추석 등 음력 공휴일과 대체공휴일은 들어가지 않음). 8일이 모두 있으면 00:10 작업은 "건너뜀"으로 남습니다.
- **비밀 값:** DB 비밀번호 등 비밀 값은 `testenv/secrets/`에 자동으로 만들어집니다. 이 폴더는 git에서 빠집니다.
- **마스터 키:** `testenv/secrets/master_key`(16진수 64자리)가 개인정보 칸과 설정값(ENC)을 모두 엽니다. 처음 한 번 자동으로 만들어지고, 예전 `testenv/secrets/data_key`가 있으면 같은 값을 복사해 만듭니다(2026-11-12 이름 변경). `data_key`는 그대로 남겨 두고 지우지 마세요. `-Reset`도 두 파일을 지우지 않습니다. 지우거나 바꾸면 이 DB의 이름·이메일 등을 풀 수 없어 앱이 오류를 냅니다. 그때는 `-Reset`으로 DB를 새로 만드세요. 다른 환경(개발 PC·운영)의 백업은 키가 달라, 복원하려 하면 DB 를 건드리기 전 확인에서 "다른 서버(다른 마스터 키)에서 만든 백업"으로 거절됩니다.
- **설정값 암호화(ENC):** 운영처럼 백엔드는 DB 이름·사용자·비밀번호, 메일 발신 주소, 공휴일 키를 `ENC(…)` 암호문으로 받습니다. `setup.ps1`이 실행할 때마다 백엔드 이미지 안의 도구로 `testenv/secrets/enc/`(`config.env`, `db_password`, `holiday_api_key`)를 다시 만듭니다. postgres와 DB 프로그램은 평문 `testenv/secrets/db_password`를 그대로 씁니다.
- **jar 복사본:** 빌드한 jar는 `testenv/build/app.jar`로 복사됩니다. 배포용 `backend/app.jar`는 건드리지 않습니다.
- **취약점 점검 전 백업:** 시스템 관리 › 백업에서 백업을 받아 두세요. 점검으로 데이터가 어질러지면 그 백업으로 복원하거나 `-Reset`으로 처음부터 다시 만듭니다.
- **실제 직원 데이터 금지:** 실제 직원 데이터는 넣지 마세요.
