# 설치 묶음 하나로 배포하기 (2026-11-16)

## 배경
- 테스트 서버 설치(2026-11-12~)에서 서버는 폐쇄망이었다. 예전 흐름은 인터넷이 되는 서버를 기본으로 두고 폐쇄망은 `--offline` 과 손으로 하는 `docker save`·`docker load` 를 덧붙인 모양이라, PC 명령과 서버 명령이 섞이고 옮길 파일도 여러 개였다.
- 개발자 문서 3장을 폐쇄망 순서 하나로 다시 썼고(3-1 ~ 3-13), 스크립트를 그 문서에 맞춘다.

## 정한 것
1. **설치는 폐쇄망 방식만.** 서버에서는 아무것도 내려받거나 만들지 않는다.
   - `install.sh` 는 Docker 를 설치하지 않는다. `docker`·`docker compose` 가 없으면 개발자 문서 3-4(설치 파일로 설치)를 가리키며 멈춘다. OS 선택 메뉴, `--os`, `-f`, 압축본 찾기·풀기는 없앴다.
   - `setup.sh` 는 이미지를 만들지 않는다(`build`·`up --build` 없음). `--offline` 은 예전 습관대로 붙여도 받기만 하고 무시한다.
2. **파일 하나: `annual-leave-release.tar`.** PC 의 `scripts/package-deploy.ps1` 이 jar(`bootJar` → `backend\app.jar`)와 이미지 세 개(`annual-leave-backend:latest`, `annual-leave-web:latest`, compose 의 postgres 이미지)를 직접 만들고 받아 한 파일로 묶는다.
   - 안에는 `annual-leave/` 폴더 하나: `images.tar`, `docker-compose.prod.yml`, `install.sh`, `setup.sh`, `install-common.sh`.
   - jar, Dockerfile, Caddyfile, `DEPLOY.md` 는 더 넣지 않는다. jar 는 백엔드 이미지 안에, Caddyfile 은 웹 이미지 안에 있다.
   - 이미지는 이미 압축되어 있어 gzip 없이 `.tar` 로만 묶는다.
   - 어느 단계에서든 실패하면 멈추고 파일을 남기지 않는다(외부 명령마다 종료 코드 확인). 예전 검사(설치 스크립트에 CR 이 남으면 멈춤, 소스가 섞이면 경고, `backups/`·`secrets/`·`.env` 가 들어가면 멈춤)는 그대로다.
3. **compose 는 고정 이름의 이미지를 쓴다.** backend·web 은 `build:` 대신 `image:` 와 `pull_policy: never`. 이미지 이름은 이제 폴더 이름에서 나오지 않는다(DB 볼륨 이름 `annual-leave_pgdata` 는 여전히 폴더 이름에서 나온다).
4. **스크립트가 `images.tar` 를 넣고 지운다.** `install.sh`(가장 먼저, 마스터 키 검사가 postgres 이미지를 쓰기 때문)와 `setup.sh`(하위 명령 포함)가 설치 폴더에 `images.tar` 가 있으면 `docker load` 하고 지운다. 그 뒤 이미지 세 개가 모두 있는지 보고, 없으면 설치 묶음을 다시 옮기라고 안내하며 멈춘다. 새 버전은 묶음을 같은 자리에 풀고 `setup.sh` 만 실행하면 된다(개발자 문서 3-10).
5. **SHA-256 확인은 하지 않는다.** 옮기다 잘린 파일은 `tar xf` 나 `docker load` 가 `unexpected EOF` 등으로 멈춰 드러난다. `docker load` 가 실패하면 `images.tar` 를 지우지 않고 "옮기는 도중 깨졌을 수 있다, 다시 옮겨라(개발자 문서 3-13)"로 멈춘다.

## 남은 것
- ❓ `docs/operations/DEPLOY.md` 는 아직 예전 흐름(`.tar.gz`, `--offline`, 손으로 하는 `docker load`)이다. 실제 서버에 다시 설치해 본 뒤 개발자 문서 3장 순서에 맞춰 고친다.
- `README.md` 의 배포 줄과 `docs/testing/visual-check-2026-11.md` 의 `install.sh --os … -f` 항목도 예전 흐름이라 함께 고친다.

## 확인한 것 (Docker 없이)
- `bash -n` 세 스크립트, PowerShell 구문 검사(`Parser.ParseFile`), `docker compose -f docker-compose.prod.yml config`(데몬 없이 됨).
- 실제 이미지 만들기·`docker save`·서버의 `docker load`·기동은 첫 실제 설치 때 확인한다.
