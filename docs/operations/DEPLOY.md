# 운영 배포 가이드 (리눅스 · Docker · 처음 사용자용)

이 문서 하나로 리눅스 서버에 배포할 수 있습니다. **Docker가 처음이어도** 순서대로 따라 하면 됩니다.

---

## 0. 개념 30초 이해

- **컨테이너** = 프로그램 하나를 실행환경째로 담은 "작은 상자".
- **Docker Compose** = 여러 상자를 한 번에 켜고 서로 연결해주는 "지휘자".

이 시스템은 **상자 3개**로 돌아갑니다:

```
브라우저 ─▶ [web (Caddy)] ─▶ [backend (app.jar)] ─▶ [postgres (DB)]
              HTTPS 종단·프록시     UI + API 서빙          데이터 저장
```

| 상자 | 역할 | 비고 |
|------|------|------|
| **postgres** | 데이터베이스 | 없으면 백엔드가 시작 못 함 |
| **backend** | 미리 빌드한 `app.jar` 실행 | **프론트 화면(UI)까지 jar 안에 번들** — UI·API를 한 곳에서 서빙 |
| **web** | 주소(HTTP/HTTPS) 종단 + 프록시 | Caddy가 인증서 자동발급, 모든 요청을 backend 로 전달 |

> **프론트엔드는 백엔드 jar 에 포함**되어 있어 서버에서 프론트를 따로 빌드하지 않습니다. Caddy 는 TLS(https)와 프록시만 담당합니다.
> Caddy 는 요청 본문을 **10MB 까지만** 앱으로 넘깁니다(`Caddyfile` 의 `request_body`). 엑셀 업로드(최대 5MB)보다 크게 잡은 값이니 5MB 아래로 줄이지 마세요.
> **서버엔 Docker만 설치하면 됩니다.** 자바(JRE)·PostgreSQL·Node는 상자 안/jar에 이미 반영되어 따로 설치하지 않습니다.

---

## 1. 접속 방식 두 가지 (먼저 결정)

| | **[모드 A] 도메인 + HTTPS** (권장·운영용) | **[모드 B] 서버 IP + HTTP** (임시·테스트용) |
|---|---|---|
| 주소 | `https://leave.회사.com` | `http://<서버IP>` |
| 준비물 | 도메인 + DNS 설정 | 없음(IP만) |
| 보안 | 자물쇠(암호화) O | 암호화 X (사내/테스트만) |
| PWA 설치·오프라인 | 가능 | 불가(브라우저가 HTTP에서 차단) |

> 지금 도메인이 없으면 **모드 B로 먼저 띄워 확인**하고, 나중에 도메인이 생기면 **`.env` 두 줄만 바꿔 재기동**하면 HTTPS로 전환됩니다(11장).

---

## 2. 사전 준비

- 리눅스 서버(공인 IP, SSH 접속 가능), 2vCPU/2GB↑ 권장
- 방화벽/보안그룹 인바운드 개방: **22(SSH), 80, 443**
- (모드 A만) 도메인 **A레코드 → 서버 공인 IP** 설정
  ```bash
  nslookup leave.회사.com     # 결과 IP == 서버 IP 여야 함
  ```

---

## 3. Docker 설치 (서버에서, 최초 1회)

> 이 문서의 명령 묶음에는 실행할 곳을 **[인터넷 PC]**(패키지·이미지를 만드는 Windows PC) 또는 **[서버]**(리눅스 서버)로 적었습니다.
> 서버에 Docker 가 **이미 깔려 있으면** 이 장을 건너뛰고 4-2 로 확인만 합니다. 서버에 예전에 설치한 연차관리가 남아 있으면 먼저 4-3 을 봅니다.

```bash
# [서버] 접속
ssh 사용자명@서버IP

# Docker 설치
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER

# 권한 적용 위해 재접속
exit
ssh 사용자명@서버IP
docker compose version      # 버전이 보이면 성공
```
> RHEL/Rocky/Alma 계열:
> ```bash
> sudo dnf install -y dnf-plugins-core
> sudo dnf config-manager --add-repo https://download.docker.com/linux/centos/docker-ce.repo
> sudo dnf install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
> sudo systemctl enable --now docker
> ```

---

## 4. 배포 패키지 업로드 (소스 미포함)

> **보안:** 배포 패키지에는 **소스코드가 들어있지 않습니다.** `backend/app.jar`(프론트 UI 번들 + 라이선스 포함)와 도커 설정만 담겨 서버로 올라갑니다. 원본 소스는 **개발 PC에만** 남습니다.

패키지 구성:
```
annual-leave/
├── docker-compose.prod.yml · DEPLOY.md · install.sh · setup.sh · install-common.sh
├── backend/  Dockerfile(런타임 전용·비root) + app.jar(FE번들·라이선스)
└── frontend/ Dockerfile(Caddy) + Caddyfile
```

> **간편 설치(권장): 두 단계입니다(2026-11-12).** 패키지에 든 스크립트 두 개를 차례로 실행합니다. 둘 다 OS 와 상관없이 같습니다.
>
> | 단계 | 명령 | 하는 일 | 언제 |
> |---|---|---|---|
> | 1 | `sudo bash install.sh` | Docker 설치(3장) → 압축 해제(5장) → 마스터 키·시크릿 파일 준비(6-2) → 백업 폴더 준비(13장) → **`.env` 만들기**(6-1) | 새 서버에서 처음 한 번 |
> | 2 | `sudo bash setup.sh` | 백업 폴더 다시 준비(`.env` 의 `BACKUP_DIR`) → 백엔드 이미지 만들기 → **DB 처음 만들기**(6-4) → 평문 설정값을 암호문(ENC)으로 → 메일 계정·비밀번호·공휴일 키 넣기(6-2) → 켜기(7장) | `.env` 를 고친 뒤. **새 버전으로 올릴 때마다**(12장) |
>
> ```bash
> # [서버] 1단계 (OS 선택 메뉴가 나옵니다). 압축을 풀 위치는 4-4
> sudo bash install.sh                                  # 대화형(OS 선택 메뉴)
> sudo bash install.sh --os ubuntu                      # OS 지정(메뉴 없이): ubuntu | centos
> sudo bash install.sh -f ~/annual-leave-deploy.tar.gz  # 압축본 경로 지정
> sudo bash install.sh --offline                        # 폐쇄망(4-1): 끝에 안내하는 다음 명령에 --offline 을 붙여 줌
> # → 끝나면 .env 를 고친다(6-1)
> sudo nano ~/annual-leave/.env
> # 2단계 (annual-leave 폴더에서)
> cd ~/annual-leave
> sudo bash setup.sh                                    # 폐쇄망이면 sudo bash setup.sh --offline
> # → 브라우저로 접속(모드 A 는 도메인, 모드 B 는 서버 IP: 4-5) 후 처음 로그인(9장)
> ```
> - **준비물:** 4-0 에서 만든 `annual-leave-deploy.tar.gz`. 서버가 인터넷에 닿지 않으면 4-1 의 순서를 따릅니다.
> - `install.sh` 는 `-f` 가 없으면 지금 폴더, 홈 폴더(`~`), `install.sh` 가 있는 폴더 순서로 압축본을 찾습니다. 압축을 먼저 풀고 `annual-leave/` 안에서 실행하면 압축 해제를 건너뜁니다.
> - `install.sh` 는 `.env` 를 **스크립트 안에 든 틀로 직접 만듭니다**(값마다 한국어 설명, 6-1). `.env` 가 이미 있으면 덮어쓰지 않고 "이미 있습니다"라고 알린 뒤 `setup.sh` 를 안내합니다. DB 는 만들지 않고 컨테이너도 켜지 않습니다.
> - `setup.sh` 는 `.env`·`secrets/` 가 없으면 "먼저 install.sh 를 실행하세요"라고 멈춥니다. `.env` 의 `LICENSE_KEY`·`LICENSE_HOST` 가 비어 있으면 "라이선스 키가 없으면 앱은 켜지지만 로그인을 포함한 모든 기능이 막힙니다"라고 알리고 계속할지 묻습니다(`[y/N]`, 엔터만 누르면 멈춤. 하위 명령에서는 묻지 않음). 키는 넣고 `LICENSE_HOST` 만 일부러 비웠을 때도 같은 경고가 나오는데, "비어 있습니다:" 뒤에 `LICENSE_HOST` 만 있으면 `y` 로 계속하면 되고 기능은 막히지 않습니다. 백엔드 이미지를 만들고, DB 가 없으면 처음 만들고(6-4), `.env`·`secrets/` 에 평문으로 남은 설정값을 암호문(ENC)으로 바꿀지 묻고, 비어 있는 메일 계정·메일 비밀번호·공휴일 키를 지금 넣을지 묻고(6-2), 마지막으로 켤지 묻습니다. 여러 번 실행해도 됩니다(DB 가 있으면 만들기를 건너뜀).
> - `setup.sh` 는 지금 폴더와 상관없이 자기가 든 `annual-leave` 폴더에서 돕니다(이미지·볼륨 이름이 폴더 이름에서 나옴).
> - 위 명령의 `~/annual-leave` 는 일반 계정 홈에 푼 경우입니다. root 로 로그인했거나 `/home/annual-leave` 같은 폴더에 풀었으면 그 설치 폴더로 바꿔 읽습니다(4-4).
> - `install.sh`·`setup.sh` 는 다른 폴더에서 만든 같은 이름의 컨테이너(`leave-web`·`leave-backend`·`leave-postgres`, 예전 설치)가 있으면 경고만 하고 아무것도 지우지 않습니다(4-3).
>
> 설치 뒤에 쓰는 하위 명령(`setup.sh`, `annual-leave` 폴더에서, 폐쇄망이면 끝에 `--offline`):
> ```bash
> sudo bash setup.sh encrypt-config        # 메일 계정·발신 주소·메일 비밀번호·공휴일 키 넣기·바꾸기(평문 입력 → ENC 저장, 6-2)
> sudo bash setup.sh decrypt-config 이름   # 저장된 값을 평문으로 보기(화면에 평문이 나옴, 6-3)
> sudo bash setup.sh init-db               # DB 볼륨을 지운 뒤 같은 DB 이름·사용자·비밀번호로 다시 만들기(6-4)
> ```
> 예전처럼 `install.sh encrypt-config` 등으로 실행하면 "setup.sh 로 옮겼습니다"라고 알리고 멈춥니다.
>
> 아래 3~7장은 수동 절차 설명입니다. 설정값 암호화와 DB 처음 만들기(6-2~6-4)는 `setup.sh` 로 합니다.

### 4-0. [인터넷 PC] 미리 만들어 둘 것 (jar · 패키지 · 폐쇄망이면 이미지)
서버 작업 전에 **저장소가 있는 작업 PC(Windows, 인터넷 연결)** 에서 만들어 둡니다. 처음 설치(4장), 폐쇄망 설치(4-1), 새 버전(12장) 모두 이 묶음 하나를 씁니다. PC 에 Node.js + JDK 21(jar), 폐쇄망 서버면 Docker Desktop(이미지)이 필요합니다.

| 만드는 것 | 결과 파일 | 언제 |
|---|---|---|
| ① jar | `backend\app.jar` (화면 + 백엔드 + 라이선스) | 항상 |
| ② 배포 패키지 | `바탕화면\annual-leave-deploy.tar.gz` | 항상 |
| ③ 이미지 파일 | `바탕화면\annual-leave-images.tar` | **폐쇄망 서버만** |

```powershell
# [인터넷 PC] ① jar 만들기 (저장소 맨 위 폴더, PowerShell)
cd <프로젝트 폴더>
$env:Path='C:\Program Files\nodejs;'+$env:Path   # node 가 PATH 에 없을 때만
cd frontend; npm ci; cd ..                       # 처음 한 번, package-lock.json 이 바뀌었을 때 (bootJar 는 npm run build 만 함)
.\gradlew.bat :backend:bootJar
copy backend\build\libs\backend-0.1.0.jar backend\app.jar
# [인터넷 PC] ② 소스 없는 배포 패키지 (자동으로 소스 미포함 검증). 기본 위치는 바탕화면, -Out <경로> 로 바꿀 수 있음
.\scripts\package-deploy.ps1
```
폐쇄망 서버면 이어서 ③ 을 합니다. Docker Desktop 이 켜져 있어야 하고, `tar` 는 Windows 10 이상에 들어 있습니다.
```powershell
# [인터넷 PC] ③ 이미지를 만들어 한 파일로 저장 (폐쇄망 서버만)
cd $env:USERPROFILE\Desktop
tar xzf annual-leave-deploy.tar.gz            # → 바탕화면\annual-leave (이미지를 만들 때만 쓰는 폴더)
cd annual-leave
docker compose -p annual-leave -f docker-compose.prod.yml build
docker pull postgres:16-alpine
docker save -o ..\annual-leave-images.tar annual-leave-backend annual-leave-web postgres:16-alpine
```
- `-p annual-leave` 는 이미지 이름을 서버와 같게(`annual-leave-backend`, `annual-leave-web`, 태그 `latest`) 맞춥니다. 서버는 설치 폴더 이름 `annual-leave` 로 같은 이름을 찾습니다.
- `build` 때 `... variable is not set` 경고가 나와도 됩니다(`.env` 는 서버에서 만듭니다).
- **CPU 종류가 같아야 합니다.** 서버에서 `uname -m` 이 `x86_64` 이고, PC 의 `docker version --format '{{.Server.Arch}}'` 가 `amd64` 이면 맞습니다. 서버가 `aarch64` 면 이 절차를 그대로 쓸 수 없습니다.

PC → 서버로 옮길 파일:
- 인터넷 되는 서버: `annual-leave-deploy.tar.gz` 하나. 예) `scp "$env:USERPROFILE\Desktop\annual-leave-deploy.tar.gz" 사용자명@서버IP:/home/annual-leave/`
- 폐쇄망 서버: `annual-leave-deploy.tar.gz`, `annual-leave-images.tar`, (서버에 Docker 가 없을 때만) Docker 패키지 파일(4-1 2)).
- 받을 폴더는 4-4(예: `/home/annual-leave`).

> 서버의 `backend/Dockerfile`은 소스 없이 **app.jar만 실행**하는 런타임 전용입니다. ②를 하기 전에 ①로 `backend/app.jar` 를 최신으로 만드세요.
> 패키지에는 `.env` 예시 파일이 들어가지 않습니다. 서버의 `.env` 는 `install.sh` 가 만듭니다(2026-11-12). 설치 스크립트 세 개(`install.sh`·`setup.sh`·`install-common.sh`) 중 하나라도 없으면 `package-deploy.ps1` 이 멈춥니다.

### 4-1. 폐쇄망(인터넷이 안 되는 서버)에 설치할 때
`install.sh` 는 Docker 를 인터넷(download.docker.com)에서 받고, `setup.sh` 의 이미지 만들기와 `up -d --build` 는 Docker Hub 이미지(postgres, eclipse-temurin, caddy)와 백엔드 이미지에 넣을 패키지(curl, 백업용 postgresql-client-16)를 인터넷에서 받습니다. 폐쇄망에서는 이것들을 인터넷이 되는 PC 에서 미리 준비해 옮깁니다.

**준비물:** 4-0 에서 만든 `annual-leave-deploy.tar.gz` + `annual-leave-images.tar` (서버에 Docker 가 없으면 Docker 패키지 파일도).

```
[서버]       0) 미리 확인: CPU 종류 · Docker 가 있는지 · 예전 설치가 남았는지 · 로그인 계정
[인터넷 PC]  1) 4-0 ①②③ (jar · 패키지 · 이미지 파일)
             2) (서버에 Docker 가 없을 때만) Docker 설치 파일 받기
[PC → 서버]  annual-leave-deploy.tar.gz · annual-leave-images.tar · (2를 했으면) Docker 패키지 파일
[서버]       3) (Docker 가 없을 때만) Docker 설치 → 4) 이미지 넣기 → 5) 압축 풀기 · install.sh --offline
             → 6) .env 고치기 → 7) setup.sh --offline → 8) 브라우저로 접속(4-5)
```

**0) [서버] 미리 확인**
```bash
# [서버]
cat /etc/os-release                                       # ID(ubuntu·rocky 등) · VERSION_ID(22.04·9.4 등) · VERSION_CODENAME(jammy 등, Ubuntu/Debian)
uname -m                                                  # x86_64 여야 함(4-0 ③ 의 CPU 종류)
sudo apt-get update                                       # Ubuntu/Debian: 사내 OS 저장소가 되는지(오류 없이 끝나면 됨)
sudo dnf repolist                                         # CentOS 계열: 쓸 수 있는 저장소가 나오는지
docker version; docker compose version                    # 둘 다 나오면 Docker 가 이미 있음 → 4-2, 아래 2)·3) 은 건너뜀
docker ps -a --format '{{.Names}} {{.Image}} {{.Status}}' # leave-web·leave-backend·leave-postgres 가 보이면 4-3 을 먼저
whoami                                                    # root 면 sudo 는 없어도 됨. root 의 cd ~ 는 /root (4-4)
```

**1) [인터넷 PC]** 4-0 의 ①②③ 을 합니다.

**2) [인터넷 PC] Docker 설치 파일 받기 (서버에 Docker 가 없을 때만)**
0)에서 본 OS·버전의 폴더에서 패키지 5개(containerd.io, docker-ce, docker-ce-cli, docker-buildx-plugin, docker-compose-plugin)를 `.deb`(Ubuntu/Debian) 또는 `.rpm`(CentOS 계열) 파일로 받습니다. 다운로드 사이트 구조가 바뀌면 사이트 안내를 따릅니다.

| 서버 OS | 받을 폴더(`<…>` 는 0)의 값) |
|---|---|
| Ubuntu | `https://download.docker.com/linux/ubuntu/dists/<VERSION_CODENAME>/pool/stable/amd64/` |
| Debian | `https://download.docker.com/linux/debian/dists/<VERSION_CODENAME>/pool/stable/amd64/` |
| CentOS · Rocky · AlmaLinux | `https://download.docker.com/linux/centos/<VERSION_ID 앞자리>/x86_64/stable/Packages/` |
| RHEL | `https://download.docker.com/linux/rhel/<VERSION_ID 앞자리>/x86_64/stable/Packages/` |

- 버전: `docker-ce` 와 `docker-ce-cli` 는 파일 이름의 버전이 같은 것으로 받습니다(같은 폴더의 가장 최신 것끼리). `containerd.io`·`docker-buildx-plugin`·`docker-compose-plugin` 은 버전 번호가 따로라 같은 폴더의 가장 최신 것을 받습니다.
- 받는 것은 이름마다 하나씩 모두 5개입니다. 같은 이름의 옛 버전이나 다른 이름의 파일(`docker-ce-rootless-extras`, `docker-model-plugin` 등)은 받지 않습니다.
- 서버에서는 이 5개만 든 전용 폴더(예: `/home/annual-leave/docker-debs`)에 둡니다. 3)의 `dpkg -i ./*.deb`, `dnf install ./*.rpm` 은 그 폴더의 패키지 파일을 모두 설치합니다.
- OS 의존 패키지: 서버의 사내 OS 저장소가 되면(0)) 3)에서 거기서 받아 오므로 따로 받지 않습니다. 저장소가 없으면 자주 필요한 것을 함께 받습니다 — Ubuntu/Debian 은 `iptables` 와 그 라이브러리, CentOS 계열은 `container-selinux`, iptables·nftables 관련 패키지, `libcgroup`. 그래도 3)에서 의존 패키지가 없다고 멈추면, 메시지의 패키지 이름을 보고 같은 OS 버전의 것을 받아 다시 옮깁니다.

**[PC → 서버]** 파일을 서버의 받을 폴더(4-4, 예: `/home/annual-leave`)로 옮깁니다(USB·사내 파일 전송 등).

**3) [서버] Docker 설치 (Docker 가 없을 때만)**
```bash
# [서버] Docker 패키지 파일이 있는 폴더에서
sudo dpkg -i ./*.deb               # Ubuntu / Debian (의존 패키지가 사내 저장소에 있으면 이어서 sudo apt-get -f install)
sudo dnf install -y ./*.rpm        # CentOS / RHEL / Rocky / Alma (dnf 가 없으면 sudo yum install -y ./*.rpm)
sudo systemctl enable --now docker
sudo docker version                # Client 와 Server 가 둘 다 나와야 함
sudo docker compose version        # "Docker Compose version v2…"
```
이렇게 깔아 두면 5)의 `install.sh` 가 Docker 를 찾아 인터넷 설치를 건너뜁니다.

**4) [서버] 이미지 넣기**
```bash
# [서버] 옮긴 파일이 있는 폴더에서 (예: /home/annual-leave)
cd /home/annual-leave
sudo docker load -i annual-leave-images.tar   # root 가 아니면 sudo 필요(docker 그룹은 다시 로그인해야 적용)
sudo docker image ls                          # annual-leave-backend · annual-leave-web · postgres 16-alpine, CREATED 가 4-0 ③ 을 한 시각인지
```

**5) [서버] 압축 풀기 · install.sh (1단계)**
```bash
# [서버]
cd /home/annual-leave
tar xzf annual-leave-deploy.tar.gz            # → /home/annual-leave/annual-leave 가 설치 폴더(4-4)
cd annual-leave
sudo bash install.sh --offline                # Docker 가 있으면 설치를 건너뜀. 마스터 키·백업 폴더·.env 를 만듦
```
이어서 `secrets/master_key` 사본을 서버 밖에 보관합니다(6-2).

**6) [서버] .env 고치기** — `sudo nano .env`(설치 폴더 안). 폐쇄망은 모드 B 로 씁니다(4-5, 아래 `.env` 항목).

**7) [서버] setup.sh --offline (2단계)**
```bash
# [서버] 설치 폴더 안에서
sudo bash setup.sh --offline                  # DB 처음 만들기 · 설정값 암호화 · 켜기(마지막 물음에 y)
```

**8) 접속** — 4-5 대로 `http://<서버 IP>` 를 열고 처음 로그인합니다(9장).

- **`setup.sh` 에 `--offline` 을 꼭 붙입니다.** 붙이면 이미지를 만들지 않고 `docker load` 한 `annual-leave-backend` 이미지로 설정값 암호화 도구를 돌리고, DB 를 처음 만들고(6-4), 기동할 때 `--build` 없이 `up -d` 를 씁니다. 붙이지 않으면 이미지를 다시 만들려다 인터넷을 찾아 실패합니다. `install.sh` 의 `--offline` 은 끝에 안내하는 다음 명령에 `--offline` 을 붙여 줄 뿐입니다(Docker 가 없으면 `install.sh` 는 인터넷에서 받으려 하므로 위처럼 먼저 설치해 둡니다).
- 압축을 푼 폴더 이름은 `annual-leave` 그대로 둡니다. 이미지·볼륨 이름(`annual-leave-backend`, `annual-leave_pgdata`)이 폴더 이름에서 나옵니다.
- `.env`(6-1): HTTPS 인증서를 인터넷에서 받을 수 없으므로 모드 B(`SITE_ADDRESS=:80`, `APP_ORIGIN=http://<서버 주소>`, `SESSION_COOKIE_SECURE=false`)로 씁니다. 메일은 `MAIL_HOST`·`MAIL_PORT` 에 폐쇄망 안에서 닿는 메일 서버를 넣고, 계정·발신 주소·비밀번호는 `setup.sh` 가 물을 때 넣습니다(6-2). 공휴일 API 에는 닿지 않으므로 공휴일 키는 비워 둡니다. 그러면 앱이 켜질 때와 매일 00:10 에 **날짜가 고정된 양력 공휴일 8일**(신정·삼일절·어린이날·현충일·광복절·개천절·한글날·크리스마스) 중 그해에 빠진 날짜를 채웁니다. 이미 있는 날짜는 그대로 둡니다. 새해 1월 1일 00:10 에 그해 8일이 들어갑니다(키를 넣었는데 망이 막혀 API 가 실패해도 같습니다. 이때는 자동화 탭에 실패로, "공휴일 API 실패 → 고정 공휴일 n건 넣음"이 남습니다).
  - 설날·추석·부처님오신날(음력), 대체공휴일, 선거일·임시공휴일은 **들어가지 않습니다**. 필요하면 해마다 psql 로 `holidays` 표(`holiday_date`, `name`)에 직접 넣습니다. 다음 해 날짜를 미리 넣어 두어도 그해 고정 8일은 1월 1일 00:10 에 그대로 채워집니다(2026-11-12 고침: 예전에는 미리 넣은 날짜가 있으면 고정 8일을 건너뛰었습니다). 예(날짜는 그해 달력에서 확인해 바꿉니다, `-U`·`-d` 는 DB 사용자·이름의 평문으로, `.env` 에는 암호문이므로 `sudo bash setup.sh decrypt-config POSTGRES_USER` / `POSTGRES_DB` 로 봅니다): `docker exec leave-postgres psql -U leave -d annual_leave -c "insert into holidays (holiday_date, name) values ('YYYY-MM-DD', '설날') on conflict (holiday_date) do nothing;"`
  - psql 로 넣은 날짜는 이미 신청된 휴가의 일수를 자동으로 다시 계산하지 않습니다. 새해가 시작되기 전(직원들이 그해 휴가를 신청하기 전)에 넣어 두는 것이 좋습니다.
- 직접 켤 때도 `--build` 없이 합니다. 그러면 넣어 둔 이미지를 그대로 씁니다.
  ```bash
  # [서버] 설치 폴더 안에서
  docker compose -p annual-leave -f docker-compose.prod.yml up -d
  ```
- 새 버전으로 바꿀 때는 12-1(폐쇄망 서버 새 버전)을 따릅니다.

### 4-2. 서버에 Docker 가 이미 설치된 경우
Docker 가 먼저 깔려 있는 서버(다른 프로그램이 Docker 로 돌고 있는 서버 등)에서는 Docker 를 다시 설치하지 않습니다. 3장과 4-1 의 2)·3)(Docker 설치 파일 받기·설치)은 건너뛰고 확인만 합니다.
```bash
# [서버]
docker version              # Client 와 Server 가 둘 다 나와야 함. Server 가 없으면: sudo systemctl start docker
docker compose version      # "Docker Compose version v2…" 가 나와야 함
```
- `docker compose version` 이 오류면 compose 플러그인이 없는 것입니다(`docker-compose`(하이픈, 옛 v1)만 있어도 안 됩니다). 인터넷이 되면 `sudo apt-get install -y docker-compose-plugin` 또는 `sudo dnf install -y docker-compose-plugin`, 폐쇄망이면 서버 OS 에 맞는 `docker-compose-plugin` 패키지 파일 하나를 4-1 2) 처럼 받아 설치합니다. OS 기본 저장소의 Docker(Ubuntu 의 `docker.io` 등)를 쓰는 서버는 그 저장소의 compose v2 패키지(예: Ubuntu 의 `docker-compose-v2`)를 설치합니다.
- `install.sh` 는 `docker` 명령이 있으면 Docker 설치를 **자동으로 건너뜁니다.** 그래도 `systemctl enable --now docker`(서버를 켜면 Docker 도 켜지게)는 실행하고, sudo 로 실행한 일반 계정(root 가 아닌 계정)을 `docker` 그룹에 넣습니다. compose 플러그인이 없으면 "Docker 는 있지만 compose 플러그인(docker compose)이 없습니다"로 멈춥니다.
- 같은 서버의 다른 컨테이너는 건드리지 않습니다. 정리할 것이 있으면 4-3 의 "공유 서버에서 쓰지 않을 명령"을 지킵니다.

### 4-3. 예전에 설치한 연차관리가 남아 있는 경우
서버에 예전 버전 연차관리가 다른 폴더에 설치된 채 남아 있으면, 새 설치와 **컨테이너 이름(`leave-web`·`leave-backend`·`leave-postgres`), 포트(80·443), DB 볼륨 이름(`annual-leave_pgdata`)** 이 같아 함께 쓸 수 없습니다. 이때 `install.sh` 는 아래처럼 멈추거나 경고합니다(아무것도 지우지 않음).
- "DB 볼륨(annual-leave_pgdata)에 이미 만들어진 DB 가 있는데 마스터 키 … 가 없습니다" — 예전 DB 가 든 볼륨이 있어 새 마스터 키를 만들지 않고 멈춤
- "이 설치 폴더(…)가 아닌 곳에서 만든 컨테이너가 있습니다: leave-postgres(/…/annual-leave) …" — 다른 폴더에서 만든 같은 이름의 컨테이너가 있음

**1) 알아보기 [서버]**
```bash
docker ps -a --format '{{.Names}} {{.Image}} {{.Status}}'   # leave-web · leave-backend · leave-postgres 를 찾음
docker volume ls                                             # annual-leave_pgdata 가 있는지
# 예전 설치 폴더(그 컨테이너를 만든 compose 파일이 있던 폴더)
docker inspect leave-postgres --format '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}'
```
- 새 이미지를 `docker load` 한 뒤에는 예전 `leave-backend` 의 IMAGE 칸이 이름 대신 해시(`sha256:…` 앞부분)로 보이고, 상태가 `Restarting` 으로 계속 다시 켜질 수 있습니다. 같은 이름(`annual-leave-backend`)이 새 이미지로 옮겨 가 예전 이미지가 이름 없는 이미지가 되었기 때문입니다.

**2) 왜 다시 쓸 수 없는가**
- 2026-11-12 에 DB 기준 구조(`V1__baseline.sql`)가 바뀌었습니다. 그 전에 만든 DB 로 새 버전을 켜면 Flyway 검사(`Validate failed`, 체크섬 다름)에서 멈추고, 그 전에 만든 백업도 복원할 수 없습니다(13장).
- 예외: 예전 설치가 2026-11-12 이후 버전이고 그 설치의 `secrets/master_key`(또는 `data_key`)가 있으면, 그 키를 새 설치 폴더의 `secrets/master_key` 에 넣고 `install.sh` 를 다시 실행해 이어 쓸 수 있습니다. 그 설치의 `.env`(`POSTGRES_DB`·`POSTGRES_USER`)와 `secrets/db_password` 도 함께 옮겨야 접속됩니다.

**3) 설치한 사람에게 먼저 확인합니다.** 그 데이터가 아직 필요한지, 다른 사람이 테스트에 쓰는지 묻고, 지워도 된다는 답을 받은 뒤 진행합니다.

**4) 덤프를 먼저 받습니다 [서버]** (지운 뒤에는 되돌릴 수 없습니다)
```bash
OLD=/root/old/annual-leave          # 1)에서 본 예전 설치 폴더로 바꿈
grep -E '^(POSTGRES_USER|POSTGRES_DB)=' "$OLD/.env"   # 예전 버전은 평문(예: leave · annual_leave). ENC(…) 이면 그 폴더에서 sudo bash setup.sh decrypt-config POSTGRES_USER
docker stop leave-web leave-backend                   # 이름을 적어 멈춤(쓰기를 막고 재시작 반복을 멈춤)
docker start leave-postgres                           # 멈춰 있으면
docker exec leave-postgres pg_dump -U <사용자> -d <DB이름> -Fc > ~/old-annual-leave-$(date +%F).dump
ls -lh ~/old-annual-leave-*.dump                  # 0 바이트가 아니어야 함
# 예전 키를 덤프와 함께 보관(덤프의 개인정보 칸은 이 키로만 풀림)
mkdir -p ~/old-annual-leave-secrets
cp -a "$OLD/secrets/." ~/old-annual-leave-secrets/   # data_key(예전 이름) 또는 master_key 가 들어 있어야 함
chmod 700 ~/old-annual-leave-secrets; chmod 600 ~/old-annual-leave-*.dump
```
- 덤프와 키에는 전 직원 정보가 들어 있습니다. 서버 밖 안전한 곳에 함께 보관하고, 필요 없다고 확인되면 지웁니다. 이 덤프는 새 버전에 복원할 수 없습니다(2)). 기록 보관용입니다.

**5) 이름을 적어 하나씩 지웁니다 [서버]**
```bash
# 지우기 전에 예전 이미지 ID 를 적어 둔다(선택 단계에서 씀)
docker inspect leave-backend --format '{{.Image}}'; docker inspect leave-web --format '{{.Image}}'
docker rm -f leave-web leave-backend leave-postgres     # 예전 컨테이너 3개만
docker volume rm annual-leave_pgdata                     # 예전 DB 볼륨(4)의 덤프를 받은 뒤에만)
# (선택) 이름 없는 예전 이미지를 위에서 적은 ID 로 지움. 이름이 붙은 새 이미지는 지우지 않음
docker image rm <적어 둔 이미지 ID>
```
- 예전 설치 폴더(`$OLD`)는 바로 지우지 말고 이름을 바꿔 두거나 그대로 둡니다. 예전 `.env`·`secrets/` 가 들어 있습니다.
- 인증서 볼륨(`annual-leave_caddy_data`, `annual-leave_caddy_config`)은 새 설치가 그대로 써도 되므로 남겨 둡니다.

**공유 서버에서 쓰지 않을 명령** — 같은 서버의 다른 프로그램 컨테이너·데이터까지 지웁니다.
| 쓰지 않을 명령 | 이유 |
|---|---|
| `docker system prune` (`-a`, `--volumes` 포함) | 멈춰 있는 모든 컨테이너, 쓰지 않는 모든 이미지·네트워크(·볼륨)를 지움 |
| `docker volume prune` | 지금 컨테이너에 붙어 있지 않은 **모든** 볼륨(다른 프로그램의 DB 포함)을 지움 |
| `docker container prune` | 멈춰 있는 **모든** 컨테이너를 지움 |
| `docker rm -f $(docker ps -aq)` | 서버의 **모든** 컨테이너를 지움 |
| 다른 폴더에서 `docker compose down -v` | 그 폴더의 compose 프로젝트(다른 프로그램일 수 있음)와 그 볼륨을 지움 |

**6) 포트 80·443 이 비었는지 확인합니다 [서버]**
```bash
sudo ss -ltnp | grep -E ':(80|443) '     # 아무것도 나오지 않아야 함
```
`docker-proxy` 가 보이면 다른 컨테이너가 80·443 을 쓰고 있습니다(`docker ps --format '{{.Names}} {{.Ports}}'` 로 확인). nginx·apache 면 15장 "포트 충돌".

**7)** 새 설치 폴더에서 `sudo bash install.sh`(폐쇄망은 `--offline`)를 다시 실행합니다. 앞서 멈췄을 때 만들어진 빈 `secrets/` 는 그대로 두어도 됩니다.

### 4-4. 압축을 풀 위치 (설치 폴더)
압축본 안에는 `annual-leave/` 폴더 하나가 있고, **압축을 푼 곳 아래의 `annual-leave/` 가 설치 폴더**입니다. `.env`·`secrets/`·`backups/` 도 그 안에 생깁니다.
- 설치 폴더의 이름은 `annual-leave` 그대로 둡니다(이미지·볼륨 이름이 여기서 나옴). 설치한 뒤에는 옮기거나 이름을 바꾸지 않습니다.
- **root 로 로그인하면 `cd ~` 는 `/root`** 입니다. 홈에 풀면 설치 폴더가 `/root/annual-leave` 가 됩니다. 일반 계정이면 `/home/<계정>/annual-leave`. 이 문서의 `~/annual-leave` 는 그 경우의 예입니다.
- **`/home/annual-leave` 가 이미 있는 폴더**(예: `annual-leave` 계정의 홈)면 그 안에 풉니다. 설치 폴더는 `/home/annual-leave/annual-leave` 입니다(안쪽 이름도 `annual-leave` 그대로).
  ```bash
  # [서버] 압축본을 /home/annual-leave 에 올린 경우
  cd /home/annual-leave
  tar xzf annual-leave-deploy.tar.gz        # → /home/annual-leave/annual-leave
  cd annual-leave
  ```
- **이미 있는 사용자 홈 위에 `sudo tar xzf … -C /home` 로 풀지 않습니다.** 압축본의 `annual-leave/` 가 그 홈 폴더 자체에 겹쳐 풀려, 홈 폴더의 주인·권한이 압축본의 값으로 바뀌거나 설치 파일이 홈의 다른 파일과 섞입니다.
- 새 버전으로 올릴 때는 기존 설치 폴더가 들어 있는 폴더(예: `/home/annual-leave`)에서 풉니다(12장). `~` 가 그 폴더가 아니면(예: root 의 `/root`) `~` 에 풀지 않습니다.

### 4-5. 서버 IP 로 접속하기 (모드 B, HTTP)
도메인이 없거나 폐쇄망이면 서버 IP 와 HTTP 로 접속합니다. 값의 뜻은 1장·6-1.
```bash
# [서버] 서버 IP 확인 (보통 첫 번째 값이 사내망 IP)
hostname -I
```
설치 폴더의 `.env`(`sudo nano .env`):
```ini
SITE_ADDRESS=:80
APP_ORIGIN=http://<서버 IP>
SESSION_COOKIE_SECURE=false
```
- `APP_ORIGIN` 끝에 `/` 를 붙이지 않습니다. `SESSION_COOKIE_SECURE` 가 `true` 면 화면은 열리지만 **로그인이 되지 않습니다**.
- `LICENSE_HOST` 는 라이선스를 발급할 때 정한 host 와 똑같이 적거나, 비워 두면 host 검사를 하지 않습니다(서명·만료·인원은 그대로 검사, 13-2). 비워 두면 `setup.sh` 가 라이선스 값이 비었다고 물으니 `y` 로 계속합니다.
- 켠 뒤에 `.env` 를 고쳤으면 설치 폴더에서 `sudo bash setup.sh`(폐쇄망 `--offline`)로 다시 켭니다.
- 방화벽에서 80 을 엽니다: `sudo ufw allow 80/tcp`(Ubuntu, `sudo ufw status` 가 active 일 때) / `sudo firewall-cmd --permanent --add-service=http && sudo firewall-cmd --reload`(CentOS 계열).
- 80·443 을 예전 `leave-web` 등 다른 컨테이너가 잡고 있으면 새 `leave-web` 이 켜지지 않습니다(4-3 의 6)).
- 브라우저에서 `http://<서버 IP>` 를 열고 처음 로그인합니다(9장). 주소에 `http://` 까지 적습니다(80 이라 포트는 붙이지 않음). 브라우저가 `https://` 로 바꾸면 열리지 않습니다.
- 안 열리면 어디서 막히는지 나눠 봅니다.
  ```bash
  # [서버] 서버 안에서 열리는지 (HTTP/1.1 200 이면 앱은 정상)
  curl -I http://localhost
  ```
  ```powershell
  # [PC] PowerShell: 서버 80 포트에 닿는지 (TcpTestSucceeded : False 면 방화벽·망 문제)
  Test-NetConnection <서버 IP> -Port 80
  ```

---

## 5. 압축 풀기 (서버에서)

```bash
# [서버] 압축본이 있는 폴더에서 (어디에 풀지는 4-4)
tar xzf annual-leave-deploy.tar.gz
cd annual-leave
ls        # docker-compose.prod.yml, backend, frontend 등이 보이면 OK
```

---

## 6. 환경설정 (`.env` + 비밀정보 시크릿)

> 비밀번호·키(DB 비밀번호, 메일 비밀번호, 공휴일 키, 마스터 키)는 **`.env` 가 아니라 Docker secret 파일**(`secrets/`)로 관리합니다. 그중 **마스터 키만 평문**이고, 나머지와 `.env` 의 DB 이름·사용자·메일 계정·발신 주소는 **암호문 `ENC(…)`** 로 둡니다(2026-11-12). `setup.sh` 가 평문을 받아 암호문으로 바꿔 넣고, 앱이 켜질 때 마스터 키로 풉니다(6-2, 6-3).

### 6-1. `.env` 만들기
`.env` 는 `install.sh`(1단계)가 스크립트 안에 든 틀로 **직접 만듭니다**(2026-11-12. 예전의 `.env.prod.example` 복사는 없어졌습니다). 줄마다 무엇인지·기본값·모드 A/B 가 한국어로 적혀 있습니다. `.env` 가 이미 있으면 `install.sh` 는 덮어쓰지 않습니다. 권한은 644(root 소유)이므로 `sudo` 로 고칩니다.
```bash
# [서버] 설치 폴더(4-4, 예: /home/annual-leave/annual-leave) 안에서
sudo nano .env
```
`install.sh` 가 만드는 변수와 기본값:

| 변수 | 의미 | 처음 값 |
|------|------|--------|
| `SITE_ADDRESS` | 웹 서버(Caddy)가 받을 주소. 모드 A 는 도메인, 모드 B 는 `:80` | `leave.example.com`(고침) |
| `APP_ORIGIN` | 브라우저에 입력하는 주소(`https://`·`http://` 포함). 메일 속 링크·허용 출처(CORS) 기준 | `https://leave.example.com`(고침) |
| `SESSION_COOKIE_SECURE` | 로그인 쿠키를 HTTPS 에서만 보낼지. 모드 B 는 `false` | `true` |
| `POSTGRES_DB`·`POSTGRES_USER` | DB 이름·사용자. **DB 를 처음 만들기 전에만** 바꿀 수 있고, 그 뒤엔 `setup.sh` 가 `ENC(…)` 로 바꿔 둠 | `annual_leave`·`leave` |
| `LICENSE_KEY`·`LICENSE_HOST` | 발급받은 라이선스와 설치처(13-2). 비면 모든 기능이 막힘 | (빈 값, 꼭 넣음) |
| `MAIL_HOST`·`MAIL_PORT`·`MAIL_AUTH`·`MAIL_STARTTLS`·`MAIL_STARTTLS_REQUIRED` | 메일 서버(6-1-1) | `smtp.gmail.com`·`587`·`true`·`true`·`true` |
| `MAIL_USERNAME`·`MAIL_FROM` | 메일 계정·발신 주소. **비워 둡니다.** `setup.sh` 가 메일 비밀번호·공휴일 키와 함께 물어 `ENC(…)` 로 넣음(6-2) | (빈 값) |
| `BACKUP_DIR` | 백업 폴더. 비우면 설치 폴더 안 `backups/`(13장). 바꾸면 다음 `setup.sh` 때 준비됨 | (빈 값) |

모드 A (도메인 + HTTPS):
```ini
SITE_ADDRESS=leave.회사.com
APP_ORIGIN=https://leave.회사.com
SESSION_COOKIE_SECURE=true
LICENSE_KEY=<발급받은 라이선스 문자열>
LICENSE_HOST=leave.회사.com
```
모드 B (서버 IP + HTTP):
```ini
SITE_ADDRESS=:80
APP_ORIGIN=http://<서버_공인_IP>
SESSION_COOKIE_SECURE=false
LICENSE_KEY=<발급받은 라이선스 문자열>
LICENSE_HOST=<라이선스 발급 host>
```
> 모드 B(HTTP)로 운영할 때는 `SESSION_COOKIE_SECURE=false` 로 바꿔야 로그인됩니다(`true` 면 HTTP 에서 로그인 쿠키가 오가지 않음).
>
> `POSTGRES_DB`·`POSTGRES_USER` 는 **첫 설치 전**에만 평문으로 고칩니다(그대로 두면 `annual_leave`·`leave`). `setup.sh` 가 이 이름으로 DB 를 만든 뒤 두 줄을 `ENC(…)` 로 바꿔 둡니다(6-4). 그 뒤에는 손으로 고치지 않습니다. DB 안의 이름·사용자는 처음 만들 때 정해져 `.env` 만 바꾸면 접속하지 못합니다.
>
> `.env` 를 Windows 에서 고쳐 올려도(줄 끝 CRLF) `install.sh`·`setup.sh` 는 값 끝의 CR 을 지우고 읽습니다(재점검 E1). `install.sh` 가 만드는 `.env` 는 LF 입니다.
>
> `install.sh`·`setup.sh` 는 `.env` 를 docker compose 와 같은 규칙으로 읽습니다(재점검 N7): 따옴표 없는 값은 앞뒤 공백을 지우고 ` #`(공백 다음 `#`)부터는 주석으로 버립니다(`값#글자` 의 `#` 은 값). `"…"`·`'…'` 값은 닫는 따옴표까지입니다. 그래도 값 줄 끝에는 설명을 붙이지 말고 줄 위에 쓰세요(`\` 이스케이프·`$변수` 풀기는 스크립트가 따라 하지 않음).
> `BACKUP_DIR` 에 공백·`#`·`$`·따옴표·`\`·`:` 가 들어 있으면 두 스크립트가 아무것도 바꾸지 않고 멈춥니다(compose 가 다르게 읽거나 볼륨 설정이 깨짐).
>
> 세션 유지 시간(`SESSION_TIMEOUT`, 기본 10분)은 지금 `docker-compose.prod.yml` 이 앱에 넘기지 않아 `.env` 에 적어도 쓰이지 않습니다.

저장: `Ctrl+O` → `Enter` → `Ctrl+X`. 고친 뒤 `sudo bash setup.sh` 를 실행합니다(4장 간편 설치 2단계).

> 설치 뒤 `.env` 를 바꿨다면 `docker compose -f docker-compose.prod.yml up -d` 로 다시 띄웁니다. 바뀐 값을 쓰는 컨테이너만 새로 만들어집니다. `restart` 는 컨테이너를 새로 만들지 않아 `.env` 의 새 값을 읽지 않습니다.

### 6-1-1. 메일(SMTP) 설정
백엔드는 회사 SMTP 로 계정 메일(계정 생성 시 임시 비밀번호, 비밀번호 재설정 링크), 휴가 알림 메일 등을 보냅니다. 트랜잭션 커밋 후 비동기로 발송하며, 발송이 실패해도 API 는 정상 응답하고 백엔드 로그와 이벤트 로그("메일 발송")에 실패만 남깁니다(메일 본문의 임시 비밀번호·토큰은 로그에 남기지 않음). 예외로 엑셀 내보내기(리포트·사용자 엑셀)의 파일 비밀번호 메일은 바로 보내고, 실패하면 화면에 오류가 뜨며 파일도 내려가지 않습니다. `install.sh` 가 만든 `.env` 에 아래 항목이 들어 있습니다(줄을 지우면 `docker-compose.prod.yml` 의 기본값).

| 변수 | 의미 | 기본값 |
|------|------|--------|
| `MAIL_HOST` | SMTP 서버 주소. 회사가 Google(Gmail·Google Workspace) 메일을 쓰면 그대로 두고, 다른 메일 서비스면 그 주소로 바꾼다 | `smtp.gmail.com` |
| `MAIL_PORT` | SMTP 포트 | `587` |
| `MAIL_USERNAME` | SMTP 계정. `.env` 에는 비워 두고 `setup.sh` 가 `ENC(…)` 로 넣는다(6-2) | (빈 값) |
| `MAIL_AUTH` | SMTP 인증 사용 여부 | `true` |
| `MAIL_STARTTLS` | STARTTLS 사용 여부 | `true` |
| `MAIL_STARTTLS_REQUIRED` | STARTTLS 를 꼭 써야 하는지. `true` 면 암호화가 안 될 때 평문으로 보내지 않고 발송 실패로 둔다. `MAIL_STARTTLS` 를 `false` 로 바꿀 때는 이것도 `false` 로 적는다(그대로 두면 메일이 나가지 않는다) | `true` |
| `MAIL_FROM` | 발신 주소. `.env` 에는 비워 두고 `setup.sh` 가 `ENC(…)` 로 넣는다(6-2). 비어 있으면 기본값 | `no-reply@mlsoft.com` |

- `MAIL_USERNAME`·`MAIL_FROM`·SMTP 비밀번호는 `setup.sh` 가 처음 실행될 때 비어 있으면 넣을지 묻고, 나중에는 `sudo bash setup.sh encrypt-config` 로 평문을 입력해 암호문으로 넣습니다(6-2). `.env` 에 평문으로 적어도 앱은 그대로 읽고, `setup.sh` 를 다시 실행하면 암호문으로 바꿀지 묻습니다.
- SMTP 비밀번호는 `.env` 가 아니라 Docker secret `secrets/mail_password` 로 관리합니다(6-2 참고).
- SMTP 설정이 틀리면 발송이 실패하고 백엔드 로그에 "발송 실패"가 남습니다(API 는 정상 동작). 계정 생성·비밀번호 재설정·엑셀 내보내기에 메일이 필요하므로 운영 시 SMTP 설정은 필수입니다.
- `MAIL_FROM` 은 회사 SMTP 가 허용하는 발신 주소로 지정하세요(Gmail 처럼 SMTP 계정과 같은 주소만 허용하는 메일 서버도 있습니다).
- **`MAIL_FROM` 을 비우면 `MAIL_USERNAME` 이 아니라 기본값 `no-reply@mlsoft.com` 이 발신 주소가 됩니다.** 계정으로 로그인해 보내는 보통의 경우에는 **`MAIL_FROM` 에 `MAIL_USERNAME` 과 같은 주소**를 넣습니다. 발송 전용 계정(예: `no-reply@회사.com` 이 실제로 로그인되는 계정)을 쓰면 계정·발신 주소를 둘 다 그 주소로 넣으면 됩니다.
  - Gmail(Google Workspace 포함): 발신 주소가 로그인 계정과 다르면 Gmail 이 로그인 계정 주소로 바꿔 보냅니다(Gmail 설정의 "다른 주소에서 메일 보내기"로 인증한 주소만 예외). 비밀번호는 계정 비밀번호가 아니라 2단계 인증을 켠 뒤 `https://myaccount.google.com/apppasswords` 에서 만든 **앱 비밀번호 16자리를 띄어쓰기 없이** 넣습니다. 계정 비밀번호를 넣으면 로그에 `MailAuthenticationException` 으로 "메일 발송 실패"가 남습니다.
  - 회사 메일 서버: 로그인 계정과 다른 발신 주소를 거절하는 곳이 있습니다(Office 365 등). 그 주소로 보내도 되는지 메일 담당자에게 확인합니다.
  - 로그인 없이 받아 주는 사내 릴레이(보통 25번 포트): `MAIL_USERNAME`·메일 비밀번호는 비우고 `MAIL_FROM` 만 회사가 허용한 주소로 넣습니다.
- 메일 설정을 바꾼 뒤에는 backend 를 다시 만들어야 새 값을 읽습니다(`docker compose -f docker-compose.prod.yml up -d --force-recreate backend`). 다시 만든 직후 1~2분은 켜지는 중이라 화면·메일 링크가 응답하지 않을 수 있으니 `ps` 에서 `(healthy)` 를 본 뒤 씁니다.
- 회사 SMTP 가 STARTTLS 를 지원하는지 배포 전에 메일 담당자에게 확인하세요. 지원하지 않으면 STARTTLS 를 "꼭" 쓰게 되어 있어 메일이 나가지 않고 로그에 "발송 실패"가 남습니다. 그때만 `MAIL_STARTTLS_REQUIRED=false` 로 두고(평문 전송) 담당자와 상의하세요.
- 메일 속 링크는 `.env` 의 `APP_ORIGIN` 주소 기준으로 만들어집니다.

### 6-1-2. 공휴일 API 설정
공공데이터포털 한국천문연구원 특일 정보 API(`getRestDeInfo`)로 공휴일을 `holidays` 테이블에 동기화합니다.
- 공공데이터포털에서 발급받은 **Decoding 키**를 사용하세요(Encoding 키를 넣으면 이중 인코딩 오류가 납니다).
- 키는 `.env` 가 아니라 Docker secret `secrets/holiday_api_key` 에 암호문(`ENC(…)`)으로 둡니다. 넣기·바꾸기는 `sudo bash setup.sh encrypt-config`(6-2 참고).
- 매일 00:10(Asia/Seoul)에 올해·내년 공휴일을 자동 동기화하며, 관리자 화면 **시스템 설정 > 공휴일** 탭에서 연도별 조회와 수동 **동기화**도 할 수 있습니다.
- 배치 순서(Asia/Seoul): 00:10 공휴일 동기화(매일) → 01:00 연차 부여·재계산(매일, 기본값. 시스템 설정 › 연차 정책 탭에서 시각을 바꿀 수 있음. 새 연차 기간이 시작된 직원은 이때 지난 기간 남은 연차는 소멸, 당겨쓴 연차는 새 기간에서 차감) → 09:00 연차 촉진 자동 발송(시스템 설정 › 촉진 · 미사용 › 자동 설정에서 켰을 때만). 공휴일이 먼저 들어간 뒤 부여가 돌도록 시각을 나눴습니다. 1월 1일 일괄 부여는 따로 없습니다.
- 올해 공휴일이 하나도 없으면 앱이 시작할 때도 한 번 동기화합니다. 키가 비어 있으면 올해 고정 양력 공휴일 8일 중 빠진 날짜가 있을 때도 시작할 때 채웁니다. 키가 있고 올해 공휴일이 이미 있으면 시작할 때 API 를 부르지 않습니다(00:10 에 받음).
- 새 공휴일이 이미 신청된 휴가 기간에 걸리면 차감 일수를 자동 재계산해 잔액을 환원하고 직원에게 알립니다(기간 전체가 공휴일이면 자동 취소).
- API 를 쓸 수 없을 때(키가 비어 있거나 API 호출이 실패할 때)는 앱 시작 때와 00:10 에 날짜가 고정된 양력 공휴일 8일(신정·삼일절·어린이날·현충일·광복절·개천절·한글날·크리스마스) 중 그해에 빠진 날짜만 채웁니다. 설날 등 다른 공휴일이 이미 있어도 채우고, 이미 있는 날짜는 다시 넣거나 이름을 바꾸지 않습니다. 음력 공휴일·대체공휴일·임시공휴일은 들어가지 않습니다(4-1 폐쇄망 참고). 나중에 API 가 되면 다음 동기화가 빠진 공휴일을 더합니다.
- 키가 비어 있고 올해 고정 공휴일 8일이 모두 있으면 동기화하지 않고(경고 로그, 자동화 탭 "건너뜀(올해 고정 공휴일은 모두 있음)") 기존 `holidays` 데이터만 사용합니다.

### 6-2. 비밀정보(시크릿) — 마스터 키 · DB 비밀번호 · SMTP 비밀번호 · 공휴일 API 키
`install.sh`·`setup.sh` 를 쓰면 `secrets/` 폴더와 파일 4개가 **자동으로** 생깁니다.

| 파일 | 내용 | 만드는 때 |
|------|------|-----------|
| `master_key` | **마스터 키**(16진수 64자리, 평문). 개인정보 칸과 모든 `ENC(…)` 설정값을 연다 | `install.sh` 처음 실행 때 무작위. 예전 `data_key` 가 있으면 같은 값을 복사(`setup.sh` 도 실행할 때마다 확인) |
| `db_password` | DB 비밀번호(`ENC`) | `setup.sh` 가 DB 를 처음 만들 때 무작위(6-4) |
| `mail_password` | SMTP 비밀번호(`ENC`) | 빈 파일. `encrypt-config` 로 넣음 |
| `holiday_api_key` | 공공데이터포털 Decoding 키(`ENC`) | 빈 파일. `encrypt-config` 로 넣음 |

**값 넣기·바꾸기** (`annual-leave` 폴더에서. 처음 넣을 때와 바꿀 때 같음):
```bash
# 1) 평문을 입력하면 암호문(ENC)으로 저장된다. 비밀번호·키는 입력이 화면에 보이지 않는다. 엔터만 누르면 그대로 둔다
sudo bash setup.sh encrypt-config      # MAIL_USERNAME, MAIL_FROM(.env), 메일 비밀번호, 공휴일 키(secrets/)
#    값은 따옴표 없이 그대로 입력(따옴표도 값이 됨). 특수문자도 그대로. 메일 서버가 없으면 엔터로 넘김
# 2) 백엔드를 다시 만든다(앱은 켜질 때만 읽는다. .env 를 바꿨으면 restart 로는 새 값을 읽지 않는다)
docker compose -f docker-compose.prod.yml up -d --force-recreate backend
```
- 평문은 명령 인자가 아니라 표준 입력으로 도구에 넘어가므로 셸 기록(`~/.bash_history`)·프로세스 목록에 남지 않습니다. 도구 컨테이너는 `--log-driver none` 으로 돌아 `decrypt-config` 가 보여 주는 평문도 서버 로그(journald·syslog)에 남지 않습니다(재점검 E3).
- 입력한 값은 **앞뒤 공백까지 그대로** 저장됩니다(재점검 E6). 복사해 붙일 때 공백이 딸려 들어가지 않게 주의하세요. 엔터만 누르면 지금 값을 그대로 둡니다.
- 서버에 자바가 없으므로 도구는 백엔드 이미지 안의 `app.jar` 로 돕니다(`docker run --entrypoint java … annual-leave-backend`). 폐쇄망이면 `encrypt-config --offline`.
- 아직 한 번도 켜지 않았다면 2) 대신 7장 명령으로 켭니다.
- 평문을 파일·`.env` 에 직접 적어도 앱은 그대로 읽습니다(`ENC(` 로 시작하지 않으면 평문). `setup.sh` 를 다시 실행하면 평문으로 남은 값을 찾아 암호문으로 바꿀지 묻습니다.

**자바가 있는 PC 에서 직접 암호화하기**(서버에 올릴 값을 미리 만들 때. 서버의 `master_key` 와 같은 키 파일이 필요):
```bash
printf '%s' '평문 값' | java -Dloader.main=com.company.leave.common.crypto.ConfigCipherTool -cp app.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher encrypt --key-file master_key
# → ENC(v1:...) 한 줄. 이 방법은 평문이 셸 기록에 남으니 기록을 지우거나 encrypt-config 를 쓴다
```

- 값은 `secrets/` 파일 안에만 있고 컨테이너 내부 `/run/secrets/` 로만 주입됩니다(모두 backend 만. postgres 에는 넘기지 않습니다, 6-4).
- `secrets/` 는 git·백업 공유에서 제외하세요. 권한은 폴더 700·파일 644(컨테이너 비-root 사용자 읽기용, 폴더 700 이 보호).
- `db_password` 는 파일만 바꾸면 안 됩니다. postgres 는 DB 를 처음 만들 때만 비밀번호를 정하므로, 파일만 바꾸면 앱이 DB 에 접속하지 못합니다. 바꿔야 하면 DB 안의 비밀번호(`ALTER USER`)도 같이 바꾸고, 새 값을 암호문으로 넣습니다(자바 PC 의 도구로 만든 `ENC` 를 파일에 저장).
- **`secrets/master_key` 는 사본을 서버 밖 안전한 곳에 따로 보관하세요.** DB 의 이메일·이름·전화번호·각종 사유·알림·일정 제목·이벤트 로그와 `ENC` 설정값이 이 키로 암호화됩니다. 키를 잃으면 DB 와 백업의 그 칸, `.env`·`secrets/` 의 설정값을 영영 풀 수 없습니다. 백업 파일은 따로 암호화하지 않으므로 옛 백업도 그때의 키로만 풀립니다.
- `master_key` 가 없거나 16진수 64자리가 아니면 백엔드가 켜지지 않습니다(로그에 "개인정보 암호화 키(app.crypto.key)가 없습니다" 또는 "암호화된 설정(ENC)이 있는데 마스터 키 … 가 없습니다. 설정: …"). **키를 바꾸지 마세요.** 바꾸면 저장된 데이터와 설정값을 읽지 못합니다. 키 교체 기능은 아직 없습니다.
- **이름 변경(2026-11-12):** 예전 이름은 `data_key` 입니다. `setup.sh`(와 `install.sh`)를 실행하면 `data_key` 와 **같은 값**으로 `master_key` 를 만들고 `data_key` 는 그대로 둡니다(지우지 마세요). 새 `docker-compose.prod.yml` 은 `master_key` 파일을 요구하므로, 예전 설치를 올릴 때는 새 패키지를 푼 뒤 `setup.sh` 로 켭니다(12장). 앱은 `master_key` 가 없으면 `data_key` 를 읽습니다.
- **키가 없을 때 새로 만드는 조건(2026-11-12):** `install.sh`·`setup.sh` 는 `master_key`·`data_key` 가 모두 없으면 무작위 키를 새로 만듭니다. DB 볼륨(`annual-leave_pgdata`)이 이미 있으면 먼저 안을 읽기 전용으로 봅니다. **초기화된 DB(`PG_VERSION` 있음)가 들어 있으면** 새 키로는 그 DB 를 풀 수 없으므로 멈춥니다(예전 설치가 남은 경우는 4-3). 빈 볼륨이나 반쯤 만들어진 볼륨이면 데이터가 없으므로 새 키를 만듭니다. 안을 확인하지 못하면(postgres 이미지가 없음 등) 멈추고 확인 방법을 보여 줍니다.
- 처음 켤 때 마이그레이션 V34 가 기존 데이터를 암호화하고 로그인 세션을 지웁니다. 모든 사용자가 다시 로그인합니다.

### 6-3. 설정값 암호화(ENC) 방식과 보관
- **모양:** `ENC(v1:Base64)`. 마스터 키에서 설정 전용 키를 따로 뽑아(개인정보 칸 키와 다름) AES-256-GCM 으로 암호화합니다. 같은 값도 매번 다른 암호문이 됩니다. `v1:` 은 키 버전입니다.
- **대상:** `.env` 의 `POSTGRES_DB`·`POSTGRES_USER`·`MAIL_USERNAME`·`MAIL_FROM`, `secrets/` 의 `db_password`·`mail_password`·`holiday_api_key`. 접속 주소·포트·라이선스 등 나머지 `.env` 값은 평문입니다.
- **앱이 켜질 때** 환경변수·secret 파일·설정 파일 어디서 왔든 `ENC(` 로 시작하는 값을 마스터 키로 풉니다. 풀지 못하면(키가 다름, 값이 잘림·바뀜) 켜지지 않고 로그에 **설정 이름만** 남깁니다. 예: `설정 'MAIL_FROM'(systemEnvironment)의 암호화 값(ENC)을 풀지 못했습니다: 암호문을 풀지 못했습니다(키가 다르거나 값이 바뀌었습니다)`. 값은 로그에 남지 않습니다.
- **값 확인(운영자용):** `sudo bash setup.sh decrypt-config 이름` — 이름은 `POSTGRES_DB` `POSTGRES_USER` `MAIL_USERNAME` `MAIL_FROM` `db_password` `mail_password` `holiday_api_key`. **화면에 평문이 나옵니다.** 주변과 화면 기록·공유에 주의하세요.
- **보관:** 평문으로 남는 것은 `secrets/master_key` 하나이고, 폴더를 root 만 들어갈 수 있게(700) 잠급니다. 회사 키 관리 방식(sdpKeyStore)을 들이기 전까지 쓰는 임시 방식입니다. 예전 암호화 보관 스크립트(`secrets-encrypt.sh`·`secrets-decrypt.sh`)는 2026-11-10 에 지웠습니다.
- 서버 root 는 `master_key` 를 읽을 수 있어 `ENC` 값도 풀 수 있습니다. `ENC` 는 `.env`·`secrets/` 만 따로 새거나(복사·백업·화면 공유) 사람이 볼 때를 막습니다. 서버 보안(디스크 암호화 등)은 [SECURITY.md](../security/SECURITY.md) 를 참고하세요.
- 규칙: [설정값 암호화 결정](../decisions/2026-11-12-config-encryption.md).

### 6-4. DB 처음 만들기 · DB 볼륨 다시 만들기
postgres 공식 이미지는 DB 이름·사용자·비밀번호(`POSTGRES_DB`·`POSTGRES_USER`·`POSTGRES_PASSWORD`)를 **데이터 폴더가 비어 있을 때 처음 한 번만** 쓰고, `ENC` 암호문은 풀 수 없습니다. 그래서 `docker-compose.prod.yml` 은 postgres 에 이 값들을 넘기지 않고, 처음 만들기는 `setup.sh` 가 합니다.

- **첫 설치:** `setup.sh` 가 DB 볼륨(`annual-leave_pgdata`)이 없으면 `.env` 의 평문 이름·사용자(없으면 `annual_leave`·`leave`)와 무작위 비밀번호로 postgres 를 한 번 띄워 DB 를 만듭니다. 평문은 root 만 읽는 임시 파일(`secrets/.init.*`, 600)로만 넘기고, 끝나면 임시 파일을 지웁니다.
  - 세 값의 암호문은 **DB 를 만들기 전에** `.env`·`secrets/db_password` 에 먼저 적습니다(재점검 E4). 도중에 끊겨도 다시 실행하면 적어 둔 같은 이름·사용자·비밀번호를 씁니다. 이미 `ENC(…)` 인 값은 그대로 풀어 씁니다.
  - 임시 postgres 컨테이너의 로그는 서버 기본 로그 드라이버(journald·syslog 일 수 있음)가 아니라 컨테이너와 함께 지워지는 json-file 로 둡니다(재점검 E3).
  - 볼륨이 이미 있으면 "있으니 건너뛰기"가 아니라 안을 봅니다(재점검 E4): 초기화가 끝났으면(`PG_VERSION` 있음) 건너뛰고, 비어 있으면(DB 를 만들기 전에 켜 본 경우) 그 볼륨에 만들고, **반쯤 만들어졌으면 아무것도 지우지 않고 멈춥니다.** 데이터가 없는 새 설치라면 안내대로 `sudo docker compose -f docker-compose.prod.yml rm -sf postgres && sudo docker volume rm annual-leave_pgdata` 뒤 `sudo bash setup.sh init-db`.
  - 한계: `PG_VERSION` 은 postgres 초기화의 앞부분(initdb)에서 생기므로, 그 뒤 DB·사용자를 만드는 중에 끊긴 볼륨은 "초기화됨"으로 보입니다. 이때는 앱이 DB 에 접속하지 못하니 위처럼 볼륨을 지우고 `init-db` 를 다시 합니다.
- 볼륨이 빈 채로 `docker compose … up -d` 를 하면 postgres 가 `Database is uninitialized and superuser password is not specified` 로 멈춥니다(암호문으로 DB 를 만들지 않게 일부러 그렇게 둠). 그때는 아래처럼 `init-db` 를 실행합니다.
- **볼륨을 다시 만들 때(재설치·볼륨 손상·DB 를 통째로 새로 시작):**
  ```bash
  # 0) 데이터를 살릴 백업이 있는지 먼저 확인(13장). 볼륨을 지우면 DB 안의 모든 데이터가 사라집니다
  docker compose -f docker-compose.prod.yml stop web backend postgres
  docker compose -f docker-compose.prod.yml rm -f postgres
  docker volume rm annual-leave_pgdata
  # 1) 같은 DB 이름·사용자·비밀번호로 빈 DB 를 다시 만든다(.env·secrets 의 ENC 를 풀어 씀. 폐쇄망이면 --offline)
  sudo bash setup.sh init-db
  # 2) 켜기 → 빈 DB 면 앱이 표를 만든다(Flyway). 데이터를 되돌리려면 13장 "서버에서 직접 복원"
  docker compose -f docker-compose.prod.yml up -d
  ```
  - `secrets/master_key` 는 그대로 둡니다. 복원할 백업은 같은 마스터 키로 만든 것이어야 개인정보 칸을 읽을 수 있습니다.
  - `.env` 의 `POSTGRES_DB`·`POSTGRES_USER` 를 바꾸고 싶으면 1) 전에 평문으로 고쳐 적습니다. `init-db` 가 그 이름으로 만들고 다시 암호문으로 바꿉니다.

---

## 7. 실행 (이 한 줄이 상자 3개를 모두 띄움)

```bash
docker compose -f docker-compose.prod.yml up -d --build
```
- **처음에는** `setup.sh` 가 DB 를 만든 뒤에 켭니다(6-4. 마지막에 켤지 물을 때 `y`). DB 볼륨이 없는 채로 이 명령만 쓰면 postgres 가 멈춥니다.
- 백엔드는 미리 빌드된 jar를 실행하므로 빠릅니다(서버 컴파일 없음).
- 상태 확인:
```bash
docker compose -f docker-compose.prod.yml ps      # 3개 모두 Up 이면 성공
```

---

## 8. 동작 확인

- **모드 A**: 브라우저에서 `https://leave.회사.com` (자물쇠 확인)
  - 인증서 발급 로그: `docker compose -f docker-compose.prod.yml logs -f web` → `certificate obtained` 류 메시지
- **모드 B**: 브라우저에서 `http://<서버IP>`

백엔드 기동 확인:
```bash
docker compose -f docker-compose.prod.yml logs backend | grep "Started LeaveManagementApplication"
```

---

## 9. 최초 로그인 & 초기 설정

관리 전용 계정(시스템 관리자)은 직원이 아니며, 처음 설치하면 DB 를 만드는 단계(마이그레이션 V1)가 아래 계정과 최상위 부서 **"전체"** 를 함께 만듭니다. 처음 아이디·비밀번호는 모든 설치가 같습니다.

```
아이디: admin
비밀번호: admin1234!
```
1. **처음 로그인하면 아이디와 비밀번호를 함께 바꾸는 창이 뜹니다.** 바꾸기 전에는 다른 기능을 쓸 수 없습니다(로컬·운영 모두, 2026-11-12).
   - 현재 비밀번호(`admin1234!`), **새 아이디**, 새 비밀번호, 새 비밀번호 확인을 입력하고 **변경하고 다시 로그인** 을 누릅니다.
   - 새 아이디: `admin`(대소문자·앞뒤 공백 무시)은 쓸 수 없고, `@` 도 쓸 수 없으며(메일 주소 모양 금지), 다른 사용자가 쓰는 아이디와 겹치면 안 됩니다. 255자까지.
   - 새 비밀번호: 평소 비밀번호 규칙을 따르고, 현재 비밀번호와 달라야 하며, 새 아이디를 담을 수 없습니다.
   - 바꾸면 그 계정의 모든 로그인이 끝나고 로그인 화면으로 갑니다. **다음부터는 새 아이디로 로그인**합니다. 바꾼 아이디는 사용자 관리에서도 다시 바꿀 수 없으니 정확히 적어 두세요.
2. 관리 전용 계정은 직원처럼 휴가를 쓸 수 있지만 리포트 엑셀·사용자 엑셀 내보내기·라이선스 인원 수에서는 빠지고, 퇴사 처리·역할 변경은 할 수 없습니다. 아이디에 `@` 를 쓸 수 없어 메일 주소가 없는 계정이므로 비밀번호 재설정 메일을 받을 수 없습니다. 비밀번호를 따로 안전하게 보관하세요. 비밀번호는 그 뒤 메뉴 **개인 설정 › 비밀번호** 에서 바꿉니다.
3. 부서 → 사용자 등록 순으로 시작(최상위 부서 "전체" 는 이미 있으니 이름을 회사 이름으로 바꿔도 됩니다)
   - 사용자 등록 시 서버가 임시 비밀번호를 생성해 **계정 생성 메일로만** 발송합니다(관리자는 값을 볼 수 없음, SMTP 설정 필수 — 6-1-1). 사용자는 첫 로그인 때 비밀번호를 변경해야 합니다.
4. 최초 기동 시 기본 정책·휴가종류(7종)·경조사/공가 규정이 자동 시드됩니다. 공휴일은 공휴일 API 키가 있으면 API 로 올해·내년을 받아 오고, 키가 없거나 API 가 실패하면 올해의 고정 양력 공휴일 8일만 넣습니다(6-1-2, 4-1). 장기근속 포상 규칙은 넣지 않으니 필요하면 **시스템 설정 > 포상 · 경조사 · 공가** 탭에서 등록합니다
5. 비밀번호를 잊은 경우: 로그인 화면의 **"비밀번호 찾기"** 를 쓰거나, 관리자가 사용자 관리에서 **재설정 메일 발송**을 실행합니다(재설정 링크는 30분 유효·1회용).

> 처음 아이디·비밀번호는 고정값(`admin` / `admin1234!`)이라 누구나 압니다. 설치가 끝나면 다른 사람보다 먼저 바로 로그인해 바꾸세요. 예전의 `APP_ADMIN_INITIAL_PASSWORD`(초기 비밀번호 지정) 설정은 2026-11-12 에 없어졌습니다. 규칙: [처음 관리 계정 결정](../decisions/2026-11-12-initial-admin-account.md).
> 이 변경 전(2026-11-12 전)에 만든 백업은 복원할 수 없습니다(DB 기준 구조 V1 이 바뀜). 화면 복원은 복원 전 확인에서 거절하고 DB 를 건드리지 않습니다(13장 "화면에서 백업"의 화면에서 복원).

---

## 10. 운영 명령

```bash
# 상태 / 로그
docker compose -f docker-compose.prod.yml ps
docker compose -f docker-compose.prod.yml logs -f backend
docker compose -f docker-compose.prod.yml logs -f web

# 중지 / 시작 / 재시작
docker compose -f docker-compose.prod.yml stop
docker compose -f docker-compose.prod.yml start
docker compose -f docker-compose.prod.yml restart web
```

---

## 11. 나중에 HTTP → HTTPS 전환 (도메인 생겼을 때)

1. 도메인 A레코드 → 서버 IP 설정(2장)
2. `.env` 세 줄 변경(모드 B 에서 `false` 로 둔 `SESSION_COOKIE_SECURE` 는 `true` 로. 줄을 지워도 기본값 `true`):
   ```ini
   SITE_ADDRESS=leave.회사.com
   APP_ORIGIN=https://leave.회사.com
   SESSION_COOKIE_SECURE=true
   ```
3. 재기동:
   ```bash
   docker compose -f docker-compose.prod.yml up -d
   docker compose -f docker-compose.prod.yml restart web
   ```
   → Caddy가 인증서를 자동 발급하고 HTTPS로 전환됩니다. **데이터는 그대로 유지**됩니다.

---

## 12. 새 버전 재배포 (코드 수정했을 때)

새 `app.jar`(화면 + 백엔드 + 라이선스)로 바꿉니다. DB 데이터·`.env`·`secrets/`·`backups/` 는 그대로 두고 프로그램만 바꿉니다. 인터넷이 안 되는 서버는 12-1 을 따릅니다.

**준비물:** 4-0 에서 만든 `annual-leave-deploy.tar.gz` (폐쇄망이면 `annual-leave-images.tar` 도). PC 명령은 4-0 에만 있습니다. 만든 파일을 설치 폴더가 들어 있는 폴더(예: `/home/annual-leave`)로 옮깁니다.

아래 **설치 폴더**는 4-4 의 그 폴더입니다(예: `/home/annual-leave/annual-leave`). 명령의 `/home/annual-leave/annual-leave` 를 실제 설치 폴더로 바꿔 읽습니다. root 로 로그인했다면 `~` 는 `/root` 라서 `~/annual-leave` 가 설치 폴더가 아닐 수 있습니다.

```bash
# [서버] 설치 폴더로 (아래 명령은 모두 이 폴더에서)
cd /home/annual-leave/annual-leave
# 1) 배포 전에 백업: 화면의 시스템 설정 › 백업 › "지금 백업" (DB 까지 되돌려야 할 때 씀)
# 2) 지금 jar 를 따로 챙겨 두기 (되돌릴 때 씀). 설치 폴더 바로 위 폴더에 둔다
cp backend/app.jar ../app.jar.old
# 3) 새 패키지를 설치 폴더의 상위 폴더에 풀기(지금 설치 폴더에 겹쳐 풀림)
sudo tar xzf ../annual-leave-deploy.tar.gz -C ..
# 4) 다시 켜기: setup.sh 가 시크릿·백업 폴더를 다시 맞추고 이미지를 새로 만든 뒤, 마지막에 켤지 묻는다(y → up -d --build)
#    Flyway가 스키마 자동 마이그레이션(데이터 보존)
sudo bash setup.sh
# 5) 확인
docker compose -f docker-compose.prod.yml ps                              # backend 가 (healthy) 인지
docker compose -f docker-compose.prod.yml logs backend | grep -i migrat   # DB 구조가 바뀌었는지
```
> 프론트 화면 수정도 이 한 번의 빌드에 포함됩니다(별도 프론트 배포 불필요).
> 새 버전으로 올릴 때는 `install.sh` 를 다시 실행하지 않습니다(1단계는 새 서버에서 한 번). 4)의 `setup.sh` 만 실행합니다.
> **2026-11-12 전 버전에서 올릴 때:** 4)의 `setup.sh` 가 `secrets/data_key` 와 같은 값으로 `secrets/master_key` 를 만들고(새 compose 가 요구), 평문으로 남은 DB 이름·사용자·비밀번호·메일 값을 암호문으로 바꿀지 묻습니다(6-2, 6-3). `data_key` 는 지우지 않습니다. 단, 2026-11-12 전에 만든 DB 는 새 버전이 켜지지 않습니다(4-3 의 2)).
> **백업 폴더 기본 위치가 바뀌었습니다(2026-11-12):** 예전 기본 `/var/backups/annual-leave` → 설치 폴더 안 `backups/`. 예전 설치를 올릴 때 `.env` 에 `BACKUP_DIR` 이 없으면 새 버전은 설치 폴더 안 `backups/` 를 쓰므로, 화면의 백업 목록에 옛 백업이 보이지 않습니다. 옛 위치를 계속 쓰려면 4) 전에 `.env` 에 `BACKUP_DIR=/var/backups/annual-leave` 를 적고(그 폴더는 이미 uid 10001 소유라 통과), 옮기려면 옛 파일을 `backups/` 로 옮깁니다(설치 폴더에서 `sudo cp -a /var/backups/annual-leave/. backups/`, 4)를 한 번 실행해 폴더를 만든 뒤).
> 압축을 풀면 패키지 안의 파일(app.jar, Dockerfile, Caddyfile, compose 파일, install.sh, setup.sh, install-common.sh, DEPLOY.md)만 덮어씁니다. `.env`·`secrets/`·`backups/` 는 패키지에 없어 그대로 남습니다(`package-deploy.ps1` 이 이 셋이 패키지에 들어가지 않았는지 확인). `docker-compose.prod.yml` 을 직접 고쳐 썼다면 덮어써지므로 다시 고칩니다.

**되돌리기(새 버전에 문제가 있을 때)** — 5)의 로그로 나뉩니다.
- `No migration necessary`(DB 구조가 안 바뀜): 옛 jar 만 되돌리고 다시 켭니다.
  ```bash
  # [서버] 설치 폴더에서
  cp ../app.jar.old backend/app.jar
  docker compose -f docker-compose.prod.yml up -d --build
  ```
- `Successfully applied … migration`(DB 구조가 바뀜): jar 만 되돌리면 옛 버전이 바뀐 DB 를 몰라 켜지지 않거나 저장 때 오류가 납니다. 화면 복원도 쓸 수 없습니다(새 버전 화면에서 복원하면 Flyway 가 DB 를 다시 새 구조로 바꿈). 13장 "앱이 고장 났을 때 서버에서 직접 복원" 으로 1)의 백업을 넣고, 6)에서 옛 jar 로 켭니다.

### 12-1. 폐쇄망 서버 새 버전
서버에서 이미지를 만들 수 없으므로 PC 에서 만든 이미지를 넣고 `--build` 없이 켭니다.

**준비물:** 4-0 ①②③ 으로 새로 만든 `annual-leave-deploy.tar.gz` + `annual-leave-images.tar`. 설치 폴더가 들어 있는 폴더(예: `/home/annual-leave`)로 옮깁니다. 되돌릴 때 쓰도록 옛 `annual-leave-images.tar` 는 이름을 바꿔 보관합니다.

```bash
# [서버] a) 백업: 화면의 시스템 설정 › 백업 › "지금 백업"
# [서버] b) 지금 이미지에 :old 이름표를 붙여 둔다(되돌릴 때 씀). compose 가 만든 이미지 이름은 annual-leave-backend · annual-leave-web, 태그 latest
docker image tag annual-leave-backend:latest annual-leave-backend:old
docker image tag annual-leave-web:latest annual-leave-web:old
# [서버] c) 새 이미지 넣기(같은 이름 :latest 가 새 이미지로 옮겨 감)
cd /home/annual-leave
docker load -i annual-leave-images.tar
docker image ls annual-leave-backend            # latest 의 CREATED 가 4-0 ③ 을 한 시각이고, old 와 IMAGE ID 가 달라야 함
# [서버] d) 새 패키지를 설치 폴더가 들어 있는 폴더에서 풀기(.env·secrets/·backups/ 는 그대로)
tar xzf annual-leave-deploy.tar.gz             # → /home/annual-leave/annual-leave 에 겹쳐 풀림
cd annual-leave
# [서버] e) 다시 켜기(마지막 물음에 y → --build 없이 up -d). install.sh 는 다시 실행하지 않음
bash setup.sh --offline                         # root 가 아니면 sudo bash setup.sh --offline
# [서버] f) 확인
docker compose -f docker-compose.prod.yml ps                              # backend 의 CREATED 가 방금, (healthy) 인지
docker compose -f docker-compose.prod.yml logs backend | grep -i migrat   # DB 구조가 바뀌었는지
```
- **c) 를 빠뜨리면 옛 버전이 그대로 켜집니다.** `setup.sh --offline` 은 같은 이름(`annual-leave-backend`)의 이미지가 있는지만 보므로, 새 이미지를 넣지 않으면 옛 이미지로 아무 경고 없이 켭니다. `docker image ls annual-leave-backend` 의 CREATED 로 꼭 확인합니다.
- backend 가 새로 만들어지지 않고 예전 것 그대로면 `docker compose -p annual-leave -f docker-compose.prod.yml up -d --force-recreate backend web` 으로 다시 만듭니다.
- root 로 로그인했다면 `cd ~`(=`/root`)에서 풀지 않습니다. 설치 폴더가 들어 있는 폴더에서 풉니다(4-4).

**되돌리기(폐쇄망)** — 위 "되돌리기"와 같이 f)의 로그로 나뉩니다.
- `No migration necessary`: `:old` 이름표를 다시 `:latest` 로 붙이고 `--build` 없이 켭니다.
  ```bash
  # [서버] 설치 폴더에서
  docker image tag annual-leave-backend:old annual-leave-backend:latest
  docker image tag annual-leave-web:old annual-leave-web:latest
  docker compose -f docker-compose.prod.yml up -d
  ```
- `Successfully applied … migration`: 이미지만 되돌리면 안 됩니다. 13장 "앱이 고장 났을 때 서버에서 직접 복원" 으로 a)의 백업을 넣고, 그 6)에서 `start` 대신 위 세 줄로 옛 이미지를 켭니다.
- d)에서 compose 파일·Caddyfile 도 새것으로 바뀌었습니다. 새 버전이 이 파일을 바꿨다면 옛 패키지를 같은 방법으로 다시 풀어 함께 되돌립니다.
> 사내 전용 배포라 코드 난독화는 하지 않습니다(2026-10-20 결정, [SECURITY.md](../security/SECURITY.md) 5장). 빌드 작업 `bootJarObf` 는 남아 있지만 최신 코드로 검증하지 않았으니 쓰지 마세요.

---

## 13. 데이터베이스 백업 / 복구

```bash
# 백업 (매일 cron 권장)
docker exec leave-postgres pg_dump -U leave annual_leave | gzip > leave_$(date +%F).sql.gz

# 복구 (빈 DB 에만 쓴다. 데이터가 있는 DB 는 아래 "앱이 고장 났을 때 서버에서 직접 복원")
gunzip -c leave_2026-07-07.sql.gz | docker exec -i leave-postgres psql -U leave -d annual_leave
```
> `leave`·`annual_leave` 는 DB 사용자·이름의 평문입니다. `.env` 에는 암호문이므로 `sudo bash setup.sh decrypt-config POSTGRES_USER` / `POSTGRES_DB` 로 확인해 바꿔 넣습니다(6-3).
> DB 데이터는 도커 볼륨 `pgdata`, 인증서는 `caddy_data` 에 영구 저장됩니다. 볼륨을 지웠으면 6-4 로 빈 DB 를 다시 만든 뒤 복구합니다.
> 백업의 개인정보 칸(이메일·이름·사유 등)은 암호문입니다. 복원하는 서버의 `secrets/master_key`(예전 `data_key`) 가 백업을 만든 서버와 같아야 읽을 수 있습니다(6-2). 키가 다르면 복원은 되지만 개인정보 칸을 읽지 못해 로그인할 수 없습니다.

### 화면에서 백업 (시스템 설정 › 백업)
- 인사관리자·시스템 관리자가 "지금 백업"을 누르면 서버의 백업 폴더에 `annual_leave_날짜_시각_manual.dump` 파일이 생깁니다. 내려받기·삭제·복원은 시스템 관리자만 할 수 있습니다.
- **백업 폴더 기본 위치는 설치 폴더 안 `backups/` 입니다**(2026-11-12. 예전 기본은 `/var/backups/annual-leave`). 설치 폴더가 `/home/annual-leave/annual-leave` 면 `/home/annual-leave/annual-leave/backups`, `/root/annual-leave` 면 `/root/annual-leave/backups`(4-4). `.env` 의 `BACKUP_DIR` 이 비어 있으면 이 위치이고, `install.sh`·`setup.sh` 가 만들어 둡니다.
  - 새 버전 패키지를 풀어도(12장) `backups/` 는 지워지지 않습니다(패키지에 들어 있지 않음).
  - **설치 폴더(`annual-leave`)를 지우면 백업도 함께 사라집니다.** 서버를 다시 설치할 때는 `backups/` 를 먼저 다른 곳에 복사해 두세요.
  - 서버 디스크가 망가지면 서버 안의 백업도 함께 잃습니다. **백업 사본은 서버 밖(다른 서버·NAS·외장 저장소)에도 정기적으로 따로 보관하세요**(예: `scp` 로 `.dump` 와 같은 이름의 `.json` 을 함께 옮김). 사본은 전 직원 정보가 든 파일이므로 접근을 제한합니다.
- 다른 디스크·NAS 에 두려면 `.env` 에 `BACKUP_DIR=/백업/전용/폴더` 를 적고 `sudo bash setup.sh` 를 실행합니다(다시 켤 때부터 그 폴더를 씀). `setup.sh` 는 그 폴더의 주인을 통째로 앱 계정으로 바꾸므로, 아래 경우에는 **아무것도 바꾸지 않고 멈춥니다**(2026-11-10 점검 L11, 2026-11-12 재점검 N1):
  - `/` 로 시작하지 않는 경로, `..`·`.`·`//` 가 든 경로
  - `/`·`/var`·`/home`·`/etc` 같은 시스템 폴더 자체. 링크(심볼릭 링크)로 그런 폴더를 가리켜도 실제 위치로 검사합니다
  - 설치 폴더 자체나 그 상위 폴더(예: `/home`, `/home/annual-leave`), `secrets/` 안 — 설치 폴더나 마스터 키 폴더의 주인이 바뀌기 때문
  - **이미 파일이 든 폴더인데 주인이 앱 계정(uid 10001)이 아닌 곳**(예: Ubuntu 가 시스템 백업을 두는 `/var/backups`, `/var/lib`, `/usr/local`). 안내에 나온 대로 `ls -la` 로 안을 확인하고, 백업 전용 새 폴더를 적거나 `BACKUP_DIR` 을 비웁니다. 예전부터 쓰던 백업 폴더가 맞으면 직접 `sudo chown -R 10001:10001 <폴더>` 한 뒤 다시 실행합니다
- **이 폴더의 주인은 앱 계정(uid 10001)이어야 합니다.** 앱이 컨테이너 안에서 일반 계정으로 돌기 때문에, 주인이 root 이면 "백업 폴더를 만들 수 없습니다(권한 확인)" 오류가 납니다. `install.sh`·`setup.sh` 가 실행할 때마다 자동으로 준비하고(`.env` 에 `BACKUP_DIR` 이 있으면 그 경로), 직접 하려면(`annual-leave` 폴더에서, `BACKUP_DIR` 을 적었다면 그 경로로):
  ```bash
  sudo mkdir -p backups/import
  sudo chown -R 10001:10001 backups
  sudo chmod 700 backups
  ```
- 백업 파일에는 전 직원 정보(비밀번호 해시 포함)가 들어 있습니다. 서버 밖으로 옮길 때 주의하세요.
- 내용 확인: `docker exec leave-backend pg_restore --list /backups/파일이름.dump`
- **자동 백업**: 같은 화면에서 켜고 끄며 실행 시각(cron 6칸: 초 분 시 일 월 요일, 예 `0 0 2 * * *`)·보관 기간(기본 6개월, 이 기간 안의 자동 백업은 모두 남고 더 오래된 것만 지움)을 정합니다. 기본은 매일 02:00. 실패하면 시스템 관리자·인사관리자에게 알림과 메일이 갑니다.
- 백업마다 같은 이름의 `.json`(만든 시각·종류·DB 버전·크기·SHA-256)이 함께 생깁니다. 백업 파일을 옮길 때 같이 옮기세요.
- **화면에서 복원**(시스템 관리자): 목록의 "복원" → 확인 창에서 "복원" 입력. 복원 직전 상태를 `..._pre-restore.dump` 로 먼저 저장하고, 복원하는 동안 다른 사용자에게는 "시스템 점검 중"이 보이며, 끝나면 모든 사용자가 다시 로그인해야 합니다.
  - 2026-11-12 이전에 만든 백업은 복원할 수 없습니다(그날 DB 기준 구조 V1 이 바뀜). 확인 창에서 "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다…"로 거절하고, 복원 전 백업도 만들지 않으며 DB 는 그대로입니다. 백업 안의 DB 구조 기록(Flyway 체크섬)이 지금 앱과 다른 다른 백업도 같은 확인에서 거절합니다.
- **다른 서버의 백업 불러오기**: 파일을 백업 폴더 안 `import/`(기본은 설치 폴더 안 `backups/import/`)에 넣으면(이름은 영문·숫자·`._-` 와 `.dump`) 화면의 "가져온 파일"에 보이고 복원할 수 있습니다. 화면에서 올리는 기능은 일부러 두지 않았습니다.
  ```bash
  # annual-leave 폴더에서 (BACKUP_DIR 을 적었다면 backups 대신 그 경로)
  sudo cp 받은파일.dump backups/import/ && sudo chown 10001:10001 backups/import/받은파일.dump
  ```

### 앱이 고장 났을 때 서버에서 직접 복원
화면에 들어갈 수 없을 때 서버에서 명령으로 복원합니다. 아래 `leave` / `annual_leave` 는 `.env` 의 `POSTGRES_USER` / `POSTGRES_DB` 값의 평문입니다. `.env` 에는 암호문(ENC)이므로 `sudo bash setup.sh decrypt-config POSTGRES_USER` / `decrypt-config POSTGRES_DB` 로 확인하고(화면에 평문이 나옴), 다르면 바꿔서 입력). 모든 명령은 `annual-leave` 폴더에서 root(또는 `sudo`)로 실행합니다.

```bash
# 0) 복원할 파일 고르기 (.json 의 dbVersion 이 지금 앱보다 높으면 복원하면 안 됨)
B="$(pwd)/backups"     # 백업 폴더. .env 에 BACKUP_DIR 을 적었다면 그 경로
ls -lh "$B"/
FILE="$B"/annual_leave_20261008_020000_auto.dump   # ← 고른 파일

# 1) 서비스 중지 (DB 는 켜 둠)
docker compose -f docker-compose.prod.yml stop web backend

# 2) 지금 상태를 먼저 백업 (되돌릴 때 씀)
NOW="$B"/annual_leave_$(date +%Y%m%d_%H%M%S)_pre-restore.dump
docker exec leave-postgres pg_dump -U leave -Fc \
  --exclude-table-data=spring_session --exclude-table-data=spring_session_attributes annual_leave > "$NOW"
chown 10001:10001 "$NOW"

# 3) 백업 파일을 DB 상자로 복사하고 정상 파일인지 확인 (표 목록이 나오면 정상)
docker cp "$FILE" leave-postgres:/tmp/restore.dump
docker exec leave-postgres pg_restore --list /tmp/restore.dump | head

# 4) 한 트랜잭션으로 복원: 모든 표 지우기 → 백업 내용 넣기. 중간에 오류가 나면 전부 되돌아가 DB 는 그대로입니다
docker exec leave-postgres pg_restore --no-owner -f /tmp/restore.sql /tmp/restore.dump
docker exec leave-postgres sh -c "printf 'DROP SCHEMA public CASCADE;\nCREATE SCHEMA public;\n' > /tmp/reset.sql"
docker exec leave-postgres psql -X -q -o /dev/null -v ON_ERROR_STOP=1 --single-transaction -U leave -d annual_leave \
  -f /tmp/reset.sql -f /tmp/restore.sql && echo "복원 성공"
docker exec leave-postgres rm -f /tmp/restore.dump /tmp/restore.sql /tmp/reset.sql

# 5) 로그인 세션 정리 (복원된 직원·권한으로 다시 로그인하게)
docker exec leave-postgres psql -U leave -d annual_leave -c "DELETE FROM spring_session"

# 6) 서비스 시작 (백업이 이전 버전이면 앱이 시작하며 지금 버전으로 자동 변환)
#    업데이트를 되돌리는 중이면(12장) 먼저 backend/app.jar 를 옛 jar 로 바꾸고 start 대신 up -d --build
#    (폐쇄망은 12-1 "되돌리기": :old 이름표를 :latest 로 붙이고 --build 없이 up -d)
docker compose -f docker-compose.prod.yml start backend web

# 7) 확인
docker compose -f docker-compose.prod.yml logs --tail=50 backend   # "Started LeaveManagementApplication" 이 보이면 정상
```
- 4)에서 "복원 성공"이 안 나오고 오류가 보이면 DB 는 복원 전 그대로입니다. 6)으로 서비스만 다시 켜고 오류 내용을 확인하세요.
- 복원 뒤 브라우저에서 로그인해 데이터가 그 시점으로 돌아왔는지 확인합니다. 되돌리려면 2)에서 만든 파일로 같은 순서를 반복합니다.
- 백업이 지금 앱보다 새 버전이면 앱이 켜지지 않습니다. `secrets/master_key`(예전 `data_key`) 는 백업을 만든 서버와 같아야 합니다.
- 2026-11-12 이전에 만든 백업도 이 방법으로 넣으면 앱이 켜지지 않습니다(Flyway 가 V1 체크섬이 다르다고 멈춤). 이런 백업은 쓰지 말고, 이미 넣었다면 2)에서 만든 파일로 같은 순서를 반복합니다.

### (선택) 지금 로컬 테스트 데이터 옮기기
> 로컬 DB 의 개인정보 칸은 로컬 키(`backend/application-secret.yml` 의 `app.crypto.key`)로 암호화되어 있습니다. 서버의 `secrets/master_key` 가 그 키와 같지 않으면 옮긴 데이터의 개인정보 칸을 읽지 못합니다.

내 PC:
```powershell
$env:PGPASSWORD='leave1234'
& "C:\Program Files\PostgreSQL\16\bin\pg_dump.exe" -U leave -h localhost annual_leave > "$env:USERPROFILE\Desktop\leave_dump.sql"
scp "$env:USERPROFILE\Desktop\leave_dump.sql" 사용자명@서버IP:~/
```
서버(DB가 비어있을 때 권장):
```bash
cat ~/leave_dump.sql | docker exec -i leave-postgres psql -U leave -d annual_leave
```

---

## 13-2. 라이선스 키 (선택)

고객사마다 라이선스를 **발급**하고 서버에서 **집행**할 수 있습니다(만료일·최대 사용자수·설치처 고정).

### 발급 (벤더 = 당신 PC에서, 비공개 키 필요)
```powershell
cd <프로젝트 폴더>
.\gradlew.bat :backend:compileJava
java -cp backend\build\classes\java\main com.company.leave.license.tool.LicenseTool `
     issue "<PRIVATE_KEY>" "고객회사명" 2027-12-31 50 leave.고객도메인.com
# 출력된 라이선스 문자열을 고객에게 전달
```
> `<PRIVATE_KEY>` 는 `LICENSE-PRIVATE-KEY.txt` 에 보관된 발급용 키입니다(서버에 두지 마세요).
> 새 키 쌍이 필요하면 `... LicenseTool keygen` 으로 생성 후, 공개키를 `LicenseService.PUBLIC_KEY_B64` 에 넣고 재빌드하세요.

### 집행 (고객 서버 `.env`) — 필수
```ini
LICENSE_KEY=<발급받은 라이선스 문자열>
LICENSE_HOST=leave.고객도메인.com     # 발급 때 지정한 host 와 동일해야 함
```
라이선스는 **항상 집행**됩니다(on/off 옵션 없음). **유효한 키가 없으면 앱의 모든 기능(로그인 포함)이 차단**되므로, 배포 시 `LICENSE_KEY`·`LICENSE_HOST`를 반드시 설정해야 합니다. 만료/위조/설치처 불일치도 동일하게 차단되며(라이선스 상태 조회 `GET /api/license` 를 뺀 모든 API 가 403 `LICENSE_INVALID`), 만료 30일 전부터 상단 경고 배너가 표시됩니다. 상태와 차단 사유는 `GET /api/license` 로 확인할 수 있습니다. 라이선스는 **앱이 켜질 때 한 번만** 검사하므로, 키를 바꾸면 `.env` 수정 뒤 `docker compose -f docker-compose.prod.yml up -d` 로 다시 띄웁니다. 자세한 발급 절차는 [LICENSING.md](LICENSING.md).

> 코드 보호·서버 보안은 [SECURITY.md](../security/SECURITY.md) 를 참고하세요.

## 14. 배포 전 보안 체크리스트

- [ ] 관리자 처음 아이디(`admin`)·비밀번호 변경(첫 로그인 때 강제, 9장). 바꾼 아이디·비밀번호는 따로 안전하게 보관
- [ ] DB 비번은 **`secrets/` 파일**(무작위·강력), 디렉터리 `chmod 700`·파일 `chmod 644`(6-2)
- [ ] `secrets/`·`.env` 는 git·백업 공유에서 제외
- [ ] `secrets/master_key`(마스터 키: 개인정보 칸과 ENC 설정값을 여는 키) 사본을 서버 밖에 따로 보관(6-2)
- [ ] 방화벽 80/443/22만 개방 (5432·8080은 외부 미노출 — 기본 구성상 안전)
- [ ] 정기 DB 백업(시스템 설정 › 백업의 자동 백업, 기본 매일 02:00 · 또는 cron)
- [ ] 백업 사본을 서버 밖에도 보관(기본 백업 폴더는 설치 폴더 안 `backups/` 라 서버·설치 폴더와 함께 사라짐, 13장)
- [ ] 가능하면 모드 A(HTTPS)로 운영
- [ ] SMTP 설정 후 테스트 메일 수신·스팸함 확인

> ❓ 아직 정하지 않은 운영 항목(admin 초기 비밀번호 고정값, 앱의 DB 슈퍼유저 접속, 모드 B 평문, Caddy 컨테이너 root 실행, pg 클라이언트 최소 버전)은 [보안 점검 2026-10-13](../decisions/2026-10-13-security-review.md)을 참고하세요.

---

## 15. 문제 해결

| 증상 | 원인 / 조치 |
|------|------------|
| HTTPS 인증서 실패 | DNS가 서버를 안 가리키거나 80 차단 → 2장 확인 후 `... restart web` |
| 502 Bad Gateway | 백엔드 기동 전 접속 → `logs backend`에서 `Started ...` 확인 |
| DB 연결 실패 | `sudo bash setup.sh decrypt-config` 로 `db_password`·`POSTGRES_USER`·`POSTGRES_DB` 가 DB 를 만들 때 값과 같은지 확인 후 `... up -d`(6-3). DB 비밀번호는 DB 볼륨을 처음 만들 때만 적용되므로, 나중에 파일을 바꿨다면 [SECURITY.md](../security/SECURITY.md) 4장의 시크릿 교체 참고 |
| 포트 충돌(80/443) | 서버의 기존 nginx/apache 중지: `sudo systemctl stop nginx` |
| 업그레이드 후 로그인 풀림 | 재로그인(세션 테이블 호환성) |
| 메일이 안 옴 | SMTP 설정(`MAIL_*`, `secrets/mail_password`) 확인, 백엔드 로그(`logs backend`)의 "발송 실패"와 이벤트 로그의 "메일 발송" 기록 확인. 값은 `decrypt-config MAIL_USERNAME` 등으로 확인하고, 고쳤다면 `up -d --force-recreate backend`(6-2) |
| 로그에 "메일 발송 실패 (MailAuthenticationException)" | 메일 서버가 계정·비밀번호를 거절했습니다. Gmail 이면 계정 비밀번호가 아니라 앱 비밀번호 16자리(띄어쓰기 없이)를 `encrypt-config` 로 넣고 `up -d --force-recreate backend`(6-1-1) |
| 받는 메일의 보낸 사람이 `MAIL_FROM` 이 아니라 메일 계정 주소 | Gmail 이 로그인 계정 주소로 바꿔 보낸 것입니다(정상). 발신 주소를 정하려면 그 주소로 로그인되는 계정을 쓰거나 회사 메일 서버를 씁니다(6-1-1) |
| 새 사용자가 계정 메일(임시 비밀번호)을 못 받음 | 메일 설정을 고친 뒤 사용자 관리에서 그 사람의 "재설정 메일 발송"을 누릅니다. 임시 비밀번호는 그대로 두고 재설정 링크(30분, 한 번)만 새로 가며, 받은 사람이 링크에서 비밀번호를 정하면 됩니다. 두 메일은 서로 충돌하지 않습니다 |
| 메일 링크·화면을 열었는데 계속 로딩만 됨 | backend 를 다시 만든 직후 켜지는 중(1~2분)입니다. `ps` 에서 backend 가 `(healthy)` 가 된 뒤 메일 링크를 다시 엽니다. 재설정 화면은 열자마자 주소에서 토큰을 지우므로 새로 고침하지 말고 메일의 링크를 다시 누릅니다 |
| 로그에 "HikariPool … Thread starvation or clock leap detected" | 서버(VM)가 잠깐 멈췄거나 시계가 건너뛴 것입니다. 한 번이면 무시해도 되고, 자주 나오면 `free -h`·`docker stats --no-stream` 으로 메모리·CPU 를, `date` 로 서버 시각을 확인합니다 |
| `ls` 에 `.env` 가 안 보임 | 이름이 `.` 으로 시작하는 숨김 파일이라 `ls -a` 로 보입니다. 설치 폴더에서 `sudo nano .env`(또는 `vi .env`, 저장 `Esc` → `:wq`) |
| 공휴일이 안 들어옴 / 고정 공휴일 8일만 있음 | 키(Decoding 키인지) 확인, 자동화 탭의 공휴일 동기화 결과("공휴일 API 실패 → 고정 공휴일 n건 넣음")와 백엔드 로그(`logs backend`)의 "공휴일 동기화 실패" 확인. 키를 고쳤다면(`encrypt-config`) `up -d --force-recreate backend`(6-2) 뒤 시스템 설정 › 공휴일에서 동기화. 폐쇄망이면 음력 공휴일을 psql 로 넣음(4-1) |
| (모드 B) 앱 설치 안 됨 | HTTP에선 PWA/서비스워커 비활성 — 정상. 앱 기능엔 지장 없음 |
| 백엔드가 켜지지 않고 로그에 "암호화된 설정(ENC)…" | 로그에 나온 설정 이름의 값이 다른 마스터 키로 만들어졌거나 잘렸습니다. `secrets/master_key` 가 그 값을 만들 때의 키인지 확인하고, 아니면 `encrypt-config` 로 다시 넣습니다(6-2, 6-3) |
| postgres 가 "superuser password is not specified" 로 멈춤 | DB 볼륨이 비어 있습니다. `sudo bash setup.sh init-db` 로 만듭니다(6-4) |
| `secret file … master_key not found` 로 켜지지 않음 | 2026-11-12 전 설치입니다. `annual-leave` 폴더에서 `sudo bash setup.sh` 를 실행하면 `data_key` 와 같은 값으로 `master_key` 를 만듭니다(6-2) |
| `setup.sh` 가 "먼저 install.sh 를 실행하세요"로 멈춤 | `.env`·`secrets/` 가 없거나 Docker 가 없습니다. 새 서버면 `sudo bash install.sh`(1단계)부터 하고, `.env` 를 고친 뒤 `setup.sh` 를 다시 실행합니다(4장) |
| `install.sh` 가 ".env 가 이미 있습니다"라고 끝남 | 정상입니다. `.env` 를 덮어쓰지 않습니다. 안내대로 `sudo bash setup.sh` 를 실행합니다. 처음부터 다시 만들려면 `.env` 를 다른 이름으로 옮긴 뒤 `install.sh` 를 실행합니다(DB 를 이미 만들었다면 `POSTGRES_DB`·`POSTGRES_USER` 의 `ENC(…)` 값을 새 `.env` 에 옮겨 적어야 접속됩니다) |
| `setup.sh` 가 "DB 볼륨(…)이 반쯤 만들어진 채로 남아 있습니다"로 멈춤 | DB 만들기가 도중에 끊겼습니다. 볼륨은 자동으로 지우지 않습니다. 데이터가 없는 새 설치라면 안내대로 `sudo docker compose -f docker-compose.prod.yml rm -sf postgres && sudo docker volume rm annual-leave_pgdata` 뒤 `sudo bash setup.sh init-db`(6-4) |
| `setup.sh` 가 라이선스를 묻고 멈춤 | `.env` 의 `LICENSE_KEY`·`LICENSE_HOST` 가 비어 있습니다. 채운 뒤 다시 실행하거나, 라이선스 없이 먼저 설치만 하려면 `y` 로 계속합니다(앱은 켜지지만 모든 기능이 막힘, 13-2) |
| `install.sh` 가 "DB 볼륨(…)에 이미 만들어진 DB 가 있는데 마스터 키 … 가 없습니다"로 멈춤 | 예전 설치의 DB 볼륨(`annual-leave_pgdata`)이 남아 있습니다. 그 설치의 키가 있으면 `secrets/master_key` 에 넣고, 예전 설치가 남은 경우면 4-3 순서(덤프 → 이름으로 지우기)대로 한 뒤 다시 실행합니다. 볼륨이 비어 있거나 반쯤 만들어진 것이면 멈추지 않고 새 키를 만듭니다 |
| `install.sh` 가 "볼륨 안을 확인하지 못했습니다"로 멈춤 | DB 볼륨 안을 보는 데 쓰는 postgres 이미지가 없거나 Docker 오류입니다. 폐쇄망이면 이미지를 `docker load` 했는지(4-1 4)) 확인하고 다시 실행합니다 |
| `install.sh`·`setup.sh` 가 "이 설치 폴더(…)가 아닌 곳에서 만든 컨테이너가 있습니다" 경고 | 다른 폴더에 설치한 예전 연차관리 컨테이너가 남아 있습니다. 스크립트는 지우지 않습니다. 4-3 대로 정리합니다. 그대로 켜면 `Conflict. The container name "/leave-…" is already in use` 나 포트 80·443 충돌로 켜지지 않습니다 |
| `install.sh` 가 "Docker 는 있지만 compose 플러그인(docker compose)이 없습니다"로 멈춤 | 서버에 Docker 만 있고 compose v2 플러그인이 없습니다. 4-2 대로 `docker-compose-plugin` 을 설치합니다 |
| 새 버전을 올렸는데(폐쇄망) 화면·동작이 예전 그대로 | 새 이미지를 `docker load` 하지 않아 `setup.sh --offline` 이 옛 이미지로 켰습니다. `docker image ls annual-leave-backend` 의 CREATED 를 보고 12-1 c)부터 다시 합니다 |
| `install.sh`·`setup.sh` 가 `BACKUP_DIR(…)` 로 멈춤 | 백업 폴더로 쓸 수 없는 경로입니다(시스템 폴더, 설치 폴더나 그 상위, 파일이 든 남의 폴더 등). 아무것도 바뀌지 않았습니다. 안내를 읽고 `.env` 의 `BACKUP_DIR` 을 비우거나(설치 폴더 안 `backups/`) 백업 전용 폴더로 고친 뒤 다시 실행합니다(13장) |

---

문의나 오류 로그가 있으면 해당 로그와 함께 알려주세요. 한 단계씩 같이 진행할 수 있습니다.
