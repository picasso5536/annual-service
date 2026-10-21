# 테스트 환경

기능 테스트와 취약점 점검을 위한 환경입니다. 운영과 같은 구성으로 돌립니다.
- 배포용 jar, `prod` 설정, 앞단 Caddy(HTTPS)를 그대로 씁니다.
- 개발 환경과는 완전히 따로 돌아갑니다. 개발 DB(5432), API(8080), Vite(5173)를 건드리지 않습니다.
- **메일은 밖으로 나가지 않습니다.** 앱이 보내는 메일은 모두 가짜 메일 서버(mailpit)에 모입니다.

| 무엇 | 주소 |
|---|---|
| 앱 | https://localhost:8443 |
| 받은 메일 | http://localhost:8025 |

- 두 주소 모두 이 PC에서만 열립니다.
- 앱은 자체 인증서를 씁니다. 처음 접속하면 브라우저가 경고를 띄우는데, "고급 → 계속"을 누르면 됩니다.

## 명령

저장소 맨 위 폴더에서 PowerShell로 실행합니다. Docker가 켜져 있어야 합니다.

```powershell
.\testenv\setup.ps1              # 지금 코드로 jar 를 빌드하고 띄운다(데이터는 그대로)
.\testenv\setup.ps1 -SkipBuild   # 빌드 없이 지난번 jar 로 띄운다
.\testenv\setup.ps1 -Reset       # DB·백업·메일을 모두 지우고 처음부터(테스트 데이터 다시 넣음)
docker compose -f testenv\docker-compose.yml stop      # 잠시 멈춤(데이터 유지)
docker compose -f testenv\docker-compose.yml down -v   # 완전히 지움
docker compose -f testenv\docker-compose.yml logs -f backend   # 서버 로그
```

- 코드를 고친 뒤 `setup.ps1`을 다시 실행하면 새 jar로 바뀝니다.
- 처음 실행할 때는 이미지를 받고 빌드하느라 몇 분 걸립니다.

## 계정

모든 테스트 계정의 비밀번호는 `qatest1234!`입니다.

| 아이디 | 이름 | 권한 | 부서 | 입사일 |
|---|---|---|---|---|
| `admin` | 시스템관리자 | 시스템 관리자 | | |
| `hr@example.com` | 김인사 | 인사 관리자 | 경영지원팀 | 2019-03-04 |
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
- 비밀번호만 DB에 직접 넣었습니다. 그래서 테스트 계정은 첫 로그인 때 비밀번호를 바꾸라고 하지 않습니다.
- 계정 생성 안내 메일(임시 비밀번호)은 받은 메일 화면에 그대로 남아 있습니다.

**새 계정 흐름 테스트:** 사용자 관리에서 직원을 새로 만들면 임시 비밀번호가 받은 메일 화면에 옵니다. 그 비밀번호로 로그인하면 비밀번호 변경을 강제합니다.

## 알아 둘 점
- **공휴일 동기화:** 개발용 `backend/application-secret.yml`에 공휴일 API 키가 있으면 같은 키를 씁니다. 키가 없으면 동기화만 실패합니다.
- **비밀 값:** DB 비밀번호 등 비밀 값은 `testenv/secrets/`에 자동으로 만들어집니다. 이 폴더는 git에서 빠집니다.
- **jar 복사본:** 빌드한 jar는 `testenv/build/app.jar`로 복사됩니다. 배포용 `backend/app.jar`는 건드리지 않습니다.
- **취약점 점검 전 백업:** 시스템 설정 › 백업에서 백업을 받아 두세요. 점검으로 데이터가 어질러지면 그 백업으로 복원하거나 `-Reset`으로 처음부터 다시 만듭니다.
- **실제 직원 데이터 금지:** 실제 직원 데이터는 넣지 마세요.
