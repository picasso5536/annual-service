# 운영 설치 스크립트를 두 단계로 나누기 (2026-11-12)

## 배경
- 예전 `install.sh` 는 **두 번** 실행해야 했다. 첫 실행은 `.env.prod.example` 을 `.env` 로 복사하고 끝나고, `.env` 를 고친 뒤 다시 실행해야 DB 만들기·암호화·기동이 이어졌다.
- 같은 명령을 두 번 치는 것이 헷갈린다는 사용자 의견(2026-11-12). 또 `.env.prod.example` 은 커밋 금지 파일이라 메인 폴더에만 있어, 다른 작업 폴더에서는 패키지를 만들 수 없었고 내용(설정값 암호화 안내)도 고칠 수 없었다([설정값 암호화 결정](2026-11-12-config-encryption.md) ❓).

## 정한 것 (사용자 결정)
1. **스크립트 두 개, 역할이 다르다.** 둘 다 배포 패키지(`annual-leave/`)에 들어 있다.
   | 스크립트 | 언제 | 하는 일 |
   |---|---|---|
   | `install.sh` (1단계) | 새 서버에서 처음 한 번 | root 확보(sudo 재실행) → OS 선택 → Docker 설치·docker 그룹 → 패키지 압축 해제(`-f`, 자동 탐색) → 마스터 키·시크릿 파일 준비 → 백업 폴더 준비 → `.env` 만들기 → "`.env` 를 고친 뒤 `sudo bash setup.sh`" 안내 |
   | `setup.sh` (2단계) | `.env` 를 고친 뒤, **새 버전으로 올릴 때마다** | `.env`·`secrets/`·Docker 확인(없으면 "먼저 install.sh 를 실행하세요") → 시크릿 다시 맞춤(예전 `data_key` 옮기기 포함) → 백업 폴더 다시 준비(L18) → 백엔드 이미지(오프라인은 확인만) → DB 처음 만들기(볼륨 없을 때만) → 평문 → ENC 변환(물음) → 빈 메일·공휴일 값 넣기(물음) → 기동(물음) |
   - 하위 명령 `encrypt-config`·`decrypt-config 이름`·`init-db` 는 `setup.sh` 로 옮겼다(`--offline` 도 그대로). `install.sh` 에 주면 "setup.sh 로 옮겼습니다"라고 알리고 멈춘다.
   - `install.sh --offline` 은 끝에 안내하는 명령에 `--offline` 을 붙여 줄 뿐이다(이미지 관련 일은 `setup.sh` 가 한다).
   - 각 단계의 동작(검사·메시지·순서)은 나누기 전과 같다. 나누기만 했고 다시 쓰지 않았다.
2. **공용 함수는 `install-common.sh`.** 출력·root 확보·시크릿·`.env` 읽고 쓰기·암호화 도구·마스터 키·백업 폴더 함수를 두 스크립트가 불러 쓴다. 사용자가 실행하는 것은 `install.sh`·`setup.sh` 둘뿐이다.
   - `install.sh` 는 압축을 풀기 전(공용 파일이 아직 없을 수 있음)에도 돌아야 하므로 출력 함수 5개와 root 확보를 따로 갖고, 패키지 폴더로 옮긴 뒤 `./install-common.sh` 를 불러온다.
   - `setup.sh` 는 자기 파일 위치(`BASH_SOURCE`)로 공용 파일을 찾고, root 로 다시 실행한 뒤 그 폴더로 옮겨 돈다. 그래서 어느 폴더에서 실행해도 이미지·볼륨 이름(폴더 이름 `annual-leave` 에서 나옴)이 같다.
3. **`.env` 는 `install.sh` 가 직접 만든다.** 스크립트 안의 틀(heredoc)로 쓰고, `.env.prod.example` 은 쓰지 않는다. 이미 있으면 덮어쓰지 않는다. 권한은 644·root 소유(예전 `cp` 와 같음, docker 그룹 사용자가 sudo 없이 compose 를 돌릴 때 읽어야 함).
   - 변수: `SITE_ADDRESS`·`APP_ORIGIN`·`SESSION_COOKIE_SECURE`(모드 A/B), `POSTGRES_DB`·`POSTGRES_USER`(첫 DB 전에만 바꿈, 그 뒤 ENC), `LICENSE_KEY`·`LICENSE_HOST`(빈 값), `MAIL_HOST`·`MAIL_PORT`·`MAIL_AUTH`·`MAIL_STARTTLS`·`MAIL_STARTTLS_REQUIRED`, `MAIL_USERNAME`·`MAIL_FROM`(비워 둠, `setup.sh` 가 ENC 로 넣음), `BACKUP_DIR`(비우면 설치 폴더 안 `backups/`, [백업 폴더 결정](2026-11-12-backup-dir-in-install-folder.md)).
   - 줄마다 한국어 설명(무엇인지·기본값·모드 A/B·바꿀 수 있는 때). 실제 값·비밀번호·키·처음 관리자 비밀번호는 넣지 않는다(도메인은 `leave.example.com` 자리표시).
   - 틀의 값 줄 끝에는 설명을 붙이지 않는다(가장 단순한 `KEY=값` 모양).
   - **`.env` 읽기를 compose 와 맞춤 (재점검 N7):** `env_get` 은 compose-go dotenv 규칙대로 읽는다. 키 앞 공백·`export `·`=` 앞뒤 공백 허용, 같은 키는 마지막 줄, 따옴표 없는 값은 앞뒤 공백(CR 포함)을 지우고 ` #` 부터 주석, `"…"`·`'…'` 는 닫는 따옴표까지. `\` 이스케이프·`$변수` 풀기는 따라 하지 않는다(스크립트가 읽는 값은 ENC·이름·경로라 쓰지 않음). `env_set` 은 같은 키의 모든 모양 줄을 한 줄 `KEY=값` 으로 바꿔 옛 평문 줄이 남지 않게 한다. `BACKUP_DIR` 은 공백·`#`·`$`·따옴표·`\`·`:` 가 있으면 멈춘다(`:` 는 볼륨 줄을 깸).
   - **줄 끝 CR (재점검 E1, 사용자 결정):** `.env` 를 Windows 에서 고쳐 올리면 줄 끝이 CRLF 라 DB 이름이 `annual_leave\r` 로 만들어지거나 검사에서 멈출 수 있었다. `env_get` 이 모든 값의 줄 끝 CR 을 지우고(따옴표 벗기기도 그 뒤에 해서 `"leave"\r` 도 `leave`), `install.sh` 는 `.env` 를 `tr -d '\r'` 로 걸러 LF 로만 쓴다. 옛 이름 `data_key` 호환과 E2(두 키가 다르면 멈추기)는 그대로·하지 않음(사용자 결정).
4. **패키지(`scripts/package-deploy.ps1`)** 는 `install.sh`·`setup.sh`·`install-common.sh` 를 LF 로 넣고(하나라도 없으면 멈춤), 넣은 `.sh` 에 CR 이 남아 있으면 패키지를 만들지 않고 멈춘다. `.env.prod.example` 은 넣지 않는다. `.env.prod.example` 파일 자체는 커밋 금지 파일이라 고치지도 지우지도 않았다.
5. **`setup.sh` 보강 (사용자 결정, 같은 날)**
   - **라이선스 경고:** `LICENSE_KEY`·`LICENSE_HOST` 가 비어 있으면 "라이선스 키가 없으면 앱은 켜지지만 로그인을 포함한 모든 기능이 막힙니다(LicenseEnforcementFilter)"를 보이고 `[y/N]` 로 묻는다. 엔터만 누르면 멈춘다. 켜기 전 흐름에서만 묻고 하위 명령에서는 묻지 않는다.
   - **E3:** 암호화 도구 `docker run` 에 `--log-driver none`(평문 입력·출력이 journald·syslog 에 남지 않게, 출력은 attach 로 받음). 임시 postgres(`leave-postgres-init`)는 정상이면 평문을 찍지 않지만 오류 줄에 DB 이름·사용자가 나올 수 있어, 덧붙인 compose 파일로 로그 드라이버를 json-file 로 둔다(컨테이너와 함께 지워지고, 실패 때 `docker logs` 로 원인을 볼 수 있음. `none` 이면 그게 안 됨).
   - **E4:** `init_db` 는 세 값의 암호문을 DB 를 만들기 **전에** `.env`·`secrets/db_password` 에 적는다(이미 ENC 면 그 값 그대로). 볼륨이 있으면 `docker compose run --entrypoint sh postgres` 로 안을 보고 `PG_VERSION` 있음 = 건너뜀, 빈 볼륨 = 그 볼륨에 만듦, 그 밖 = 반쯤 만들어짐 → 지우는 방법을 안내하고 멈춤(자동으로 지우지 않음). 한계: initdb 뒤 DB·사용자를 만드는 중에 끊긴 볼륨은 `PG_VERSION` 이 있어 "초기화됨"으로 보인다.
   - **E6:** `encrypt-config`(빈 값 넣기 포함)의 입력은 `IFS= read -r` 로 앞뒤 공백까지 그대로 받고, 안내에 "입력한 앞뒤 공백도 그대로 저장됩니다"를 보인다. 엔터만 누르면 그대로 두는 동작은 같다.

## 확인한 것 (리눅스 VM·Docker 없이)
- 세 파일 `bash -n` 통과(Git Bash). shellcheck 는 이 PC 에 없어 손으로 검토.
- Git Bash 에서 `id`·`docker`·`chown` 등을 가짜 함수로 바꿔 흐름을 돌림: `.env` 없을 때 `setup.sh` 가 멈춤, `install.sh` 첫 실행이 시크릿·백업 폴더·`.env` 를 만들고 안내, 두 번째 실행은 `.env` 를 덮어쓰지 않음, 압축본만 있는 폴더에서 `install.sh` 가 풀고 이어감, `setup.sh` 를 다른 폴더에서 실행해도 패키지 폴더로 옮겨 돔, `data_key` 만 있으면 `setup.sh` 가 같은 값으로 `master_key` 를 만듦.
- 만든 `.env` 를 `env_get` 으로 읽어 15개 변수 값이 맞는지 확인. 가짜 jar 로 `package-deploy.ps1` 을 돌려 패키지에 세 스크립트가 LF 로 들어가고 `.env.prod.example` 이 없음을 확인.
- 실제 Docker 설치·이미지 만들기·DB 만들기·기동은 돌려 보지 않았다(다음 testenv·VM 설치 때 확인).
- 가짜 함수로 확인한 것(추가): `.env` 읽기 10가지 모양(공백·` #` 주석·`값#글자`·따옴표·`export`·중복 키·CRLF), CR·주석이 붙은 `BACKUP_DIR` 이 compose 와 같은 값으로 읽힘, 공백·`#`·`$`·`:`·따옴표 든 `BACKUP_DIR` 은 멈춤, 라이선스 빈 값에 엔터만 = 멈춤·`y` = 계속·하위 명령은 안 물음, `init-db` 볼륨 상태 4가지(초기화됨·빈 볼륨·반쯤·확인 실패), 다시 실행해도 같은 `db_password`, 앞뒤 공백 그대로 암호화.

## 추가: 테스트 서버 설치에서 나온 보강 (2026-11-12)
사용자가 폐쇄망 순서로 테스트 서버에 설치하다 세 곳에서 헷갈렸다. PC 명령과 서버 명령이 섞여 있었고(PC 의 이미지 만들기가 서버 Docker 설치보다 앞에 있음), 서버에 Docker 가 이미 있었고, 예전에 다른 폴더에 설치한 연차관리(`leave-web`·`leave-backend`·`leave-postgres`, 볼륨 `annual-leave_pgdata`)가 남아 있어 `install.sh` 가 "DB 는 있는데 마스터 키가 없습니다"로 멈췄다.
- **마스터 키 검사:** 예전에는 DB 볼륨이 **있기만 하면** 멈췄다. 이제 볼륨 안을 읽기 전용으로 보고(`pgdata_state`, `setup.sh` 의 `init_db` 와 같은 `PG_VERSION` 검사) 초기화된 DB 가 있을 때만 멈춘다. 빈 볼륨·반쯤 만들어진 볼륨은 새 키를 만들고, 확인하지 못하면(이미지 없음 등) 확인 방법을 보이고 멈춘다. 멈출 때 메시지에 "예전 설치가 남은 경우"와 `docker ps -a`, `DEPLOY.md` 4-3 을 함께 보인다.
  - `pgdata_state` 는 `install-common.sh` 로 옮기고 `docker compose run` 대신 `docker run --rm --network none -v <볼륨>:…:ro <postgres 이미지>` 로 돈다. `install.sh` 첫 실행 때는 `.env`·비밀 파일이 없어 compose 가 설정을 읽지 못할 수 있기 때문이다. 이미지 이름은 compose 파일의 postgres `image` 줄에서 읽는다.
- **예전 컨테이너 경고:** `install.sh`·`setup.sh` 는 `leave-web`·`leave-backend`·`leave-postgres` 가 있고 그 compose `working_dir` 표시가 지금 설치 폴더(`pwd`, `pwd -P`)와 다르면(표시가 없어도) 경고한다. 자동으로 지우지 않는다(같은 서버의 다른 컨테이너를 건드리지 않게).
- **compose 플러그인:** Docker 가 먼저 깔린 서버에서 compose 플러그인만 없으면 `install.sh` 가 무엇을 설치할지 알리고 멈춘다(예전에는 "Docker 설치 검증 실패").
- **문서:** `DEPLOY.md` 4-0(PC 에서 미리 만들 것)·4-1(폐쇄망, [인터넷 PC]/[서버] 표시, Docker 설치 파일 받는 폴더)·4-2(Docker 가 이미 있음)·4-3(예전 설치 정리, 공유 서버 금지 명령)·4-4(압축 풀 위치, root 의 `~` = `/root`)·4-5(서버 IP 접속)·12-1(폐쇄망 새 버전, `:old` 이름표로 되돌리기). 개발자 문서 3장도 같게 고쳤다.
- 확인: 세 스크립트 `bash -n`, 가짜 `docker` 함수로 볼륨 없음·초기화됨·빈 볼륨·반쯤·확인 실패 다섯 경우와 예전 컨테이너 네 경우(없음·같은 폴더·다른 폴더·표시 없음)를 돌림. 실제 서버·Docker 로는 돌려 보지 않았다.

## 남은 것
- ✅ (2026-11-12 사용자 결정: 운영은 10분 고정, compose 로 넘기지 않음) `SESSION_TIMEOUT` 은 `docker-compose.prod.yml` 이 백엔드에 넘기지 않아 `.env` 에 적어도 쓰이지 않는다. 그래서 `.env` 틀에 넣지 않았다. 운영에서 바꿀 수 있게 compose 에 넘길지.
  - **2026-11-16 바뀜(사용자 결정):** compose 가 `SESSION_TIMEOUT` 을 넘긴다(없으면 `10m`). `.env` 틀에 `SESSION_TIMEOUT=10m` 을 넣고, 값은 `10m`·`1h` 처럼 숫자 + `m`·`h` 만 받는다(단위 없는 숫자는 초로 읽히므로 `setup.sh` 가 멈추고 앱도 켜지지 않음, `SessionTimeoutSettingCheck`·`check_session_timeout`). 브랜치 `fix/ch14-ops`.
- ✅ (해결) `LICENSE_KEY` 등이 비어 있을 때 경고: 위 5. 라이선스 경고.
