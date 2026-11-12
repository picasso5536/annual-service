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
   - 값 줄 끝에 설명을 붙이지 않는다: `setup.sh` 의 `env_get` 은 `=` 뒤 전체를 값으로 읽고 docker compose 는 `#` 뒤를 떼어 읽어, 둘이 어긋날 수 있다.
   - **줄 끝 CR (재점검 E1, 사용자 결정):** `.env` 를 Windows 에서 고쳐 올리면 줄 끝이 CRLF 라 DB 이름이 `annual_leave\r` 로 만들어지거나 검사에서 멈출 수 있었다. `env_get` 이 모든 값의 줄 끝 CR 을 지우고(따옴표 벗기기도 그 뒤에 해서 `"leave"\r` 도 `leave`), `install.sh` 는 `.env` 를 `tr -d '\r'` 로 걸러 LF 로만 쓴다. 옛 이름 `data_key` 호환과 E2(두 키가 다르면 멈추기)는 그대로·하지 않음(사용자 결정).
4. **패키지(`scripts/package-deploy.ps1`)** 는 `install.sh`·`setup.sh`·`install-common.sh` 를 LF 로 넣고(하나라도 없으면 멈춤), 넣은 `.sh` 에 CR 이 남아 있으면 패키지를 만들지 않고 멈춘다. `.env.prod.example` 은 넣지 않는다. `.env.prod.example` 파일 자체는 커밋 금지 파일이라 고치지도 지우지도 않았다.

## 확인한 것 (리눅스 VM·Docker 없이)
- 세 파일 `bash -n` 통과(Git Bash). shellcheck 는 이 PC 에 없어 손으로 검토.
- Git Bash 에서 `id`·`docker`·`chown` 등을 가짜 함수로 바꿔 흐름을 돌림: `.env` 없을 때 `setup.sh` 가 멈춤, `install.sh` 첫 실행이 시크릿·백업 폴더·`.env` 를 만들고 안내, 두 번째 실행은 `.env` 를 덮어쓰지 않음, 압축본만 있는 폴더에서 `install.sh` 가 풀고 이어감, `setup.sh` 를 다른 폴더에서 실행해도 패키지 폴더로 옮겨 돔, `data_key` 만 있으면 `setup.sh` 가 같은 값으로 `master_key` 를 만듦.
- 만든 `.env` 를 `env_get` 으로 읽어 15개 변수 값이 맞는지 확인. 가짜 jar 로 `package-deploy.ps1` 을 돌려 패키지에 세 스크립트가 LF 로 들어가고 `.env.prod.example` 이 없음을 확인.
- 실제 Docker 설치·이미지 만들기·DB 만들기·기동은 돌려 보지 않았다(다음 testenv·VM 설치 때 확인).

## 남은 것
- ❓ `SESSION_TIMEOUT` 은 `docker-compose.prod.yml` 이 백엔드에 넘기지 않아 `.env` 에 적어도 쓰이지 않는다. 그래서 `.env` 틀에 넣지 않았다. 운영에서 바꿀 수 있게 compose 에 넘길지.
- ❓ `.env` 틀에 `LICENSE_KEY` 등이 비어 있어도 `setup.sh` 는 그대로 진행한다(예전과 같음). 비어 있으면 경고할지.
