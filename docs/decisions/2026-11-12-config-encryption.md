# 운영 설정값 암호화(ENC) · 마스터 키 이름 변경 (2026-11-12)

## 배경
선임 요구(2026-11-11): "공공데이터포털 키, 메일(MAIL_USERNAME, MAIL_FROM), DB 관련 설정은 암·복호화 대상이어야 한다."
그 전에는 `secrets/` 파일 4개와 `.env` 의 DB 이름·사용자·메일 계정이 모두 평문이었다.

## 정한 것
1. **열쇠 하나.** 마스터 키 하나가 DB 개인정보 칸과 운영 설정값을 모두 연다. 평문 파일로 남는 것은 마스터 키 하나다.
   - 읽는 곳은 설정 `app.crypto.key` 하나(`common/crypto/MasterKey.read`). 사내 키 관리(sdpKeyStore)로 바꿀 때 여기만 고친다.
2. **이름 변경:** secret 파일·compose secret `data_key` → `master_key`, 환경변수 `DATA_KEY` → `MASTER_KEY`. 속성 `app.crypto.key` 는 그대로.
   - 읽는 순서(application.yml): `master_key`(파일) → `MASTER_KEY` → `data_key` → `DATA_KEY`.
   - `install.sh`·`testenv/setup.ps1` 은 `data_key` 만 있으면 **같은 값으로** `master_key` 를 만든다. `data_key` 는 바꾸지도 지우지도 않는다.
3. **설정용 키는 따로 뽑는다.** 같은 마스터 키에서 HMAC-SHA256 라벨 `annual-leave/config-encryption/v1` 로 뽑는다.
   기존 라벨(`annual-leave/field-encryption/v1`, `annual-leave/blind-index/v1`)은 그대로다. 그래서 설정 키로 DB 칸을, 칸 키로 설정을 풀 수 없다.
4. **모양:** `ENC(v1:Base64)`. 안쪽은 개인정보 칸과 같은 AES-256-GCM 형식(nonce 12바이트 + 암호문 + 태그), `v1:` 은 키 버전.
   - 앱이 켜질 때 `ConfigDecryptingEnvironmentPostProcessor`(META-INF/spring.factories, Boot 4.1 의 `org.springframework.boot.EnvironmentPostProcessor`)가
     모든 설정 출처(환경변수, configtree secret 파일, yml, 명령 인자)에서 `ENC(` 로 시작하는 값을 풀어, 푼 값을 담은 출처를 원래 출처 **바로 앞**에 끼운다.
     우선순위는 그대로이고 `${DB_NAME}` 같은 자리표시자도 푼 값으로 이어진다.
   - `ENC(` 로 시작하지 않는 값은 평문 그대로 쓴다(로컬 `application-secret.yml`, 예전 `.env`).
   - `ENC(` 가 있는데 키가 없거나 안 풀리면(다른 키, 잘린 값, 바뀐 값) 앱이 켜지지 않는다. 오류에는 설정 이름과 출처만 넣고 값은 넣지 않는다.
5. **대상:** 공휴일 API 키, `MAIL_USERNAME`, `MAIL_FROM`, 메일 비밀번호, DB 이름, DB 사용자, DB 비밀번호. DB 주소(호스트 `postgres`, 포트)는 평문.
   - compose 는 백엔드에 `DB_NAME`·`DB_USERNAME` 을 따로 넘기고, `application-prod.yml` 이
     `jdbc:postgresql://${DB_HOST:postgres}:${DB_PORT:5432}/${DB_NAME}` 로 만든다(`DB_URL` 이 있으면 그것을 씀).
   - `BackupService` 는 `spring.datasource.*` 를 `@Value` 로 읽으므로 푼 값을 받는다(같은 환경 자리표시자 해석).
6. **postgres 컨테이너는 암호문을 못 푼다.** 공식 이미지의 `docker-entrypoint.sh` 는 `POSTGRES_USER`·`POSTGRES_DB`·`POSTGRES_PASSWORD(_FILE)` 를
   데이터 폴더에 `PG_VERSION` 이 없을 때(처음 한 번)만 쓴다(근거: docker-library/postgres `16/alpine3.24/docker-entrypoint.sh` 의
   `docker_setup_env`·`_main`, 2026-11-12 확인).
   - 그래서 compose 의 postgres 에는 이 값들을 **아예 넘기지 않는다**. 볼륨이 빈 채로 켜지면 진입 스크립트가
     "superuser password is not specified" 로 멈추고(`docker_verify_minimum_env`, 데이터 폴더를 만들기 전), 암호문으로 DB 를 만드는 일이 없다.
   - 처음 만들기는 `install.sh`(`init_db`)가 한다: 평문 DB 이름·사용자·무작위 비밀번호를 `secrets/.init.*/`(root 만, 600) 임시 파일로
     `POSTGRES_*_FILE` 에 넘겨 한 번 초기화하고, 끝나면 `.env`(`POSTGRES_DB`·`POSTGRES_USER`)와 `secrets/db_password` 에 ENC 만 남기고 임시 파일을 지운다.
     암호문은 DB 를 만들기 **전에** 먼저 만들어 둔다(만든 뒤 암호화가 실패해 비밀번호를 잃지 않게).
   - 볼륨을 다시 만들 때(`install.sh init-db`)는 지금 `.env`·`secrets` 의 값을 풀어 같은 이름·사용자·비밀번호로 만든다.
   - healthcheck 는 `pg_isready -q -h "$(hostname)" -p 5432`(사용자 이름 없음, 컨테이너 자기 주소 TCP).
     `pg_isready` 는 서버가 비밀번호를 요구하면 "켜짐"으로 본다(libpq `internal_ping` 의 `auth_req_received`), 서버는 비밀번호 전에 끊긴 접속을 로그에 남기지 않는다
     (`auth.c` `auth_failed` 의 `STATUS_EOF`). 소켓·127.0.0.1 은 initdb 기본값이 trust 라 없는 사용자 이름이면 10초마다 FATAL 로그가 쌓인다.
     임시 서버(소켓 전용)일 때는 TCP 가 닫혀 있어, 처음 만들기가 끝난 뒤에만 healthy 가 된다.
7. **암호화 도구는 앱 jar 안**(`common/crypto/ConfigCipherTool`, Spring 없이 JDK·crypto 클래스만).
   - `java -Dloader.main=com.company.leave.common.crypto.ConfigCipherTool -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher encrypt|decrypt [--key-file 경로]`
     (Boot 4.1.1 런처 이름은 spring-boot-loader 에서 확인, 실제 bootJar 로 왕복 확인).
   - 평문은 표준 입력으로만 받는다. 키는 `--key-file` 또는 `MASTER_KEY`. 맨 앞 BOM·끝 줄바꿈 하나는 지운다(PowerShell 5.1 이 BOM 을 붙임).
   - 서버에는 자바가 없어 `install.sh` 는 백엔드 이미지로 돌린다: `docker run --rm -i --network none --entrypoint java -v secrets/master_key:...:ro,z annual-leave-backend ...`.
     폐쇄망은 `--offline`(docker load 한 이미지 사용).
8. **install.sh 흐름:** 평문을 입력하면 도구가 ENC 로 바꿔 넣는다.
   - 기본 실행: 마스터 키 준비 → `.env` 없으면 만들고 끝 → 이미지 → DB 처음 만들기 → 평문으로 남은 값 ENC 변환(물음) → 빈 메일·공휴일 값 넣기(물음) → 기동(물음).
   - 하위 명령: `encrypt-config`(4개 값 입력), `decrypt-config 이름`(화면에 평문), `init-db`(볼륨 다시 만들기).
   - 마스터 키가 없는데 DB 볼륨이 있으면 새 키를 만들지 않고 멈춘다(새 키로는 저장된 개인정보를 못 푼다).
   - `.env.prod.example` 은 커밋하지 않는 파일이라 고치지 않았다(아래 열린 항목, 같은 날 해결).
   - **같은 날 나눔(2026-11-12, [설치 스크립트 나누기](2026-11-12-install-split.md)):** 위 흐름은 두 스크립트로 나뉘었다.
     `install.sh`(1단계) = 마스터 키 준비 → 백업 폴더 → `.env` 만들기(스크립트 안 틀). `setup.sh`(2단계) = 이미지 → DB 처음 만들기 →
     ENC 변환 → 빈 값 넣기 → 기동, 그리고 하위 명령 `encrypt-config`·`decrypt-config`·`init-db`. 이 문서의 "install.sh 가 DB 를 만든다"·
     "`install.sh init-db`" 등은 이제 `setup.sh` 다. 각 단계의 동작은 바뀌지 않았다.
9. **testenv** 도 같은 길: `testenv/secrets/master_key`(예전 `data_key` 복사), `setup.ps1` 이 백엔드 이미지의 도구로
   `testenv/secrets/enc/`(DB 이름·사용자·발신 주소 `config.env`, DB 비밀번호, 공휴일 키)를 만들어 백엔드에만 넘긴다. postgres 와 DB 프로그램은 평문 `db_password` 를 그대로 쓴다.

## 하지 않은 것
- 키 교체(다른 키로 다시 암호화, A-3)는 이번 범위가 아니다. `ENC(` 안의 `v1:` 로 나중에 옛 값을 가를 수 있다.
- 의존성(jasypt 등) 추가 없음, DB 마이그레이션 없음, 개발용 `docker-compose.yml` 그대로.
- 마스터 키 자체는 평문 파일이다(사내 키 관리 도입 전 임시 방식, 2026-11-05).

## 남는 한계
- 서버 root 는 `secrets/master_key` 를 읽을 수 있으므로 ENC 값도 풀 수 있다. ENC 는 `.env`·`secrets` 가 따로 새거나(백업·복사·화면 공유) 사람이 볼 때를 막는다.
- 앱은 켜질 때 평문을 메모리에 들고 있다(접속에 필요).
- DB 이름·사용자가 기본값(`annual_leave`·`leave`)이면 암호화해도 짐작할 수 있다. 바꾸려면 첫 설치 전 `.env` 에 다른 평문을 적는다.

## 열린 항목
- ✅ (해결 2026-11-12) `.env.prod.example`(커밋 금지 파일, 메인 폴더에만 있음): `POSTGRES_DB`·`POSTGRES_USER` 줄 설명과 "MAIL_USERNAME·MAIL_FROM 은 install.sh 가 ENC 로 넣는다" 안내를 사용자가 직접 고칠지.
  → 사용자 결정으로 운영 `.env` 는 이제 `install.sh` 가 스크립트 안의 틀로 직접 만든다. 그 틀에 DB 이름·사용자는 첫 DB 를 만들기 전에만 바꾸고
  그 뒤 ENC 가 된다는 설명, 메일 계정·발신 주소는 비워 두면 `setup.sh` 가 ENC 로 넣는다는 설명이 들어 있다. 배포 패키지는 `.env.prod.example` 을 넣지 않는다
  (파일 자체는 커밋하지 않는 파일이라 그대로 둠). [설치 스크립트 나누기](2026-11-12-install-split.md).
- ❓ 운영자가 psql 로 직접 접속할 때 DB 이름·사용자를 `setup.sh decrypt-config`(나누기 전 `install.sh decrypt-config`)로 봐야 한다(DEPLOY.md 13장). 이 번거로움을 받아들일지.
- ❓ 기존 운영 설치(아직 없음)의 업그레이드는 `setup.sh`(나누기 전 `install.sh`)를 돌려야 compose 가 요구하는 `secrets/master_key` 가 생긴다. 패키지만 풀고 `up -d` 하면 "secret file not found" 로 멈춘다. 나눈 뒤에는 업데이트 절차(DEPLOY.md 12장) 자체가 `setup.sh` 실행이라 따로 기억할 일은 줄었다.
