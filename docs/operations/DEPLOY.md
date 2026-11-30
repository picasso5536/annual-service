# 운영 배포 가이드 (폐쇄망 리눅스 서버 · Docker)

이 문서는 인터넷에 닿지 않는 리눅스 서버(폐쇄망)에 연차관리 시스템을 설치하고 운영하는 순서를 적은 운영자용 안내입니다. 설치는 폐쇄망 방식 하나만 지원합니다. 서버에서는 아무것도 내려받거나 빌드하지 않고, 필요한 파일은 모두 작업 PC(Windows)에서 만들어 옮깁니다.

- 같은 내용을 더 자세히(이유, 화면에 나와야 하는 결과, 오류별 조치) 적은 것은 개발자 문서 `docs/developer/developer-reference.html` 3장입니다. 큰 순서(묶음 만들기 → 풀기 → install.sh → .env → setup.sh → 확인)는 같고, 암호화·새 버전 바꾸기·백업·라이선스 장의 위치는 서로 다릅니다.
- **설치와 운영은 root 계정으로 합니다.** 서버 명령은 `sudo` 없이 적었습니다. 시작 전에 `whoami` 가 `root` 인지 확인합니다(2장).
- 명령 묶음에는 실행할 곳을 **[PC]**(작업 PC, Windows PowerShell) 또는 **[서버]**(리눅스 서버)로 적었습니다.

| 순서 | 장 | 언제 |
|---|---|---|
| 처음 설치 | 2 → 3 → 4 → 5 → 6 → 7 → 8 → 9 → 10 | 새 서버에 한 번, 차례대로 |
| 운영 | 11 ~ 16 | 새 버전으로 바꾸거나 설정을 바꿀 때 필요한 장만 |
| 문제 해결 | 18 | 멈추거나 오류가 날 때 |

---

## 0. 시스템 구성

시스템은 Docker 컨테이너 세 개로 동작하고, `docker-compose.prod.yml` 이 세 컨테이너를 함께 켜고 연결합니다.

```
브라우저 ─▶ [web (Caddy)] ─▶ [backend (app.jar)] ─▶ [postgres (DB)]
             HTTP/HTTPS 종단·프록시   화면 + API            데이터 저장
```

| 컨테이너 | 이미지 | 역할 |
|------|------|------|
| `leave-postgres` | `postgres:16-alpine` | 데이터베이스. 없으면 백엔드가 시작하지 못합니다 |
| `leave-backend` | `annual-leave-backend:latest` | `app.jar` 실행. **화면(프론트엔드)도 jar 안에 들어 있어** 화면과 API 를 한 곳에서 제공합니다 |
| `leave-web` | `annual-leave-web:latest` | Caddy. 80·443 포트로 요청을 받아 backend 로 넘깁니다. 모드 A(도메인)면 인증서를 자동으로 받습니다 |

- 세 이미지는 PC 에서 만들어 설치 묶음 안의 `images.tar` 로 옮깁니다. `docker-compose.prod.yml` 은 `annual-leave-backend:latest`·`annual-leave-web:latest` 를 고정 이름으로 쓰고 `pull_policy: never` 라서, 이미지가 없으면 내려받으려 하지 않고 바로 멈춥니다.
- **서버에는 Docker 만 설치합니다.** Java·PostgreSQL·Caddy 는 이미지 안에 들어 있어 따로 설치하지 않습니다.
- 외부에 여는 포트는 web 의 80·443 뿐입니다. 8080(backend)·5432(postgres)는 컨테이너 사이에서만 쓰고 서버 밖으로 열지 않습니다.
- Caddy 는 요청 본문을 **10MB 까지만** 앱으로 넘깁니다(웹 이미지 안 `Caddyfile` 의 `request_body`). 사용자 엑셀 업로드(최대 5MB)보다 크게 잡은 값입니다.

---

## 1. 접속 방식 두 가지

| | **[모드 A] 도메인 + HTTPS** | **[모드 B] 서버 IP + HTTP** |
|---|---|---|
| 주소 | `https://leave.회사.com` | `http://<서버 IP>` |
| 준비물 | 도메인 + DNS 설정, 서버가 인증서 발급 기관(인터넷)에 닿아야 함 | 없음(IP 만) |
| 통신 암호화 | O | X (사내망 전용) |
| PWA 설치 | 가능 | 불가(브라우저가 HTTP 에서 막음, 기능에는 지장 없음) |

> 폐쇄망 서버는 Caddy 가 인증서를 자동으로 받을 수 없으므로 **모드 B** 로 씁니다. 이 문서의 설치 순서도 모드 B 기준입니다. 나중에 서버가 인증서를 받을 수 있게 되면 `.env` 세 줄을 바꿔 HTTPS 로 바꿀 수 있습니다(15장).

---

## 2. 서버 확인

SSH 로 서버에 접속해 상태를 먼저 확인합니다. MobaXterm 등 SSH 프로그램으로 접속해도 같습니다.

```bash
# [PC] 접속 (root 접속이 막혀 있으면 그 계정 이름으로 접속한 뒤 sudo -i 로 root 가 됨)
ssh root@<서버 IP>
```

```bash
# [서버]
whoami                       # root 여야 함
cat /etc/os-release          # ID(ubuntu·rocky 등) · VERSION_ID(26.04·9.4 등) · VERSION_CODENAME(Ubuntu/Debian)
uname -m                     # x86_64 여야 함
docker version               # Docker 가 있는지 (Client 와 Server 가 둘 다 나오면 있음)
docker compose version       # compose 플러그인이 있는지 ("Docker Compose version v2…")
```

| 확인 | 기준 |
|---|---|
| 계정 | `whoami` 가 `root` 여야 합니다. 다른 계정으로 접속했으면 `sudo -i`(또는 `su -`)로 root 가 된 뒤 다시 확인합니다. **운영 계정을 `docker` 그룹에 넣지 않습니다.** `docker` 그룹 계정은 sudo 없이 컨테이너 안의 `/run/secrets/master_key` 를 읽을 수 있습니다 |
| 리눅스 종류 | Ubuntu·Debian(`.deb`)은 Ubuntu 26.04 에서 설치를 확인했습니다. CentOS·RHEL·Rocky·AlmaLinux(`.rpm`)는 스크립트가 지원하지만 실제 서버에서 시험하지 않았습니다 |
| CPU 종류 | `uname -m` 이 `x86_64` 여야 합니다. `aarch64` 등이면 이 문서의 절차를 쓸 수 없습니다(PC 가 만드는 이미지가 amd64 용) |
| Docker | `docker version`·`docker compose version` 이 둘 다 나오면 3-1 과 5-1 을 건너뜁니다. 나오지 않는 것은 3-1 에서 받아 5-1 에서 설치합니다 |

Docker 가 이미 있는 서버면 예전에 설치한 연차관리가 남아 있는지도 봅니다.
```bash
# [서버]
docker ps -a --format '{{.Names}} {{.Image}} {{.Status}}'
```
`leave-web`·`leave-backend`·`leave-postgres` 가 보이면 16장을 먼저 합니다. 새 설치와 컨테이너 이름, 포트(80·443), DB 볼륨 이름이 같아 함께 쓸 수 없습니다.

마지막으로 PC 의 파일을 받을 폴더를 만듭니다.
```bash
# [서버]
mkdir -p /home/annual-leave/docker-packages
```
`/home/annual-leave` 에는 설치 묶음을, 그 안의 `docker-packages` 에는 Docker 설치 파일을 둡니다(서버에 Docker 가 이미 있으면 `docker-packages` 는 비워 둡니다).

명령을 친 뒤 폴더 구조 — 아직 아무 파일도 옮기지 않았으므로 빈 폴더 두 개만 있습니다.
```text
/home/annual-leave/            ← 4장에서 annual-leave-release.tar 를 여기에 옮김
└── docker-packages/           ← 비어 있음. 4장에서 Docker 설치 파일 5개를 여기에 옮김
```

---

## 3. PC 에서 준비

서버에 필요한 파일은 모두 작업 PC(Windows, 인터넷 연결)에서 만듭니다. 처음 설치할 때는 3-1·3-2 를, 새 버전으로 바꿀 때는 3-2 만 합니다.

### 3-1. Docker 설치 파일 받기 (서버에 Docker 가 없을 때만)
2장에서 본 OS 와 버전에 맞는 폴더를 브라우저로 열어 패키지 5개의 파일을 받습니다.

| 서버 OS | 받을 폴더(`<…>` 는 2장의 `cat /etc/os-release` 값) |
|---|---|
| Ubuntu | `https://download.docker.com/linux/ubuntu/dists/<VERSION_CODENAME>/pool/stable/amd64/` |
| Debian | `https://download.docker.com/linux/debian/dists/<VERSION_CODENAME>/pool/stable/amd64/` |
| CentOS | `https://download.docker.com/linux/centos/<VERSION_ID 앞자리>/x86_64/stable/Packages/` |
| RHEL · Rocky · AlmaLinux | `https://download.docker.com/linux/rhel/<VERSION_ID 앞자리>/x86_64/stable/Packages/` |

- 받을 파일은 `containerd.io`, `docker-ce`, `docker-ce-cli`, `docker-buildx-plugin`, `docker-compose-plugin` 다섯 개이고, 각각 그 폴더의 **가장 최신 버전**을 받습니다. 같은 이름의 옛 버전이나 다른 이름의 파일(`docker-ce-rootless-extras` 등)은 받지 않습니다.
- Rocky·AlmaLinux 는 Docker 공식 지원 목록에 없어 RHEL 용 폴더(`rhel`)에서 받습니다. 다운로드 사이트의 `rocky`·`alma` 폴더에는 다섯 개가 다 있지 않습니다. 이 OS 들에서는 실제로 설치해 보지 않았습니다.
- `VERSION_CODENAME` 은 리눅스 버전마다 붙은 이름입니다(예: Ubuntu 24.04 는 `noble`). Docker 다운로드 사이트는 버전 번호가 아니라 이 이름으로 폴더를 나눕니다.

### 3-2. 설치 묶음 만들기
**준비:** Docker Desktop 을 켜 둡니다(이미지를 만들고 파일로 저장할 때 씁니다). 처음 한 번과 `frontend/package-lock.json` 이 바뀌었을 때는 프론트 패키지를 받아 둡니다.

```powershell
# [PC] 저장소 맨 위 폴더에서
cd frontend; npm ci; cd ..
.\scripts\package-deploy.ps1                                  # → 바탕화면\annual-leave-release.tar
# .\scripts\package-deploy.ps1 -Out D:\release\annual-leave-release.tar   # 결과 위치를 바꿀 때
```

스크립트는 다음을 차례로 하고, 어느 단계에서든 실패하면 그 자리에서 멈추며 결과 파일을 남기지 않습니다.

| 순서 | 하는 일 |
|---|---|
| 1 | PC 의 Docker 가 서버와 같은 `linux/amd64` 인지 확인 |
| 2 | `frontend\node_modules` 가 있는지 확인 |
| 3 | jar 만들기(`gradlew.bat :backend:bootJar` → `backend\app.jar`, 화면 포함) |
| 4 | 백엔드 이미지(jar 포함)·웹 이미지(Caddy + Caddyfile)를 만들고, DB 이미지(`postgres:16-alpine`)를 받음. 두 이미지는 `docker build --pull` 로 만들어, 바탕 이미지(`eclipse-temurin:21-jre-jammy`·`caddy:2.8-alpine`)의 보안 수정판을 매번 새로 받음. 백엔드 이미지는 DB 백업 프로그램을 PostgreSQL 공식 저장소(PGDG)에서 받으며, 그 저장소 서명 키의 지문이 정해 둔 값과 다르면 멈춤(18장) |
| 5 | 이미지 세 개를 `images.tar` 로 저장하고, compose 파일·설치 스크립트를 리눅스 줄 끝(LF)으로 넣음 |
| 6 | `annual-leave-release.tar` 하나로 묶고(폴더 755·파일 644·주인 root), 다시 읽어 권한·주인·크기가 맞는지(멈춤)·소스가 섞였는지(경고)·`backups/`·`secrets/`·`.env` 가 들어갔는지(멈춤) 검사 |

**설치 묶음에 들어가는 파일** — 풀면 `annual-leave/` 폴더 하나가 나옵니다. 소스, jar 파일, Dockerfile, Caddyfile, 이 문서, `.env` 예시 파일은 들어가지 않습니다(jar 는 백엔드 이미지 안, Caddyfile 은 웹 이미지 안에 있습니다).

| 파일 | 용도 |
|---|---|
| `images.tar` | 이미지 세 개(`annual-leave-backend`, `annual-leave-web`, `postgres:16-alpine`). 서버에서 `install.sh`·`setup.sh` 가 Docker 에 넣은 뒤 지웁니다 |
| `docker-compose.prod.yml` | 컨테이너 세 개의 이미지 이름, 포트, 볼륨, 비밀값 파일, 메모리 한도, 망 나누기·특수 권한(12-1) |
| `install.sh` | 설치 1단계. 새 서버에서 처음 한 번(7장) |
| `setup.sh` | 설치 2단계. `.env` 를 고친 뒤와 새 버전으로 바꿀 때마다(9장, 12-1) |
| `install-common.sh` | 두 스크립트가 함께 쓰는 함수. 직접 실행하지 않습니다 |

이미지는 이미 압축되어 있어 gzip 없이 `.tar` 로만 묶습니다(크기는 수백 MB).

Windows 파일에는 리눅스 권한이 없어 Windows `tar` 로 그냥 묶으면 폴더 777·파일 666 으로 적힙니다. 그래서 스크립트가 tar 파일을 직접 쓰면서 폴더 755·파일 644·주인 root(0:0)로 적고, 다 만든 뒤 Windows `tar -tvf` 로 다시 읽어 확인합니다(2026-11-20 점검 M3). Windows `tar` 의 권한 목록(mtree) 방식은 2GB 가 넘는 파일을 끝없이 써 디스크를 채우므로 쓰지 않습니다. 마지막에 화면에 나오는 "포함 파일" 목록의 맨 앞이 `drwxr-xr-x`·`-rw-r--r--` 여야 합니다.

---

## 4. 서버로 옮기기

| 옮길 파일 | 서버에 둘 곳 |
|---|---|
| `annual-leave-release.tar` | `/home/annual-leave/` |
| Docker 설치 파일 5개(3-1, 받았을 때만) | `/home/annual-leave/docker-packages/` — 다른 파일을 섞지 않습니다. 5-1 의 설치 명령이 이 폴더의 설치 파일을 모두 설치합니다 |

- **MobaXterm:** SSH 로 접속한 뒤 왼쪽 SFTP 창의 경로 칸에 `/home/annual-leave` 를 넣어 열고, 탐색기에서 `annual-leave-release.tar` 를 끌어다 놓습니다. Docker 설치 파일은 `docker-packages` 폴더를 열고 그 안에 놓습니다.
- **scp:** PC 의 PowerShell 에서 옮겨도 됩니다(Windows 10 이상에 들어 있습니다).
  ```powershell
  # [PC]
  scp "$env:USERPROFILE\Desktop\annual-leave-release.tar" root@<서버 IP>:/home/annual-leave/
  ```
- **root 접속이 막힌 서버**(`PermitRootLogin no`, 17-1)에서는 root 로 scp·SFTP 를 할 수 없습니다. 접속하는 계정의 홈 폴더로 옮긴 뒤, 서버에서 `sudo -i` 로 root 가 되어 제자리로 옮깁니다.
  ```powershell
  # [PC] <계정> 은 SSH 로 접속하는 계정 이름
  scp "$env:USERPROFILE\Desktop\annual-leave-release.tar" <계정>@<서버 IP>:/home/<계정>/
  ```
  ```bash
  # [서버] sudo -i 로 root 가 된 뒤
  mv /home/<계정>/annual-leave-release.tar /home/annual-leave/
  chown root:root /home/annual-leave/annual-leave-release.tar && chmod 644 /home/annual-leave/annual-leave-release.tar
  ```
  `mv` 는 주인을 바꾸지 않아, 그대로 두면 그 계정이 풀기 전에 묶음을 바꿔 둘 수 있으므로 root 로 바꿉니다. 묶음 안의 파일은 6장의 풀기 옵션으로 묶음 파일의 주인과 상관없이 root 소유로 풀립니다. Docker 설치 파일도 같은 방법으로 `/home/annual-leave/docker-packages/` 에 옮기고 `chown root:root`·`chmod 644` 를 합니다.

```bash
# [서버] 옮긴 뒤 확인: 파일이 다 왔는지, 크기가 0 이 아닌지
cd /home/annual-leave
ls -l . docker-packages
```
크기가 PC 의 파일(속성 › 크기, 바이트)과 다르면 옮기는 도중 잘린 것이므로 다시 옮깁니다.

---

## 5. Docker 설치

### 5-1. Docker 가 없을 때
```bash
# [서버]
cd /home/annual-leave/docker-packages
ls -l containerd.io_* docker-ce_* docker-ce-cli_* docker-buildx-plugin_* docker-compose-plugin_*   # 다섯 종류가 다 나와야 함 (CentOS 계열은 ls -l *.rpm 으로 다섯 이름을 확인)
dpkg -i ./*.deb                  # Ubuntu / Debian
# dnf install -y ./*.rpm         # CentOS / RHEL / Rocky / AlmaLinux (dnf 가 없으면 yum install -y ./*.rpm)
systemctl enable --now docker    # 지금 켜고, 서버를 다시 켜도 자동으로 켜지게
docker version                   # Client 와 Server 가 둘 다 나와야 함
docker compose version           # "Docker Compose version v2…"
```
- 설치하기 전에 `ls -l` 로 다섯 파일이 모두 있는지 봅니다. `No such file or directory` 가 나오는 파일이 있으면 설치하지 않고 3-1 대로 받아 넣습니다. 하나라도 빠지면 `docker-ce` 설정이 끝나지 않아 `dpkg` 가 멈춥니다.
- `dpkg` 는 빠진 의존 패키지를 받아 오지 않습니다. `dependency problems` 로 멈추면 18장 "Docker 설치"를 봅니다. 사내 OS 저장소가 되는 서버는 이어서 `apt-get -f install` 로 채울 수 있습니다.
- `install.sh` 는 Docker 를 설치하지 않습니다. `docker` 나 `docker compose` 가 없으면 멈춥니다.

### 5-2. Docker 가 이미 있을 때
Docker 가 먼저 깔려 있는 서버(다른 프로그램이 Docker 로 돌고 있는 서버 등)에서는 다시 설치하지 않습니다.
- `docker version` 에 Server 가 없으면 `systemctl start docker` 로 켭니다. `install.sh` 도 `systemctl enable --now docker` 를 실행하고, 그래도 켜지지 않으면 멈춥니다.
- `docker compose version` 이 오류면 compose v2 플러그인이 없는 것입니다(`docker-compose`(하이픈, 옛 v1)만 있어도 안 됩니다). 3-1 과 같은 폴더에서 `docker-compose-plugin` 파일 하나를 받아 설치합니다. OS 저장소의 Docker(Ubuntu 의 `docker.io` 등)를 쓰는 서버는 그 저장소의 compose v2 패키지(Ubuntu 의 `docker-compose-v2`)를 설치합니다.
- `install.sh` 는 root 계정으로 실행합니다(2장). 아무도 `docker` 그룹에 넣지 않습니다(그룹 계정은 sudo 없이 마스터 키를 읽을 수 있음).
- 같은 서버의 다른 컨테이너는 건드리지 않습니다. 정리할 것이 있으면 16장의 "공유 서버에서 쓰지 않을 명령"을 지킵니다.

---

## 6. 설치 묶음 풀기

```bash
# [서버]
cd /home/annual-leave
tar --no-same-owner --no-same-permissions -xf annual-leave-release.tar   # 아무것도 출력되지 않고 끝나야 함
ls -ld annual-leave                  # drwxr-xr-x … root root … annual-leave
ls -l annual-leave                   # images.tar · docker-compose.prod.yml · install.sh · setup.sh · install-common.sh, 모두 -rw-r--r-- … root root
```
- `unexpected EOF` 가 나오면 옮기는 도중 파일이 잘린 것입니다. 4장대로 다시 옮깁니다.
- **풀기 옵션 `--no-same-owner --no-same-permissions` 는 빼지 않습니다.** 묶음에 적힌 주인·권한 대신 root 소유와 root 의 기본 권한(폴더 755·파일 644)으로 풉니다. 서버의 다른 계정이 root 가 실행할 스크립트·compose·이미지를 고칠 수 없게 하기 위해서입니다(2026-11-20 점검 M3). 묶음 자체도 폴더 755·파일 644·root 로 만들어집니다(3-2).
- `ls -ld` 가 `drwxrwxrwx`, `ls -l` 이 `-rw-rw-rw-` 이거나 주인이 root 가 아니면 `install.sh`·`setup.sh` 가 "다른 계정이 고칠 수 있어 멈춥니다"로 멈춥니다. 아래 "예전 묶음을 이미 푼 서버"대로 바로잡습니다.
- **설치 폴더는 `/home/annual-leave/annual-leave` 입니다.** `.env`·`secrets/`·`backups/` 도 이 안에 생깁니다.
- 설치 폴더 이름 `annual-leave` 는 바꾸지 않고, 설치한 뒤에는 옮기지 않습니다. Docker 가 DB 볼륨 이름(`annual-leave_pgdata`)을 폴더 이름에서 만들기 때문에, 이름이 바뀌면 기존 DB 를 찾지 못합니다.
- 압축은 반드시 `/home/annual-leave` 에서 풉니다. 이미 있는 사용자 홈 위에 `tar xf … -C /home` 처럼 풀면 묶음의 `annual-leave/` 가 그 홈 폴더 자체에 겹쳐 풀립니다. root 의 `cd ~` 는 `/root` 이므로 `~` 에서 풀지 않습니다.
- `/home/annual-leave` 도 root 소유·755 여야 합니다(2장에서 root 가 `mkdir` 로 만들면 그렇게 됨). 다른 계정이 쓸 수 있으면 설치 폴더를 통째로 바꿔치기할 수 있어 `install.sh`·`setup.sh` 가 멈춥니다. 스크립트는 설치 폴더의 바로 위 폴더를 보므로, 예전 설치 폴더에서 새 버전으로 바꾸는 경우(16장 경우 2)에는 그 위 폴더가 같은 조건이어야 합니다. 바로잡기: `chown root:root /home/annual-leave && chmod 755 /home/annual-leave`.

**예전 묶음을 이미 푼 서버** — 2026-11-20 전에 만든 묶음을 옵션 없이 `tar xf` 로 풀었으면 설치 폴더가 `drwxrwxrwx`, 파일이 `-rw-rw-rw-` 로 남아 있습니다. 서버에 root 말고 다른 계정이 있으면 그 계정이 파일을 고치지 않았는지 먼저 확인하고(걱정되면 새 묶음을 위 명령으로 다시 풀어 덮어씀), root 로 바로잡습니다.
```bash
# [서버]
cd /home/annual-leave
ls -ld annual-leave; ls -la annual-leave annual-leave/secrets      # 지금 권한·주인 보기
chmod -R go-w annual-leave                                         # 그룹·다른 사람 쓰기 권한 빼기(backups/·secrets/ 안도 해가 없음)
chown root:root annual-leave annual-leave/docker-compose.prod.yml annual-leave/install.sh annual-leave/setup.sh annual-leave/install-common.sh
# images.tar 가 아직 남아 있으면: chown root:root annual-leave/images.tar
```
- 주인을 `-R` 로 한꺼번에 바꾸지 않습니다. 백업 폴더 `backups/` 는 앱 계정(uid 10001) 소유여야 합니다(13장).
- `.env` 와 `secrets/`(안의 파일 포함)는 root 소유가 맞습니다(`install.sh` 가 root 로 만듦). 주인이 root 가 아니면 다른 계정이 만든 것일 수 있으므로 내용을 확인한 뒤 `chown root:root annual-leave/.env`, `chown -R root:root annual-leave/secrets` 를 합니다.

---

## 7. 1단계: install.sh (서버마다 처음 한 번)

`whoami` 가 `root` 인 셸에서 실행합니다(2장).

```bash
# [서버]
cd /home/annual-leave/annual-leave
bash install.sh
```

`install.sh` 가 하는 일:
1. Docker·`docker compose` 가 있는지 확인합니다(설치하지 않음. 없으면 멈춤). Docker 를 켜 둡니다.
2. `images.tar` 를 Docker 에 넣고(몇 분 걸릴 수 있음) 지웁니다. 이미지 세 개가 모두 있는지 확인합니다.
3. 다른 폴더에서 만든 같은 이름의 컨테이너(`leave-web`·`leave-backend`·`leave-postgres`)가 있으면 경고만 합니다(아무것도 지우지 않음, 16장).
4. `secrets/` 폴더를 만들고 마스터 키(`master_key`)를 무작위로 만듭니다. `mail_password`·`holiday_api_key` 는 빈 파일로 만듭니다(11-1).
5. 백업 폴더(설치 폴더 안 `backups/`, 주인 uid 10001)를 만듭니다(13장).
6. `.env` 를 만듭니다. **`.env` 가 이미 있으면 덮어쓰지 않고** "이미 있습니다"라고 알린 뒤 `setup.sh` 를 안내하고 끝납니다.

DB 는 만들지 않고 컨테이너도 켜지 않습니다. 마지막에 `.env 를 만들었습니다` 와 고칠 값 목록이 나와야 합니다.

`install.sh`·`setup.sh` 는 1번 전에 설치 폴더, 설치 스크립트 셋, `docker-compose.prod.yml`, `images.tar`, `.env`, `secrets/` 의 주인이 root 이고 다른 계정이 쓸 수 없는지 봅니다. 아니면 아무것도 바꾸지 않고 바로잡을 명령을 보여 주며 멈춥니다(6장 "예전 묶음을 이미 푼 서버"). 서버에 uid 10001 계정이 있으면 백업 폴더를 읽을 수 있다고 경고합니다(13장).

```bash
# [서버] 결과 확인
docker images        # annual-leave-backend · annual-leave-web · postgres(16-alpine) 세 줄
ls -a                # .env · secrets · backups (images.tar 는 지워져 없음)
```

**마스터 키 사본 보관** — 이 단계가 끝나면 바로 합니다.
```bash
# [서버]
cat secrets/master_key
```
화면의 값(16진수 64자리)을 서버 밖 안전한 곳에 보관합니다. MobaXterm 이면 SFTP 창에서 `secrets/master_key` 를 PC 로 내려받아도 됩니다. **이 키를 잃으면 DB·백업의 개인정보와 암호화한 설정값을 아무도 풀 수 없습니다.** 사본은 백업 파일과 다른 곳에 둡니다. 서버의 키는 바꾸거나 지우지 않습니다(11-1).

> 예전처럼 `install.sh encrypt-config` 등으로 실행하면 "setup.sh 로 옮겼습니다"라고 알리고 멈춥니다. 예전 옵션 `--offline` 은 받기만 하고 무시합니다.

---

## 8. 환경설정 (`.env`)

비밀번호와 키(DB 비밀번호, 메일 비밀번호, 공휴일 키, 마스터 키)는 `.env` 가 아니라 `secrets/` 의 파일로 관리합니다(11장). `.env` 에는 접속 주소, 라이선스, 메일 서버 주소 등을 적습니다.

### 8-1. `.env` 고치기
`.env` 는 `install.sh` 가 스크립트 안의 틀로 만들며, 줄마다 위에 한국어 설명이 있습니다. 권한은 644(root 소유)입니다.
```bash
# [서버]
cd /home/annual-leave/annual-leave
vi .env      # i 로 고치기 시작, Esc 뒤 :wq 엔터로 저장하고 나옴(저장하지 않고 나가기 :q!)
```
`.env` 는 이름이 `.` 으로 시작하는 숨김 파일이라 `ls` 에는 보이지 않고 `ls -a` 로 보입니다.

**접속 주소 (모드 B)** — 서버 IP 는 `hostname -I` 의 첫 번째 값입니다.
```ini
SITE_ADDRESS=:80
APP_ORIGIN=http://<서버 IP>
SESSION_COOKIE_SECURE=false
```
- `APP_ORIGIN` 끝에 `/` 를 붙이지 않습니다. 메일 속 링크와 허용 출처(CORS)의 기준 주소입니다.
- 모드 B 에서 `SESSION_COOKIE_SECURE` 가 `true` 면 화면은 열리지만 **로그인되지 않습니다**.

**라이선스** (14장)
```ini
LICENSE_KEY=<발급받은 라이선스 문자열>
LICENSE_HOST=<발급 때 정한 host>
```
- `LICENSE_HOST` 는 발급할 때 정한 값과 똑같이 적습니다(앞뒤 공백·대소문자는 무시). 라이선스에 host 가 들어 있으면 `LICENSE_HOST` 를 비워 두어도 불일치로 막힙니다. host 없이 발급한 라이선스만 `LICENSE_HOST` 와 상관없이 쓸 수 있습니다.
- 키가 비어 있거나 틀리면 로그인을 포함한 모든 기능이 막힙니다.

**메일 서버** (8-2)
```ini
MAIL_HOST=<폐쇄망 안에서 닿는 메일 서버 주소>
MAIL_PORT=<포트>
```
기본값(`smtp.gmail.com`, `587`)을 그대로 두면 폐쇄망에서는 모든 메일이 실패합니다. 새 사용자의 임시 비밀번호와 비밀번호 재설정 링크는 메일로만 전달되므로, 메일이 나가지 않으면 관리 계정 말고는 아무도 로그인할 수 없습니다.

`install.sh` 가 만드는 변수와 처음 값:

| 변수 | 의미 | 처음 값 |
|------|------|--------|
| `SITE_ADDRESS` | 웹 서버(Caddy)가 받을 주소. 모드 A 는 도메인, 모드 B 는 `:80` | `leave.example.com`(고침) |
| `APP_ORIGIN` | 브라우저에 입력하는 주소(`https://`·`http://` 포함) | `https://leave.example.com`(고침) |
| `SESSION_COOKIE_SECURE` | 로그인 쿠키를 HTTPS 에서만 보낼지. 모드 B 는 `false` | `true` |
| `SESSION_TIMEOUT` | 자동 로그아웃 시간(입력이 없을 때). 숫자 뒤에 `m`(분) 또는 `h`(시간): `10m`, `30m`, `1h` | `10m` |
| `POSTGRES_DB`·`POSTGRES_USER` | DB 이름·사용자. **DB 를 처음 만들기 전에만** 바꿀 수 있고, 그 뒤엔 `setup.sh` 가 `ENC(…)` 로 바꿔 둠 | `annual_leave`·`leave` |
| `LICENSE_KEY`·`LICENSE_HOST` | 발급받은 라이선스와 설치처(14장) | (빈 값, 꼭 넣음) |
| `MAIL_HOST`·`MAIL_PORT`·`MAIL_AUTH`·`MAIL_STARTTLS`·`MAIL_STARTTLS_REQUIRED` | 메일 서버(8-2) | `smtp.gmail.com`·`587`·`true`·`true`·`true` |
| `MAIL_USERNAME`·`MAIL_FROM` | 메일 계정·발신 주소. **비워 둡니다.** `setup.sh` 가 물어 `ENC(…)` 로 넣음(9장, 11-2) | (빈 값) |
| `BACKUP_DIR` | 백업 폴더. 비우면 설치 폴더 안 `backups/`(13장). 바꾸면 다음 `setup.sh` 때 준비됨 | (빈 값) |

- `POSTGRES_DB`·`POSTGRES_USER` 는 **첫 `setup.sh` 전**에만 평문으로 고칩니다. `setup.sh` 가 이 이름으로 DB 를 만든 뒤 두 줄을 `ENC(…)` 로 바꿔 둡니다(11-4). 그 뒤에는 고치지 않습니다. DB 안의 이름·사용자는 처음 만들 때 정해져 `.env` 만 바꾸면 접속하지 못합니다.
- 값 줄 끝에는 설명(`#`)을 붙이지 말고 `KEY=값` 모양으로만 적습니다. 설명은 줄 위에 씁니다. 스크립트는 `.env` 를 docker compose 와 같은 규칙으로 읽지만(따옴표 없는 값은 앞뒤 공백을 지우고 ` #` 부터 주석으로 버림), `\` 이스케이프·`$변수` 풀기까지 따라 하지는 않습니다.
- `.env` 를 Windows 에서 고쳐 올려도(줄 끝 CRLF) 스크립트는 값 끝의 CR 을 지우고 읽습니다.
- `BACKUP_DIR` 에 공백·`#`·`$`·따옴표·`\`·`:` 가 들어 있으면 스크립트가 아무것도 바꾸지 않고 멈춥니다.
- 자동 로그아웃 시간(`SESSION_TIMEOUT`)은 클릭·키보드·스크롤 입력이 없을 때 로그아웃까지의 시간이며, 서버 세션과 화면의 남은 시간 표시가 같은 값을 씁니다.
  - **단위를 꼭 붙입니다**: `10m`(10분), `1h`(1시간)처럼 1 이상의 숫자 뒤에 `m` 이나 `h` 만 씁니다. 단위 없는 숫자(`10`)는 앱이 초로 읽어 10초 만에 로그아웃되므로 받지 않습니다. `s`(초)·`d`(일)·공백·`0m` 도 받지 않습니다.
  - 형식이 틀리면 `setup.sh` 가 켜기 전에 멈추고, `up -d` 로 바로 켰으면 앱이 켜지지 않고 로그에 `설정 SESSION_TIMEOUT 의 형식이 올바르지 않습니다` 가 남습니다(값은 로그에 나오지 않음). `.env` 를 고친 뒤 다시 켭니다.
  - 줄이 없거나 비어 있으면 `10m` 입니다. 2026-11-16 전에 만든 `.env` 는 줄이 없어도 그대로 10분으로 켜집니다.
  - 바꾸려면 이 줄을 고친 뒤 `docker compose -f docker-compose.prod.yml up -d` 로 backend 를 다시 만듭니다(`restart` 는 새 값을 읽지 않음).
- **이미 켠 뒤에 `.env` 를 고쳤으면** `bash setup.sh` 또는 `docker compose -f docker-compose.prod.yml up -d` 로 다시 켭니다. 바뀐 값을 쓰는 컨테이너만 새로 만들어집니다. `restart` 는 컨테이너를 새로 만들지 않아 `.env` 의 새 값을 읽지 않습니다.

### 8-2. 메일(SMTP) 설정
백엔드는 메일 서버로 계정 메일(계정 생성 시 임시 비밀번호, 비밀번호 재설정 링크), 휴가 알림 메일 등을 보냅니다. 처리가 끝난 뒤 따로 보내므로 발송이 실패해도 화면의 처리는 성공으로 끝나고, 실패는 백엔드 로그의 "메일 발송 실패"와 이벤트 로그의 "메일 발송"에만 남습니다(메일 본문의 임시 비밀번호·토큰은 로그에 남지 않음). 예외로 엑셀 내보내기(리포트·사용자 엑셀)의 파일 비밀번호 메일은 바로 보내고, 실패하면 화면에 오류가 뜨며 파일도 내려가지 않습니다.

| 변수 | 의미 | 기본값 |
|------|------|--------|
| `MAIL_HOST` | SMTP 서버 주소 | `smtp.gmail.com` |
| `MAIL_PORT` | SMTP 포트 | `587` |
| `MAIL_USERNAME` | SMTP 계정. `.env` 에는 비워 두고 `setup.sh` 가 `ENC(…)` 로 넣음 | (빈 값) |
| `MAIL_AUTH` | SMTP 인증 사용 여부 | `true` |
| `MAIL_STARTTLS` | STARTTLS 사용 여부 | `true` |
| `MAIL_STARTTLS_REQUIRED` | STARTTLS 를 꼭 써야 하는지. `true` 면 암호화가 안 될 때 평문으로 보내지 않고 발송 실패로 둠. `MAIL_STARTTLS` 를 `false` 로 바꾸면 이것도 `false` 로 적음(그대로 두면 메일이 나가지 않음) | `true` |
| `MAIL_FROM` | 발신 주소. `.env` 에는 비워 두고 `setup.sh` 가 `ENC(…)` 로 넣음. 비어 있으면 기본값 | `no-reply@mlsoft.com` |

- `MAIL_USERNAME`·`MAIL_FROM`·SMTP 비밀번호는 `setup.sh` 가 비어 있으면 넣을지 묻고(9장), 나중에는 `bash setup.sh encrypt-config` 로 넣거나 바꿉니다(11-2). SMTP 비밀번호는 `secrets/mail_password` 에 들어갑니다.
- **`MAIL_FROM` 을 비우면 `MAIL_USERNAME` 이 아니라 기본값 `no-reply@mlsoft.com` 이 발신 주소가 됩니다.** 보통은 `MAIL_FROM` 에 `MAIL_USERNAME` 과 같은 주소를 넣습니다. 발송 전용 계정을 쓰면 계정·발신 주소를 둘 다 그 주소로 넣습니다.
- 회사 메일 서버: 로그인 계정과 다른 발신 주소를 거절하는 곳이 있습니다(Office 365 등). 그 주소로 보내도 되는지 메일 담당자에게 확인합니다.
- 로그인 없이 받아 주는 사내 메일 서버(보통 25번 포트): `MAIL_AUTH=false`, `MAIL_STARTTLS=false`, `MAIL_STARTTLS_REQUIRED=false` 로 바꾸고, 메일 계정·비밀번호는 비우고 `MAIL_FROM` 만 회사가 허용한 주소로 넣습니다.
- 메일 서버가 STARTTLS 를 지원하는지 배포 전에 메일 담당자에게 확인합니다. 지원하지 않는데 기본값(`true`)으로 두면 메일이 나가지 않습니다.
- Gmail(Google Workspace 포함): 비밀번호는 계정 비밀번호가 아니라 2단계 인증을 켠 뒤 `https://myaccount.google.com/apppasswords` 에서 만든 **앱 비밀번호 16자리를 띄어쓰기 없이** 넣습니다. 발신 주소가 로그인 계정과 다르면 Gmail 이 로그인 계정 주소로 바꿔 보냅니다.
- 개발 때 쓴 개인 메일 계정과 개인 공휴일 API 키는 운영에 쓰지 않습니다.
- 메일 설정을 바꾼 뒤에는 backend 를 다시 만들어야 새 값을 읽습니다(`docker compose -f docker-compose.prod.yml up -d --force-recreate backend`). 다시 만든 직후 1~2분은 켜지는 중이라 화면·메일 링크가 응답하지 않을 수 있으니 `ps` 에서 `(healthy)` 를 본 뒤 씁니다.

### 8-3. 공휴일 API 설정
공공데이터포털 한국천문연구원 특일 정보 API(`getRestDeInfo`)로 공휴일을 `holidays` 표에 넣습니다. **폐쇄망에서는 이 API 에 닿지 않으므로 키를 비워 둡니다.** 그러면 10-3 의 고정 양력 공휴일 8일이 들어갑니다.
- 키를 쓸 때는 공공데이터포털에서 발급받은 **Decoding 키**를 씁니다(Encoding 키를 넣으면 이중 인코딩 오류가 납니다). 키는 `secrets/holiday_api_key` 에 암호문으로 두며, 넣기·바꾸기는 `bash setup.sh encrypt-config` 입니다(11-2).
- 키가 있으면 매일 00:10(Asia/Seoul)에 올해·내년 공휴일을 받아 오고, **시스템 관리 › 공휴일** 탭에서 연도별 조회와 수동 동기화도 할 수 있습니다.
- 매일 도는 작업 순서(Asia/Seoul): 00:10 공휴일 동기화 → 00:20 이벤트 로그 연도 칸 준비(올해·내년 칸이 없으면 만듦) → 01:00 연차 부여·재계산(기본값. 시스템 관리 › 연차 정책 탭에서 시각을 바꿀 수 있음) → 02:00 자동 백업(기본값으로 켜져 있음. 시스템 관리 › 백업에서 끄거나 시각을 바꿀 수 있음) → 04:30 비밀번호 재설정 링크 정리(쓴 링크와 기한이 지난 링크만 지움) → 09:00 연차 촉진 자동 발송(기본값으로 켜져 있음. 시스템 관리 › 촉진 · 미사용 › 자동 설정에서 끌 수 있음).
- 올해 공휴일이 하나도 없으면 앱이 시작할 때도 한 번 채웁니다. 키가 비어 있으면 올해 고정 양력 공휴일 8일 중 빠진 날짜가 있을 때도 시작할 때 채웁니다. 키가 있고 올해 공휴일이 이미 있으면 시작할 때 API 를 부르지 않습니다.
- 새 공휴일이 이미 신청된 휴가 기간에 걸리면 차감 일수를 자동 재계산해 잔액을 돌려주고 직원에게 알립니다(기간 전체가 공휴일이면 자동 취소). psql 로 직접 넣은 날짜는 다시 계산하지 않습니다(10-3).
- 키가 비어 있고 올해 고정 공휴일 8일이 모두 있으면 00:10 작업은 건너뜁니다(자동화 탭 "건너뜀(올해 고정 공휴일은 모두 있음)").

---

## 9. 2단계: setup.sh (설정 마무리 · 켜기)

`.env` 를 고친 뒤 설치 폴더에서, `whoami` 가 `root` 인 셸로 실행합니다. 새 버전으로 바꿀 때도 이 스크립트를 씁니다(12장).

```bash
# [서버]
cd /home/annual-leave/annual-leave
bash setup.sh
```

`setup.sh` 가 하는 일(이미지를 만들거나 내려받지 않습니다):
1. `.env`·`secrets/`·Docker 가 있는지 확인합니다. 없으면 "먼저 install.sh 를 실행하세요"로 멈춥니다.
2. 설치 폴더에 `images.tar` 가 있으면 Docker 에 넣고 지웁니다(새 버전일 때). 이미지 세 개가 모두 있는지 확인합니다.
3. 시크릿 파일 권한과 백업 폴더(`.env` 의 `BACKUP_DIR`)를 다시 맞춥니다.
4. 라이선스 값이 비어 있으면 계속할지 묻습니다.
5. DB 볼륨 상태를 보고 **DB 를 처음 만듭니다**(11-4). 볼륨이 없거나 비어 있으면 만들고, DB 가 이미 만들어져 있으면 건너뜁니다. 반쯤 만들어졌거나 상태를 확인하지 못하면 아무것도 지우지 않고 멈춥니다.
6. 평문으로 남은 설정값을 암호문(`ENC`)으로 바꿀지, 비어 있는 메일 계정·메일 비밀번호·공휴일 키를 지금 넣을지 묻습니다.
7. 컨테이너를 켤지 묻습니다(`y` → `docker compose -f docker-compose.prod.yml up -d`).

여러 번 실행해도 됩니다. 지금 폴더와 상관없이 자기가 든 설치 폴더에서 동작합니다.

**물음과 답** (조건이 맞지 않는 물음은 나오지 않습니다)

| 물음 | 나오는 때 | 답 |
|---|---|---|
| `그래도 계속할까요? [y/N]` | `.env` 의 `LICENSE_KEY`·`LICENSE_HOST` 가 비어 있을 때 | 라이선스를 아직 받지 못했으면 `y`(앱은 켜지지만 모든 기능이 막힘). 엔터만 누르면 멈춤. "비어 있습니다:" 뒤에 `LICENSE_HOST` 만 있으면, host 없이 발급한 라이선스는 `y` 로 계속해도 기능이 막히지 않지만 host 가 든 라이선스는 설치처 불일치로 막힘(발급 때 정한 host 를 적고 다시 실행) |
| `암호문(ENC)으로 바꿀까요? [Y/n]` | `.env`·`secrets/` 에 평문 값이 있을 때 | 엔터 |
| `지금 넣을까요? (평문으로 입력하면 ENC 로 저장) [y/N]` | 메일 계정·메일 비밀번호·공휴일 키 중 빈 것이 있을 때 | `y` → 아래 네 값을 차례로 물음 |
| `지금 컨테이너를 기동할까요? (.env 설정이 끝났을 때만) [y/N]` | 늘 | `y` |

"지금 넣을까요?"에서 묻는 값 — 따옴표 없이, 앞뒤 공백 없이 입력합니다(입력한 글자가 앞뒤 공백까지 그대로 저장됩니다). 엔터만 누르면 그 항목은 지금 값 그대로 둡니다.

| 물음 | 넣을 값 |
|---|---|
| 메일 계정 | 메일 서버에 로그인하는 아이디. 로그인 없는 사내 메일 서버면 엔터 |
| 메일 발신 주소 | 보통 메일 계정과 같은 주소(8-2) |
| 메일 계정 비밀번호 | 입력이 화면에 보이지 않습니다 |
| 공공데이터포털 Decoding 키 | 폐쇄망이면 엔터(비워 둠) |

공휴일 키가 비어 있으면 "지금 넣을까요?"는 `setup.sh` 를 실행할 때마다 나옵니다. 메일 값을 이미 넣었으면 `n`(또는 엔터)으로 넘깁니다.

**켜졌는지 확인**
```bash
# [서버] 설치 폴더에서
docker compose -f docker-compose.prod.yml ps
docker compose -f docker-compose.prod.yml logs backend | grep -E "암호화된 설정|Started"
```
- 세 컨테이너(`leave-postgres`, `leave-backend`, `leave-web`)가 모두 Up 이고 backend 가 `(healthy)` 여야 합니다. 켜지는 동안(1~2분)은 `(health: starting)` 입니다.
- 로그에 `암호화된 설정 N개를 풀었습니다` 와 `Started LeaveManagementApplication` 이 나와야 합니다.
- 켜기 물음에 `n` 으로 답했으면 나중에 `docker compose -f docker-compose.prod.yml up -d` 로 켭니다. DB 는 `setup.sh` 만 만듭니다. DB 를 만들기 전에 `up -d` 를 먼저 하면 postgres 가 멈춥니다(18장).

**설치 뒤에 쓰는 하위 명령** (설치 폴더에서. `images.tar` 가 있으면 먼저 넣습니다)
```bash
bash setup.sh encrypt-config        # 메일 계정·발신 주소·메일 비밀번호·공휴일 키 넣기·바꾸기(11-2)
bash setup.sh decrypt-config 이름   # 저장된 값을 평문으로 보기(화면에 평문이 나옴, 11-2)
bash setup.sh init-db               # DB 볼륨이 없거나 비었을 때 같은 DB 이름·사용자·비밀번호로 다시 만들기(11-4)
```

---

## 10. 접속과 처음 설정

### 10-1. 접속 (모드 B)
PC 브라우저에서 `http://<서버 IP>` 를 엽니다. 주소에 `http://` 까지 적고, 80 포트라 포트 번호는 붙이지 않습니다. 브라우저가 `https://` 로 바꾸면 열리지 않습니다.

- 방화벽에서 80 을 엽니다: `ufw allow 80/tcp`(Ubuntu, `ufw status` 가 active 일 때) / `firewall-cmd --permanent --add-service=http && firewall-cmd --reload`(CentOS 계열).
- 80·443 을 다른 프로그램(nginx, apache, 예전 `leave-web`)이 잡고 있으면 `leave-web` 이 켜지지 않습니다(16장, 18장).
- 안 열리면 어디서 막히는지 나눠 봅니다.
  ```bash
  # [서버] 서버 안에서 열리는지 (HTTP/1.1 200 이면 앱은 정상)
  curl -I http://localhost
  ```
  ```powershell
  # [PC] 서버 80 포트에 닿는지 (TcpTestSucceeded : False 면 방화벽·망 문제)
  Test-NetConnection <서버 IP> -Port 80
  ```

### 10-2. 처음 로그인
관리 전용 계정(시스템 관리자)은 직원이 아니며, DB 를 처음 만들 때(마이그레이션 V1) 이 계정과 최상위 부서 **"전체"** 가 함께 만들어집니다. 처음 아이디·비밀번호는 모든 설치가 같습니다.

```
아이디:   admin
비밀번호: admin1234!
```

**서버를 켠 직후 다른 사람보다 먼저 로그인해 아이디와 비밀번호를 바꿉니다.** 값이 모든 설치에서 같으므로 먼저 로그인한 사람이 관리 계정을 갖게 됩니다.

1. 처음 로그인하면 아이디와 비밀번호를 함께 바꾸는 창만 나옵니다. 바꾸기 전에는 다른 기능을 쓸 수 없습니다.
   - 현재 비밀번호, **새 아이디**, 새 비밀번호, 새 비밀번호 확인을 입력하고 **변경하고 다시 로그인** 을 누릅니다.
   - 새 아이디: `admin` 이 들어간 아이디(대소문자 무시, 예: `sysAdmin`)와 `@` 는 쓸 수 없고, 다른 사용자가 쓰는 아이디와 겹치면 안 됩니다. 255자까지.
   - 새 비밀번호: 평소 비밀번호 규칙을 따르고, 현재 비밀번호와 달라야 하며, 새 아이디와 `admin` 을 담을 수 없습니다.
   - 바꾸면 그 계정의 모든 로그인이 끝나고 로그인 화면으로 갑니다. **다음부터는 새 아이디로 로그인**합니다. 바꾼 아이디는 운영 › 시스템 관리 › 사용자 관리에서도 다시 바꿀 수 없으니 정확히 적어 둡니다.
2. 관리 전용 계정은 직원처럼 휴가를 쓸 수 있지만 리포트 엑셀·사용자 엑셀 내보내기·라이선스 인원 수에서는 빠지고, 퇴사 처리·역할 변경은 할 수 없습니다. 메일 주소가 없는 계정이라 비밀번호 재설정 메일을 받을 수 없으므로 비밀번호를 따로 안전하게 보관합니다(잊었을 때는 18장). 비밀번호는 그 뒤 **개인 설정 › 비밀번호** 에서 바꿉니다.
3. 부서 → 사용자 등록 순으로 시작합니다(**운영 › 시스템 관리** 를 누르면 나오는 두 번째 메뉴의 조직 묶음에서 부서 관리 → 사용자 관리. 최상위 부서 "전체" 는 이미 있으니 이름을 회사 이름으로 바꿔도 됩니다).
   - 사용자를 등록하면 서버가 임시 비밀번호를 만들어 **계정 생성 메일로만** 보냅니다(관리자는 값을 볼 수 없음, 8-2). 사용자는 첫 로그인 때 비밀번호를 바꿔야 합니다.
4. 처음 켤 때 기본 정책·휴가 종류(7종)·경조사/공가 규정이 자동으로 들어가고, 휴직 종류 5종(육아휴직 등)은 휴직 기능의 DB 변경(V38)이 적용될 때 한 번 들어갑니다(새 DB 와 새 버전으로 바꾼 기존 DB 모두. 지운 종류는 앱을 다시 켜도 되살아나지 않음). 장기근속 포상 규칙은 넣지 않으니 필요하면 **운영 › 관리 › 휴가 관리** 의 **포상 · 경조사 · 공가** 탭에서 등록합니다. 휴가 종류는 같은 휴가 관리의 탭, 휴직 종류는 **휴직 관리** 의 탭이고, **블랙아웃** 은 **운영 › 시스템 관리** 의 탭입니다.
5. 비밀번호를 잊은 직원은 로그인 화면의 **"비밀번호 찾기"** 를 쓰거나, 관리자가 운영 › 시스템 관리 › 사용자 관리에서 **재설정 메일 발송**을 실행합니다(재설정 링크는 30분 유효·1회용).

> 규칙: [처음 관리 계정 결정](../decisions/2026-11-12-initial-admin-account.md). 2026-11-12 전에 만든 백업은 복원할 수 없습니다(DB 기준 구조 V1 이 바뀜, 13장). 첫 로그인에서 관리 계정 아이디를 바꾸기 전에 만든 백업도 화면에서 복원할 수 없습니다(13장).

### 10-3. 공휴일 채우기
**시스템 관리 › 공휴일** 에서 올해 공휴일을 확인합니다. 공휴일 키가 비어 있으면 앱이 켜질 때와 매일 00:10 에 **날짜가 고정된 양력 공휴일 8일**(신정·삼일절·어린이날·현충일·광복절·개천절·한글날·크리스마스) 가운데 그해에 빠진 날짜만 채웁니다. 이미 있는 날짜는 다시 넣거나 이름을 바꾸지 않습니다. 새해 8일은 1월 1일 00:10 에 들어갑니다(키를 넣었는데 API 가 실패해도 같으며, 이때 자동화 탭에는 실패로 "공휴일 API 실패 → 고정 공휴일 n건 넣음"이 남습니다).

설날·추석·부처님오신날(음력), 대체공휴일, 선거일·임시공휴일은 **들어가지 않으므로** 해마다 psql 로 `holidays` 표에 직접 넣습니다.
```bash
# [서버] 날짜는 그해 달력에서 확인해 바꿈
docker exec leave-postgres psql -U leave -d annual_leave -c \
  "insert into holidays (holiday_date, name) values ('YYYY-MM-DD', '설날') on conflict (holiday_date) do nothing;"
```
- `-U`·`-d` 는 DB 사용자·이름의 평문입니다. 8-1 에서 바꾸지 않았으면 `leave`·`annual_leave` 이고, 확인은 `bash setup.sh decrypt-config POSTGRES_USER` / `POSTGRES_DB` 입니다.
- 다음 해 날짜를 미리 넣어 두어도 그해 고정 8일은 1월 1일 00:10 에 그대로 채워집니다.
- psql 로 넣은 날짜는 이미 신청된 휴가의 차감 일수를 다시 계산하지 않습니다. 직원들이 그해 휴가를 신청하기 전(예: 12월)에 넣어 둡니다.

### 10-4. 메일 확인
운영 › 시스템 관리 › 사용자 관리에서 사용자를 한 명 등록합니다. 그 사람에게 계정 안내 메일(임시 비밀번호)이 도착해야 합니다. 오지 않으면 18장 "메일"을 봅니다.

---

## 11. 비밀값과 설정값 암호화(ENC)

비밀번호와 키는 `.env` 가 아니라 설치 폴더의 `secrets/` 에 값 하나당 파일 하나로 둡니다. 이 가운데 **마스터 키만 평문**이고, 나머지 파일과 `.env` 의 DB 이름·사용자·메일 계정·발신 주소는 **암호문 `ENC(…)`** 입니다(2026-11-12). 앱은 켜질 때 마스터 키로 이 값들을 풉니다.

```
annual-leave/                     ← 설치 폴더
├── docker-compose.prod.yml
├── .env                          ← POSTGRES_DB·POSTGRES_USER·MAIL_USERNAME·MAIL_FROM 은 ENC(…)
├── backups/                      ← 백업 폴더(주인 uid 10001)
└── secrets/                      ← 폴더 700(root 만), 파일 644
    ├── master_key                ← 평문 마스터 키(16진수 64자리)
    ├── db_password               ← ENC(…)
    ├── mail_password             ← ENC(…) 또는 빈 파일
    └── holiday_api_key           ← ENC(…) 또는 빈 파일
```

### 11-1. 시크릿 파일
| 파일 | 내용 | 만드는 때 |
|------|------|-----------|
| `master_key` | **마스터 키**(16진수 64자리, 평문). 개인정보 칸과 모든 `ENC(…)` 설정값을 엽니다 | `install.sh` 처음 실행 때 무작위. 예전 `data_key` 가 있으면 같은 값을 복사 |
| `db_password` | DB 비밀번호(`ENC`) | `setup.sh` 가 DB 를 처음 만들 때 무작위 28자(11-4) |
| `mail_password` | SMTP 비밀번호(`ENC`) | 빈 파일. `setup.sh` 의 물음이나 `encrypt-config` 로 넣음 |
| `holiday_api_key` | 공공데이터포털 Decoding 키(`ENC`) | 빈 파일. 폐쇄망이면 비워 둠 |

- 네 파일은 비어 있어도 있어야 합니다. 파일이 없으면 컨테이너가 만들어지지 않습니다. 값은 컨테이너 안 `/run/secrets/` 로 backend 에만 넘어갑니다(postgres 에는 넘기지 않음, 11-4).
- 파일 644 는 컨테이너 안의 앱 계정이 읽어야 하기 때문이고, 폴더가 700 이라 서버의 다른 계정은 닿지 못합니다.
- `secrets/`·`.env` 는 git·공유 폴더·메신저에 올리지 않습니다.
- **`secrets/master_key` 는 사본을 서버 밖 안전한 곳에 따로 보관합니다(7장).** DB 의 이메일·이름·전화번호·각종 사유·알림·일정 제목·이벤트 로그와 `ENC` 설정값이 이 키로 암호화됩니다. 키를 잃으면 DB 와 백업의 그 칸, `.env`·`secrets/` 의 설정값을 풀 수 없습니다. 백업 파일은 따로 암호화하지 않으므로 옛 백업도 그때의 키로만 풀립니다.
- `master_key` 가 없거나 16진수 64자리가 아니면 백엔드가 켜지지 않습니다. **키를 바꾸지 않습니다.** 키를 바꾸는 기능은 없습니다.
- **키를 새로 만드는 조건:** `install.sh`·`setup.sh` 는 `master_key`·`data_key` 가 모두 없을 때만 새 키를 만듭니다. DB 볼륨(`annual-leave_pgdata`)이 이미 있으면 먼저 안을 읽기 전용으로 보고, **초기화된 DB 가 들어 있으면** 새 키로는 그 DB 를 풀 수 없으므로 멈춥니다(16장). 빈 볼륨이나 반쯤 만들어진 볼륨이면 데이터가 없으므로 새 키를 만듭니다. 안을 확인하지 못하면(postgres 이미지가 없음 등) 멈추고 확인 방법을 보여 줍니다.
- **예전 이름 `data_key`:** `secrets/data_key` 가 있는 서버는 `install.sh`·`setup.sh` 가 같은 값으로 `master_key` 를 만들고 `data_key` 는 그대로 둡니다(지우지 않습니다).
- `db_password` 는 파일만 바꾸면 안 됩니다. postgres 는 DB 를 처음 만들 때만 비밀번호를 정하므로, 파일만 바꾸면 앱이 DB 에 접속하지 못합니다. 바꿔야 하면 DB 안의 비밀번호(`ALTER USER`)를 먼저 바꾸고, 새 값의 암호문을 11-2 "도구를 직접 실행"으로 만들어 파일에 넣습니다.

### 11-2. 값 넣기 · 바꾸기 · 보기
```bash
# [서버] 설치 폴더에서
# 1) 메일 계정·발신 주소·메일 비밀번호·공휴일 키를 차례로 묻는다. 평문을 입력하면 ENC 로 저장된다. 엔터만 누르면 그대로 둔다
bash setup.sh encrypt-config
# 2) 앱은 켜질 때만 읽으므로 백엔드를 다시 만든다(restart 는 .env 의 새 값을 읽지 않음)
docker compose -f docker-compose.prod.yml up -d --force-recreate backend
```
- 입력 방법은 9장의 "지금 넣을까요?"와 같습니다. 항목 옆에 지금 상태(비어 있음, 암호화됨, 평문)가 보이고, 비밀번호·키는 입력이 화면에 보이지 않습니다.
- 평문은 명령 인자가 아니라 표준 입력으로 도구에 넘어가므로 셸 기록·프로세스 목록에 남지 않습니다. 도구는 서버에 Java 가 없으므로 백엔드 이미지 안의 `app.jar` 로 돌고, `--log-driver none` 이라 출력이 서버 로그(journald·syslog)에 남지 않습니다.
- 아직 한 번도 켜지 않았다면 2) 대신 9장의 켜기 물음이나 `up -d` 로 켭니다.
- 평문을 `.env`·파일에 직접 적어도 앱은 그대로 읽습니다(`ENC(` 로 시작하지 않으면 평문). `setup.sh` 를 다시 실행하면 평문으로 남은 값을 찾아 암호문으로 바꿀지 묻습니다.

**저장된 값 보기** (운영자 확인용, **화면에 평문이 나옵니다**. 주변과 화면 기록·공유에 주의합니다)
```bash
bash setup.sh decrypt-config POSTGRES_USER
# 이름: POSTGRES_DB POSTGRES_USER MAIL_USERNAME MAIL_FROM db_password mail_password holiday_api_key
```

**도구를 직접 실행** — `encrypt-config` 가 다루지 않는 값(예: `db_password`)의 암호문을 만들 때. 설치 폴더에서 실행하고, 출력된 `ENC(v1:…)` 한 줄을 파일에 넣습니다.
```bash
IFS= read -rsp '값: ' V; echo
printf '%s' "$V" | docker run --rm -i --log-driver none --network none --entrypoint java \
  -v "$(pwd)/secrets/master_key:/run/keys/master_key:ro,z" annual-leave-backend \
  -Dloader.main=com.company.leave.common.crypto.ConfigCipherTool -cp /app/app.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher encrypt --key-file /run/keys/master_key
unset V
```
`encrypt` 를 `decrypt` 로 바꾸면 반대로 풉니다.

### 11-3. ENC 방식과 보관
- **모양:** `ENC(v1:Base64)`. 마스터 키에서 설정 전용 키를 따로 뽑아(개인정보 칸 키와 다름) AES-256-GCM 으로 암호화합니다. 같은 값도 매번 다른 암호문이 됩니다. `v1:` 은 키 버전입니다.
- **대상:** `.env` 의 `POSTGRES_DB`·`POSTGRES_USER`·`MAIL_USERNAME`·`MAIL_FROM`, `secrets/` 의 `db_password`·`mail_password`·`holiday_api_key`. 접속 주소·포트·라이선스 등 나머지 `.env` 값은 평문입니다.
- **앱이 켜질 때** 환경변수·secret 파일·설정 파일 어디서 왔든 `ENC(` 로 시작하는 값을 마스터 키로 풉니다. 풀지 못하면(키가 다름, 값이 잘림·바뀜) 켜지지 않고 로그에 **설정 이름만** 남깁니다. 예: `설정 'MAIL_FROM'(systemEnvironment)의 암호화 값(ENC)을 풀지 못했습니다: 암호문을 풀지 못했습니다(키가 다르거나 값이 바뀌었습니다)`.
- **보관:** 평문으로 남는 것은 `secrets/master_key` 하나이고, 폴더를 root 만 들어갈 수 있게(700) 잠급니다. 회사 키 관리 방식을 들이기 전까지 쓰는 임시 방식입니다.
- 서버 root 는 `master_key` 를 읽을 수 있어 `ENC` 값도 풀 수 있습니다. 서버 root 접근을 꼭 필요한 사람으로 줄입니다. `ENC` 는 `.env`·`secrets/` 만 따로 새거나(복사·백업·화면 공유) 사람이 볼 때를 막습니다. 서버 보안은 17장을 참고합니다.
- 규칙: [설정값 암호화 결정](../decisions/2026-11-12-config-encryption.md).

### 11-4. DB 처음 만들기 · DB 볼륨 다시 만들기
postgres 공식 이미지는 DB 이름·사용자·비밀번호를 **데이터 폴더가 비어 있을 때 처음 한 번만** 쓰고, `ENC` 암호문은 풀 수 없습니다. 그래서 `docker-compose.prod.yml` 은 postgres 에 이 값들을 넘기지 않고, 처음 만들기는 `setup.sh` 가 합니다.

- **첫 설치:** `setup.sh` 가 DB 볼륨(`annual-leave_pgdata`)이 없으면 `.env` 의 평문 이름·사용자(없으면 `annual_leave`·`leave`)와 무작위 비밀번호로 postgres 를 한 번 띄워 DB 를 만듭니다. 평문은 root 만 읽는 임시 파일(`secrets/.init.*`, 600)로만 넘기고, 끝나면 임시 파일과 임시 컨테이너를 지웁니다. SSH 가 끊기거나(HUP) `Ctrl+C`(INT)·`kill`(TERM)로 끝나도 그 자리에서 지우고, `kill -9`·전원 끊김으로 남았으면 남은 임시 폴더는 다음 `install.sh`·`setup.sh` 실행 때, 남은 임시 컨테이너(`leave-postgres-init`)는 다음 `setup.sh` 실행 때 멈추고 지웁니다(2026-11-20 점검 L7).
  - 세 값의 암호문은 **DB 를 만들기 전에** `.env`·`secrets/db_password` 에 먼저 적습니다. 도중에 끊겨도 다시 실행하면 적어 둔 같은 이름·사용자·비밀번호를 씁니다.
  - 볼륨이 이미 있으면 안을 봅니다: 초기화가 끝났으면 건너뛰고, 비어 있으면 그 볼륨에 만들고, **반쯤 만들어졌으면 아무것도 지우지 않고 멈춥니다**(18장). 상태를 확인하지 못했을 때(postgres 이미지가 없거나 Docker 가 응답하지 않음)도 멈추고 "DB 볼륨(…)의 상태를 확인하지 못했습니다"를 띄웁니다. `docker images` 에 postgres 이미지가 있는지 확인한 뒤 다시 실행합니다.
  - 한계: 초기화의 앞부분이 끝난 뒤 DB·사용자를 만드는 중에 끊긴 볼륨은 "초기화됨"으로 보입니다. 이때는 앱이 DB 에 접속하지 못하니 아래처럼 볼륨을 지우고 `init-db` 를 다시 합니다.
- 볼륨이 빈 채로 `docker compose … up -d` 를 하면 postgres 가 `Database is uninitialized and superuser password is not specified` 로 멈춥니다(암호문으로 DB 를 만들지 않게 일부러 그렇게 둠). 그때는 `bash setup.sh init-db` 를 실행합니다.
  - 이 상태의 `leave-postgres` 는 재시작 정책 때문에 멈췄다 켜지기를 되풀이합니다. `setup.sh` 는 빈 볼륨에 DB 를 만들기 전에 그 볼륨을 붙인 컨테이너(`leave-postgres`)를 먼저 멈추고 지워, 두 postgres 가 같은 데이터 폴더를 함께 열지 않게 합니다("DB 볼륨(…)을 붙이고 있던 컨테이너(leave-postgres)를 멈추고 지웠습니다"). 빈 볼륨이라 지워지는 데이터는 없고, DB 를 만든 뒤 `docker compose -f docker-compose.prod.yml up -d` 가 다시 만듭니다.
- **볼륨을 다시 만들 때(재설치·볼륨 손상·DB 를 통째로 새로 시작):**
  ```bash
  # [서버] 설치 폴더에서
  # 0) 데이터를 살릴 백업이 있는지 먼저 확인(13장). 볼륨을 지우면 DB 안의 모든 데이터가 사라짐
  docker compose -f docker-compose.prod.yml stop web backend postgres
  docker compose -f docker-compose.prod.yml rm -f postgres
  docker volume rm annual-leave_pgdata
  # 1) 같은 DB 이름·사용자·비밀번호로 빈 DB 를 다시 만든다(.env·secrets 의 ENC 를 풀어 씀)
  bash setup.sh init-db
  # 2) 켜기 → 빈 DB 면 앱이 표를 만든다(Flyway). 데이터를 되돌리려면 13장 "앱이 고장 났을 때 서버에서 직접 복원"
  docker compose -f docker-compose.prod.yml up -d
  ```
  - `secrets/master_key` 는 그대로 둡니다. 복원할 백업은 같은 마스터 키로 만든 것이어야 개인정보 칸을 읽을 수 있습니다.
  - `.env` 의 `POSTGRES_DB`·`POSTGRES_USER` 를 바꾸고 싶으면 1) 전에 평문으로 고쳐 적습니다. `init-db` 가 그 이름으로 만들고 다시 암호문으로 바꿉니다.

---

## 12. 운영 명령과 상태 확인

모두 설치 폴더(`/home/annual-leave/annual-leave`)에서 실행합니다.

| 할 일 | 명령 | 설명 |
|---|---|---|
| 상태 보기 | `docker compose -f docker-compose.prod.yml ps` | 세 컨테이너가 켜져 있는지, backend 가 `(healthy)` 인지 |
| 앱 로그 보기 | `docker compose -f docker-compose.prod.yml logs -f backend` | 계속 보여 줌. 그만 보려면 `Ctrl+C` |
| Caddy 로그 보기 | `docker compose -f docker-compose.prod.yml logs --tail 200 web` | 사이트가 안 열리는데 앱은 멀쩡할 때 |
| `.env` 를 고친 뒤 켜기 | `docker compose -f docker-compose.prod.yml up -d` | 바뀐 컨테이너만 새로 만듦. `BACKUP_DIR` 을 바꿨으면 대신 `bash setup.sh` |
| 백엔드 다시 만들기 | `docker compose -f docker-compose.prod.yml up -d --force-recreate backend` | `encrypt-config` 로 값을 바꾼 뒤 |
| 멈추기 / 다시 켜기 | `docker compose -f docker-compose.prod.yml stop` / `start` | 컨테이너는 그대로 둠 |
| 전부 끄기 | `docker compose -f docker-compose.prod.yml down` | 컨테이너만 지움. DB 데이터·백업 파일은 남음 |
| DB 에 들어가기 | `docker exec -it leave-postgres psql -U leave -d annual_leave` | 나가기 `\q`. `-U`·`-d` 는 DB 사용자·이름의 평문(`decrypt-config` 로 확인). 개인정보 칸은 암호문으로 보임 |

- `docker compose -f docker-compose.prod.yml down -v` 는 DB 데이터(`annual-leave_pgdata`)까지 지워 되돌릴 수 없습니다. 처음부터 다시 설치할 때가 아니면 쓰지 않습니다. 지운 뒤에는 바로 켜지 말고 `bash setup.sh init-db` 로 빈 DB 를 먼저 만든 다음 `up -d` 로 켭니다.
- 상태 확인: `curl http://localhost/actuator/health`(모드 B)에 `{"status":"UP"}` 이 나와야 합니다(DB 연결 포함, 메일 상태는 보지 않음).
- 앱 정보: 시스템 관리자로 로그인한 브라우저에서 `/actuator/info` 를 열면 앱 이름·설명·빌드 시각(`build.time`, UTC)이 나옵니다. 로그인하지 않으면 401, 다른 역할(인사관리자 포함)은 403 입니다. 어느 빌드가 켜져 있는지 확인할 때 씁니다.
- **컨테이너 로그는 컨테이너마다 최대 30MB** 만 남습니다(10MB 파일 3개, `docker-compose.prod.yml` 의 `x-logging`). 넘치면 가장 오래된 파일부터 지워지므로 오래된 로그는 남지 않습니다. 조사에 필요한 로그는 바로 파일로 옮겨 둡니다(`docker compose -f docker-compose.prod.yml logs --no-color backend > backend-$(date +%F).log`). 컨테이너를 새로 만들면(`up -d` 로 바뀐 경우, `--force-recreate`, `down`) 그 컨테이너의 이전 로그도 함께 지워집니다.
  - 이 한도는 서버 Docker 의 기본 로그 설정(`/etc/docker/daemon.json`)과 상관없이 세 컨테이너에 적용됩니다. 이 설정이 든 `docker-compose.prod.yml` 로 처음 `up -d` 할 때 세 컨테이너가 한 번씩 새로 만들어집니다.
- 켤 때 로그에서 확인할 줄: `암호화된 설정 N개를 풀었습니다`(ENC 를 풂, 이름만 나옴), `Successfully applied … migration` / `No migration necessary`(DB 구조를 바꿨는지), `Started LeaveManagementApplication`(다 켜짐).
  ```bash
  docker compose -f docker-compose.prod.yml logs backend | grep -E "암호화된 설정|migration|Started LeaveManagementApplication"
  ```

---

### 12-1. 새 버전으로 바꾸기와 되돌리기

DB 데이터·`.env`·`secrets/`·`backups/` 는 그대로 두고 이미지와 설치 파일만 바꿉니다. **`install.sh` 는 다시 실행하지 않습니다.**

```bash
# [서버] ① 옛 설치 묶음 이름을 바꿔 남겨 둔다(되돌릴 때 씀)
cd /home/annual-leave
mv annual-leave-release.tar annual-leave-release.old.tar
```
- **[PC]** 3-2 로 새 `annual-leave-release.tar` 를 만들고 4장과 같이 `/home/annual-leave/` 로 옮깁니다.
- **② 백업:** 화면의 **시스템 관리 › 백업** 에서 "지금 백업"을 만듭니다. 새 버전이 DB 구조를 바꾼 뒤 되돌릴 때 이 백업을 씁니다.

```bash
# [서버] ③ 지금 이미지에 :old 이름표를 붙인다(새 이미지를 넣으면 :latest 가 새 이미지로 옮겨 감)
docker image tag annual-leave-backend:latest annual-leave-backend:old
docker image tag annual-leave-web:latest annual-leave-web:old
# ④ 새 묶음을 같은 자리에 푼다(기존 설치 폴더에 겹쳐 풀림. 옵션은 6장과 같음: root 소유·폴더 755·파일 644)
cd /home/annual-leave
tar --no-same-owner --no-same-permissions -xf annual-leave-release.tar
ls -ld annual-leave                                                        # drwxr-xr-x … root root
# ⑤ 다시 켜기: 새 images.tar 를 넣고 지운 뒤 컨테이너를 바꿔 켠다. "지금 넣을까요?" 는 엔터, 켜기는 y
cd annual-leave
bash setup.sh
# ⑥ 확인
docker image ls annual-leave-backend                                       # latest 와 old 의 IMAGE ID 가 달라야 함
docker compose -f docker-compose.prod.yml ps                              # backend 가 (healthy)
docker compose -f docker-compose.prod.yml logs backend | grep -i migrat   # DB 구조가 바뀌었는지
```
- ④에서 바뀌는 것은 묶음에 든 파일(`images.tar`, `docker-compose.prod.yml`, `install.sh`, `setup.sh`, `install-common.sh`)뿐이고 `.env`·`secrets/`·`backups/` 는 그대로 남습니다(`package-deploy.ps1` 이 이 셋이 묶음에 들어가지 않았는지 확인). `docker-compose.prod.yml` 을 직접 고쳐 썼다면 덮어써지므로 다시 고칩니다.
- ⑤에서 앱이 켜지면서 Flyway 가 DB 구조 변경을 적용합니다(데이터 보존). DB 는 이미 있으므로 만들지 않습니다. 화면 수정도 같은 이미지에 들어 있어 따로 배포하지 않습니다.
- backend 가 새로 만들어지지 않고 그대로면 `docker compose -f docker-compose.prod.yml up -d --force-recreate backend web` 으로 다시 만듭니다.
- 2026-11-20 부터 컨테이너가 망 둘(`annual-leave_front`·`annual-leave_back`)로 나뉩니다(보안 점검 L8). 그 전 버전에서 바꾸면 ⑤가 세 컨테이너를 새로 만들어 새 망에 붙입니다(데이터는 그대로). 예전 망 `annual-leave_default` 는 남아 있어도 상관없고, 지우려면 `docker network rm annual-leave_default` 입니다(쓰는 컨테이너가 있으면 지워지지 않음). 확인: `docker network ls | grep annual-leave` 에 `front`·`back` 이 보이면 됩니다.
- 브라우저에 예전 화면이 남아 보일 수 있으므로 확인은 시크릿 창에서 합니다. 업데이트 뒤 로그인이 풀리면 다시 로그인합니다.

**되돌리기** — ⑥의 로그로 나뉩니다. 설치 폴더에서 실행합니다.

| 경우 | 할 일 |
|---|---|
| DB 구조가 바뀌지 않았다(`No migration necessary`) | `:old` 이름표를 `:latest` 로 다시 붙이고 켭니다(아래 세 줄) |
| DB 구조가 바뀌었다(`Successfully applied … migration`) | 이미지만 되돌리면 안 됩니다. 옛 버전은 바뀐 DB 를 몰라 켜지지 않거나 저장할 때 오류가 납니다. 아래 두 줄로 이름표를 되돌린 뒤, ②의 백업을 13장 "앱이 고장 났을 때 서버에서 직접 복원" 1)~5)로 넣고 `up -d` 로 켭니다. 화면 복원은 쓸 수 없습니다(새 버전 화면에서 복원하면 Flyway 가 DB 를 다시 새 구조로 바꿈) |

```bash
# [서버] 설치 폴더에서
docker image tag annual-leave-backend:old annual-leave-backend:latest
docker image tag annual-leave-web:old annual-leave-web:latest
docker compose -f docker-compose.prod.yml up -d
```
새 버전이 `docker-compose.prod.yml` 이나 설치 스크립트도 바꿨다면, ①에서 남긴 옛 묶음을 `/home/annual-leave` 에서 `tar --no-same-owner --no-same-permissions -xf annual-leave-release.old.tar` 로 풀고(2026-11-20 전에 만든 옛 묶음도 이 옵션이면 root 소유·755/644 로 풀림) `bash setup.sh` 를 실행해 옛 이미지와 함께 되돌립니다.

> 사내 전용 배포라 코드 난독화는 하지 않습니다(17장).

---

## 13. 데이터베이스 백업 / 복구

```bash
# [서버] 백업: 로그인 세션 표는 내용을 빼고, root 만 읽는 파일(600)로 만든다. "백업 성공"이 나와야 함
(umask 077; set -o pipefail; docker exec leave-postgres pg_dump -U leave \
  --exclude-table-data=spring_session --exclude-table-data=spring_session_attributes annual_leave \
  | gzip > leave_$(date +%F).sql.gz) && echo "백업 성공"

# 복구 (빈 DB 에만 씀. 데이터가 있는 DB 는 아래 "앱이 고장 났을 때 서버에서 직접 복원")
gunzip -c leave_2026-07-07.sql.gz | docker exec -i leave-postgres psql -U leave -d annual_leave
```
> `leave`·`annual_leave` 는 DB 사용자·이름의 평문입니다. `.env` 에는 암호문이므로 `bash setup.sh decrypt-config POSTGRES_USER` / `POSTGRES_DB` 로 확인해 바꿔 넣습니다(11-2).
> 세션 표(`spring_session`)의 세션 ID 는 평문이고 그 값이 곧 로그인 쿠키입니다. 그대로 덤프하면 파일을 읽은 사람이 덤프 직후 그 사람으로 접속할 수 있어 내용을 뺍니다(표는 남음, 복구 뒤에는 모두 다시 로그인). 화면 백업과 아래 직접 복원의 백업도 같은 표를 뺍니다(2026-11-20 점검 L6). 파일은 전 직원 정보가 든 것이므로 600 으로 두고 서버 밖으로 옮길 때도 접근을 제한합니다.
> DB 데이터는 Docker 볼륨 `annual-leave_pgdata`, 인증서는 `annual-leave_caddy_data` 에 저장됩니다. 볼륨을 지웠으면 11-4 로 빈 DB 를 다시 만든 뒤 복구합니다.
> 백업의 개인정보 칸(이메일·이름·사유 등)은 암호문입니다. 복원하는 서버의 `secrets/master_key`(예전 `data_key`)가 백업을 만든 서버와 같아야 읽을 수 있습니다. 서버 명령으로 복원하면 키가 달라도 복원은 되지만 개인정보 칸을 읽지 못해 로그인할 수 없습니다.
> 화면 복원(시스템 관리 › 백업)은 복원 전에 백업 안의 암호화된 값 하나를 지금 키로 풀어 보고, 풀리지 않으면 "다른 서버(다른 마스터 키)에서 만든 백업이라 복원할 수 없습니다"로 멈춥니다(DB 는 그대로, 2026-11-20 점검 L3). 다른 서버의 백업을 꼭 써야 하면 그 서버의 `secrets/master_key` 를 이 서버에 두어야 합니다. 위 명령과 아래 "서버에서 직접 복원"에는 이 확인이 없습니다.

### 화면에서 백업 (시스템 관리 › 백업)
- 인사관리자·시스템 관리자가 "지금 백업"을 누르면 서버의 백업 폴더에 `annual_leave_날짜_시각_manual.dump` 파일이 생깁니다. 내려받기·삭제·복원은 시스템 관리자만 할 수 있습니다.
- **백업 폴더 기본 위치는 설치 폴더 안 `backups/`(`/home/annual-leave/annual-leave/backups`) 입니다.** `.env` 의 `BACKUP_DIR` 이 비어 있으면 이 위치이고, `install.sh`·`setup.sh` 가 만들어 둡니다.
  - 새 버전 묶음을 풀어도(12-1) `backups/` 는 지워지지 않습니다(묶음에 들어 있지 않음).
  - **설치 폴더(`annual-leave`)를 지우면 백업도 함께 사라집니다.** 서버를 다시 설치할 때는 `backups/` 를 먼저 다른 곳에 복사해 둡니다.
  - 서버 디스크가 망가지면 서버 안의 백업도 함께 잃습니다. **백업 사본은 서버 밖(다른 서버·NAS·외장 저장소)에도 정기적으로 따로 보관합니다**(`.dump` 와 같은 이름의 `.json` 을 함께 옮김). 사본은 전 직원 정보가 든 파일이므로 접근을 제한합니다.
- 다른 디스크·NAS 에 두려면 `.env` 에 `BACKUP_DIR=/백업/전용/폴더` 를 적고 `bash setup.sh` 를 실행합니다(다시 켤 때부터 그 폴더를 씀). `setup.sh` 는 그 폴더의 주인을 통째로 앱 계정으로 바꾸므로, 아래 경우에는 **아무것도 바꾸지 않고 멈춥니다**:
  - `/` 로 시작하지 않는 경로, `..`·`.`·`//` 가 든 경로, 공백·`#`·`$`·따옴표·`\`·`:` 가 든 값
  - `/`·`/var`·`/home`·`/etc` 같은 시스템 폴더 자체. 링크(심볼릭 링크)로 그런 폴더를 가리켜도 실제 위치로 검사합니다
  - 설치 폴더 자체나 그 상위 폴더(예: `/home/annual-leave`), `secrets/` 안
  - **이미 파일이 든 폴더인데 주인이 앱 계정(uid 10001)이 아닌 곳**(예: `/var/backups`). 안내대로 `ls -la` 로 안을 확인하고, 백업 전용 새 폴더를 적거나 `BACKUP_DIR` 을 비웁니다. 예전부터 쓰던 백업 폴더가 맞으면 직접 `chown -R 10001:10001 <폴더>` 한 뒤 다시 실행합니다
- **이 폴더의 주인은 앱 계정(uid 10001)이어야 합니다.** 주인이 root 이면 "백업 폴더를 만들 수 없습니다(권한 확인)" 오류가 납니다. `install.sh`·`setup.sh` 가 실행할 때마다 준비하므로, 주인이 틀어졌으면 `bash setup.sh` 를 다시 실행합니다.
- uid 10001 은 컨테이너 안의 앱 계정 번호이고 서버에서도 같은 번호로 보입니다. 서버에 uid 10001 을 쓰는 계정(사내 LDAP 계정 등)이 있으면 그 계정도 백업을 읽고 `import/` 에 파일을 넣을 수 있어, `install.sh`·`setup.sh` 가 "uid 10001 계정(이름)이 있습니다"로 경고합니다(멈추지는 않음, 2026-11-20 점검 L9). `getent passwd 10001` 로 확인하고, 누가 쓰는 계정인지 서버 담당자와 확인합니다.
- 내용 확인: `docker exec leave-backend pg_restore --list /backups/파일이름.dump`
- **자동 백업**: 같은 화면에서 켜고 끄며 실행 시각(cron 6칸: 초 분 시 일 월 요일, 예 `0 0 2 * * *`)·보관 기간(기본 6개월, 이 기간 안의 자동 백업은 모두 남고 더 오래된 것만 지움)을 정합니다. 기본은 매일 02:00. 실패하면 시스템 관리자·인사관리자에게 앱 알림이 가고, 메일은 인사관리자에게만 갑니다(시스템 관리자 주소로는 메일을 보내지 않음).
- 백업마다 같은 이름의 `.json`(만든 시각·종류·DB 버전·크기·SHA-256)이 함께 생깁니다. 백업 파일을 옮길 때 같이 옮깁니다.
- **화면에서 복원**(시스템 관리자): 목록의 "복원" → 확인 창에서 "복원" 입력. 복원 직전 상태를 `..._pre-restore.dump` 로 먼저 저장하고, 복원하는 동안 다른 사용자에게는 "시스템 점검 중"이 보이며, 끝나면 모든 사용자가 다시 로그인해야 합니다.
  - 2026-11-12 이전에 만든 백업은 복원할 수 없습니다(그날 DB 기준 구조 V1 이 바뀜). 확인 창에서 "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다…"로 거절하고, 복원 전 백업도 만들지 않으며 DB 는 그대로입니다. 백업 안의 DB 구조 기록(Flyway 체크섬)이 지금 앱과 다른 백업도 같은 확인에서 거절합니다.
  - 처음 관리 계정(아이디 `admin`)을 첫 로그인에서 바꾸기 전에 만든 백업도 복원할 수 없습니다. 복원하면 `admin` / 처음 비밀번호가 되살아나기 때문입니다. 확인 창에서 "처음 관리 계정을 바꾸기 전에 만든 백업이라 복원할 수 없습니다…"로 거절하고 DB 는 그대로입니다.
- **다른 서버의 백업 불러오기**: 파일을 백업 폴더 안 `import/`(기본은 설치 폴더 안 `backups/import/`)에 넣으면(이름은 영문·숫자·`._-` 와 `.dump`) 화면의 "가져온 파일"에 보이고 복원할 수 있습니다. 화면에서 올리는 기능은 일부러 두지 않았습니다.
  ```bash
  # [서버] 설치 폴더에서 (BACKUP_DIR 을 적었다면 backups 대신 그 경로)
  cp 받은파일.dump backups/import/ && chown 10001:10001 backups/import/받은파일.dump
  ```

### 앱이 고장 났을 때 서버에서 직접 복원
화면에 들어갈 수 없을 때 서버에서 명령으로 복원합니다. 아래 `leave` / `annual_leave` 는 `.env` 의 `POSTGRES_USER` / `POSTGRES_DB` 값의 평문입니다. `.env` 에는 암호문이므로 `bash setup.sh decrypt-config POSTGRES_USER` / `decrypt-config POSTGRES_DB` 로 확인하고(화면에 평문이 나옴), 다르면 바꿔서 입력합니다. 모든 명령은 설치 폴더에서 root 로 실행합니다.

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

# 3) 백업 파일을 DB 컨테이너로 복사하고 정상 파일인지 확인 (표 목록이 나오면 정상)
docker cp "$FILE" leave-postgres:/tmp/restore.dump
docker exec leave-postgres pg_restore --list /tmp/restore.dump | head

# 4) 한 트랜잭션으로 복원: 모든 표 지우기 → 백업 내용 넣기. 중간에 오류가 나면 전부 되돌아가 DB 는 그대로
docker exec leave-postgres pg_restore --no-owner -f /tmp/restore.sql /tmp/restore.dump
docker exec leave-postgres sh -c "printf 'DROP SCHEMA public CASCADE;\nCREATE SCHEMA public;\n' > /tmp/reset.sql"
docker exec leave-postgres psql -X -q -o /dev/null -v ON_ERROR_STOP=1 --single-transaction -U leave -d annual_leave \
  -f /tmp/reset.sql -f /tmp/restore.sql && echo "복원 성공"
docker exec leave-postgres rm -f /tmp/restore.dump /tmp/restore.sql /tmp/reset.sql

# 5) 로그인 세션 정리 (복원된 직원·권한으로 다시 로그인하게)
docker exec leave-postgres psql -U leave -d annual_leave -c "DELETE FROM spring_session"

# 6) 서비스 시작 (백업이 이전 버전이면 앱이 시작하며 지금 버전으로 자동 변환)
#    새 버전을 되돌리는 중이면(12-1) start 대신 :old 이름표를 :latest 로 붙인 뒤 up -d
docker compose -f docker-compose.prod.yml start backend web

# 7) 확인
docker compose -f docker-compose.prod.yml logs --tail=50 backend   # "Started LeaveManagementApplication" 이 보이면 정상
```
- 4)에서 "복원 성공"이 안 나오고 오류가 보이면 DB 는 복원 전 그대로입니다. 6)으로 서비스만 다시 켜고 오류 내용을 확인합니다.
- 복원 뒤 브라우저에서 로그인해 데이터가 그 시점으로 돌아왔는지 확인합니다. 되돌리려면 2)에서 만든 파일로 같은 순서를 반복합니다.
- 백업이 지금 앱보다 새 버전이면 앱이 켜지지 않습니다. `secrets/master_key`(예전 `data_key`)는 백업을 만든 서버와 같아야 합니다.
- 2026-11-12 이전에 만든 백업을 이 방법으로 넣으면 앱이 켜지지 않습니다(Flyway 가 V1 체크섬이 다르다고 멈춤). 이런 백업은 쓰지 말고, 이미 넣었다면 2)에서 만든 파일로 같은 순서를 반복합니다.

### (선택) 로컬 테스트 데이터 옮기기
> 검증용 서버에만 씁니다. **운영 서버에는 쓰지 않습니다.** 로컬 테스트 데이터와 테스트 계정이 운영 DB 에 섞입니다.
> 로컬 DB 의 개인정보 칸은 로컬 키(`backend/application-secret.yml` 의 `app.crypto.key`)로 암호화되어 있습니다. 서버의 `secrets/master_key` 가 그 키와 같지 않으면 옮긴 데이터의 개인정보 칸을 읽지 못합니다.
> 덤프는 평문 SQL 파일입니다(비밀번호 해시·부서·휴가 기록 등). 위 백업처럼 로그인 세션 표는 내용을 빼고, 서버에 옮기자마자 root 만 읽는 파일(600)로 바꾸며, DB 에 넣은 뒤에는 서버와 PC 의 파일을 모두 지웁니다.

```powershell
# [PC] -f 로 파일에 바로 쓴다(PowerShell 5.1 에서 > 로 받으면 파일 인코딩이 바뀌어 psql 이 읽지 못함)
$env:PGPASSWORD='leave1234'
& "C:\Program Files\PostgreSQL\16\bin\pg_dump.exe" -U leave -h localhost `
  --exclude-table-data=spring_session --exclude-table-data=spring_session_attributes `
  -f "$env:USERPROFILE\Desktop\leave_dump.sql" annual_leave
Remove-Item Env:PGPASSWORD
scp "$env:USERPROFILE\Desktop\leave_dump.sql" root@<서버 IP>:/home/annual-leave/   # root 접속이 막혀 있으면 4장처럼 옮김
```
```bash
# [서버] DB 가 비어 있을 때 권장
chmod 600 /home/annual-leave/leave_dump.sql          # 옮기자마자 root 만 읽게
docker exec -i leave-postgres psql -U leave -d annual_leave < /home/annual-leave/leave_dump.sql
rm -f /home/annual-leave/leave_dump.sql              # 넣은 뒤 지움
```
```powershell
# [PC] 서버에 넣은 뒤 PC 의 파일도 지움
Remove-Item "$env:USERPROFILE\Desktop\leave_dump.sql"
```

---

## 14. 라이선스 키

고객사마다 라이선스를 **발급**하고 서버에서 **집행**합니다(만료일·최대 사용자 수·설치처 고정).

### 발급 (벤더 PC 에서, 비공개 키 필요)
```powershell
# [PC]
cd <프로젝트 폴더>
.\gradlew.bat :backend:compileJava
java -cp backend\build\classes\java\main com.company.leave.license.tool.LicenseTool `
     issue "<PRIVATE_KEY>" "고객회사명" 2027-12-31 50 leave.고객도메인.com
# 출력된 라이선스 문자열을 고객에게 전달
```
> `<PRIVATE_KEY>` 는 `LICENSE-PRIVATE-KEY.txt` 에 보관된 발급용 키입니다(서버에 두지 않습니다).
> 새 키 쌍이 필요하면 `... LicenseTool keygen` 으로 만든 뒤 공개키를 `LicenseService.PUBLIC_KEY_B64` 에 넣고 다시 빌드합니다.

### 집행 (서버 `.env`) — 필수
```ini
LICENSE_KEY=<발급받은 라이선스 문자열>
LICENSE_HOST=leave.고객도메인.com
```
- `LICENSE_HOST` 는 발급 때 지정한 host 와 같아야 합니다. 라이선스에 host 가 있으면 비워 두어도 설치처 불일치로 막힙니다(8-1). 불일치 사유는 발급 host 값을 보이지 않고, 두 값은 백엔드 로그 `[LICENSE] 설치처 불일치` 줄에 있습니다.
- 라이선스는 **항상 집행**됩니다(on/off 옵션 없음). 유효한 키가 없거나 만료·위조·설치처 불일치면 라이선스 상태 조회(`GET /api/license`)를 뺀 모든 API 가 403 `LICENSE_INVALID` 이므로 로그인도 되지 않습니다. 만료 30일 전부터 화면 위에 경고가 보입니다. 상태와 차단 사유는 `GET /api/license` 로 확인합니다.
- 라이선스 키의 형식·서명·설치처는 **앱이 켜질 때 한 번만** 읽으므로(만료일은 켜져 있는 동안에도 매번 보아, 만료일이 지나면 바로 막힙니다), 키를 바꾸면 `.env` 수정 뒤 `docker compose -f docker-compose.prod.yml up -d` 로 다시 켭니다. 서명만 확인하므로 인터넷이 필요 없습니다. 자세한 발급 절차는 [LICENSING.md](LICENSING.md).

---

## 15. 나중에 HTTP → HTTPS 전환 (모드 B → 모드 A)

Caddy 가 인증서를 자동으로 받으려면 서버가 인증서 발급 기관(인터넷)에 닿고, 도메인이 서버를 가리켜야 합니다. 폐쇄망에서는 쓸 수 없습니다.

1. 도메인 A 레코드 → 서버 IP 를 설정하고, 방화벽에서 80·443 을 엽니다.
   ```bash
   nslookup leave.회사.com     # 결과 IP 가 서버 IP 여야 함
   ```
2. `.env` 세 줄을 바꿉니다(라이선스를 도메인 host 로 발급했으면 `LICENSE_HOST` 도).
   ```ini
   SITE_ADDRESS=leave.회사.com
   APP_ORIGIN=https://leave.회사.com
   SESSION_COOKIE_SECURE=true
   ```
3. 다시 켭니다.
   ```bash
   # [서버] 설치 폴더에서
   docker compose -f docker-compose.prod.yml up -d
   docker compose -f docker-compose.prod.yml logs -f web     # certificate obtained 류 메시지 확인
   ```
   데이터는 그대로 유지됩니다. 인증서는 `annual-leave_caddy_data` 볼륨에 보관됩니다.

---

## 16. 예전 설치가 남아 있을 때

서버에 예전 버전 연차관리가 다른 폴더에 설치된 채 남아 있으면, 새 설치와 **컨테이너 이름(`leave-web`·`leave-backend`·`leave-postgres`), 포트(80·443), DB 볼륨 이름(`annual-leave_pgdata`)** 이 같아 함께 쓸 수 없습니다. 이때 `install.sh`·`setup.sh` 는 아래처럼 멈추거나 경고하고, 아무것도 지우지 않습니다.
- "DB 볼륨(annual-leave_pgdata)에 이미 만들어진 DB 가 있는데 마스터 키 … 가 없습니다" — 예전 DB 가 든 볼륨이 있어 새 마스터 키를 만들지 않고 멈춤
- "이 설치 폴더(…)가 아닌 곳에서 만든 컨테이너가 있습니다: leave-postgres(/…/annual-leave) …" — 다른 폴더에서 만든 같은 이름의 컨테이너가 있음

**먼저 할 일** — 정리하기 전에 예전에 설치한 사람(또는 서버 관리자)에게 그 설치를 지금도 쓰는지, 그 데이터가 필요한지 물어 확인하기를 권장합니다. **지금도 쓰고 있으면 멈추거나 지우지 않습니다.** 같은 서버에서 두 설치를 함께 켤 수 없으므로 다른 서버에 설치하거나, 예전 설치를 그만 쓰기로 정할 때까지 새 설치를 멈춥니다.

예전 설치를 더 쓰지 않으면, 그 안의 데이터를 새 버전에서 계속 쓸지에 따라 아래 둘 중 하나만 합니다.
- **지워도 상관없다**(예: 테스트용으로 설치한 것) → 경우 1: 예전 설치를 지우고 빈 DB 로 새로 설치합니다.
- **쓰지는 않지만 데이터는 이어 쓰고 싶다** → 경우 2: 새로 설치하지 않고 예전 설치 폴더에서 새 버전으로 바꿉니다(12-1).

### 경우 1. 지워도 상관없다

예전 컨테이너·DB 볼륨·이미지를 이름을 적어 지우고 빈 DB 로 새로 설치합니다. 예전 설치 폴더는 지우지 않습니다. 그 안의 `secrets/` 에 예전 키가 있습니다.

**① (선택) 덤프 받기** — 혹시 몰라 데이터를 남기려면 지우기 전에 받습니다. `<사용자>`·`<DB이름>` 은 경우 2 ①처럼 봅니다.
```bash
# [서버]
docker stop leave-web leave-backend                   # 쓰기를 막고 재시작 반복을 멈춤
docker start leave-postgres                           # 멈춰 있으면
docker exec leave-postgres pg_dump -U <사용자> -d <DB이름> -Fc > ~/old-annual-leave-$(date +%F).dump
ls -lh ~/old-annual-leave-*.dump                      # 0 바이트면 지우지 말고 멈춤
chmod 600 ~/old-annual-leave-*.dump
```
덤프의 개인정보는 예전 키로만 풀립니다. 나중에 예전 설치 폴더를 지울 때는 그 `secrets/` 를 덤프와 함께 서버 밖 안전한 곳에 옮겨 보관합니다. V1 체크섬이 `268516109` 인 덤프는 새 버전에 복원할 수 없는 기록 보관용입니다.

**② 지우기** — 예전 이미지 ID 를 적어 두고 하나씩 지웁니다.
```bash
# [서버]
docker inspect leave-backend leave-web --format '{{.Image}}'   # 예전 이미지 ID 두 개를 적어 둠
docker rm -f leave-web leave-backend leave-postgres     # 예전 컨테이너 3개만
docker volume rm annual-leave_pgdata                     # 예전 DB 볼륨
docker image rm <적어 둔 이미지 ID>                       # 이름이 붙은 새 이미지는 지우지 않음
```
인증서 볼륨(`annual-leave_caddy_data`, `annual-leave_caddy_config`)은 새 설치가 그대로 쓰므로 남깁니다.

**③ 포트 확인** — `ss -ltnp | grep -E ':(80|443) '` 에 아무것도 나오지 않아야 합니다. `docker-proxy` 가 보이면 다른 컨테이너가 80·443 을 쓰고 있습니다(`docker ps --format '{{.Names}} {{.Ports}}'` 로 확인). nginx·apache 면 18장 "포트 충돌". 그 뒤 2장으로 돌아가 설치를 이어 합니다. 이미 묶음을 풀고 `install.sh` 가 멈춘 경우면 7장 `bash install.sh` 부터 다시 합니다.

### 경우 2. 데이터만 이어 쓰고 싶다

새로 설치하지 않습니다. 예전 설치 폴더에서 새 버전으로 바꾸면 그 폴더의 키·`.env`·DB 가 그대로 이어집니다. 먼저 새 버전이 그 DB 를 읽을 수 있는지 V1 체크섬으로 봅니다.

**① 예전 설치 폴더와 DB 사용자·이름**
```bash
# [서버]
docker inspect leave-postgres --format '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}'
OLD=/home/annual-leave_bak/annual-leave   # 예시. 예전 파일이 실제로 있는 폴더로 바꿈
ls "$OLD/secrets"                          # master_key 또는 data_key 가 보여야 함
grep -E '^(POSTGRES_USER|POSTGRES_DB)=' "$OLD/.env"   # 평문(예: leave · annual_leave)이면 그대로 씀
# ENC(…) 이면 예전 폴더에서 푼다(그 폴더의 secrets/master_key 로 풀림)
cd "$OLD" && bash setup.sh decrypt-config POSTGRES_USER && bash setup.sh decrypt-config POSTGRES_DB
```
`docker inspect` 는 컨테이너를 만들 때의 폴더를 보여 줍니다. 그 뒤 폴더 이름을 바꿨으면 `OLD` 에는 바꾼 경로를 넣습니다. 보여 준 경로가 새 설치 폴더일 수 있습니다.

**② V1 체크섬**
```bash
# [서버]
docker start leave-postgres                           # 멈춰 있으면
docker exec leave-postgres psql -U <사용자> -d <DB이름> -Atc "SELECT checksum FROM flyway_schema_history WHERE version = '1'"
```
- `268516109`: 2026-11-12 전에 만든 DB 입니다. DB 기준 구조(`V1__baseline.sql`)가 바뀌어 새 버전이 Flyway 검사(`Validate failed`)에서 멈춥니다(13장). 이어 쓸 수 없으므로 경우 1 로 갑니다. 데이터를 남기려면 ① 덤프를 받습니다.
- `501736798`: 이어 쓸 수 있습니다. ③으로 갑니다.

**③ 예전 설치 폴더에서 새 버전으로 바꾸기** — 12-1 순서대로 하되 아래만 다릅니다.
- ①·④의 `/home/annual-leave` 대신 예전 설치 폴더의 한 단계 위(`$OLD/..`, 예: `/home/annual-leave_bak`)에 새 묶음을 두고 풉니다. 예전 설치 폴더 이름은 `annual-leave` 그대로 둡니다. DB 볼륨 이름이 폴더 이름에서 나옵니다.
  - 그 한 단계 위 폴더(`$OLD/..`)도 6장의 `/home/annual-leave` 와 같이 root 소유이고 그룹·다른 사람 쓰기 권한이 없어야 합니다. `install.sh`·`setup.sh` 는 설치 폴더의 바로 위 폴더가 그렇지 않으면 "설치 폴더를 품은 폴더(…)의 주인이 root 가 아니거나 다른 계정이 쓸 수 있어 멈춥니다"로 아무것도 바꾸지 않고 멈춥니다. 풀기 전에 `ls -ld "$OLD/.."` 가 `drwxr-xr-x … root root` 인지 보고, 아니면 다른 계정이 그 안을 바꾸지 않았는지 확인한 뒤 `chown root:root "$OLD/.." && chmod 755 "$OLD/.."` 로 바로잡습니다. 다른 계정의 홈 폴더처럼 주인을 바꾸면 안 되는 폴더이면 바꾸지 말고 서버 관리자와 설치 위치를 먼저 정합니다.
- ②의 화면 백업을 만들 수 없으면 경우 1 ① 덤프로 대신합니다.
- ③의 이름표는 새 이미지를 이미 넣었으면(`install.sh` 를 실행했으면) `latest` 가 새 이미지입니다. 이때는 예전 컨테이너의 이미지 ID 에 붙입니다.
  ```bash
  docker image tag $(docker inspect leave-backend --format '{{.Image}}') annual-leave-backend:old
  docker image tag $(docker inspect leave-web --format '{{.Image}}') annual-leave-web:old
  ```
- 새 설치 자리(`/home/annual-leave/annual-leave`)에 이미 묶음을 풀었으면 그 폴더에서는 `setup.sh` 를 실행하지 않습니다. 폴더 이름이 같아 같은 DB 볼륨을 씁니다. 다른 이름으로 바꿔 둡니다.

12-1 ⑤에서 `setup.sh` 가 "이 설치 폴더(…)가 아닌 곳에서 만든 컨테이너가 있습니다"를 띄울 수 있습니다(폴더 이름을 바꾼 경우). 경고만 하고 그대로 이어 갑니다. 12-1 ⑥ 확인에서 backend 가 `(healthy)` 이고 화면에 예전 직원·휴가 기록이 보여야 합니다. 이후 업데이트도 이 폴더에서 합니다.

**공유 서버에서 쓰지 않을 명령** — 같은 서버의 다른 프로그램 컨테이너·데이터까지 지웁니다.
| 쓰지 않을 명령 | 이유 |
|---|---|
| `docker system prune` (`-a`, `--volumes` 포함) | 멈춰 있는 모든 컨테이너, 쓰지 않는 모든 이미지·네트워크(·볼륨)를 지움 |
| `docker volume prune` | 지금 컨테이너에 붙어 있지 않은 **모든** 볼륨(다른 프로그램의 DB 포함)을 지움 |
| `docker container prune` | 멈춰 있는 **모든** 컨테이너를 지움 |
| `docker rm -f $(docker ps -aq)` | 서버의 **모든** 컨테이너를 지움 |
| 다른 폴더에서 `docker compose down -v` | 그 폴더의 compose 프로젝트(다른 프로그램일 수 있음)와 그 볼륨을 지움 |

---

## 17. 서버 보안

서버(root)를 장악당하면 앱 코드와 실행 중인 키를 숨길 수 없습니다. 그래서 먼저 서버에 아무나 들어오지 못하게 막고(17-1~17-4), 그다음 꺼진 서버나 디스크가 나가도 읽지 못하게 합니다(17-5). 사내 전용 배포라 코드 난독화는 하지 않습니다.

### 17-1. SSH 잠그기

```bash
# [서버] 키 로그인만 허용하고 비밀번호 로그인과 root 로그인을 막는다
nano /etc/ssh/sshd_config
#   PasswordAuthentication no
#   PermitRootLogin no
systemctl restart ssh            # CentOS 계열은 sshd
```

- 접속은 SSH 키로만 합니다. 개인키는 담당자 PC 에만 둡니다.
- root 로그인을 막으면 다른 계정으로 접속한 뒤 `sudo -i` 로 root 가 됩니다(2장, 4장).
- 바꾸기 전에 키 로그인이 되는지 다른 창에서 먼저 확인합니다. 확인 없이 막으면 서버에 들어갈 수 없게 됩니다.

### 17-2. 방화벽

```bash
# [서버] Ubuntu (CentOS 계열은 firewall-cmd)
ufw default deny incoming
ufw allow 22/tcp                 # 가능하면 사내 관리 PC 주소만 허용
ufw allow 80/tcp
ufw allow 443/tcp                # 모드 A 일 때만
ufw enable
```

- 5432(DB)·8080(백엔드)은 외부에 열지 않습니다. 기본 구성에서 두 포트는 컨테이너 안에서만 쓰이고 서버 밖으로 열려 있지 않습니다.
- Docker 가 연 포트(`docker-compose.prod.yml` 의 80·443)는 ufw 규칙보다 먼저 처리되어 ufw 로 막거나 좁혀지지 않습니다(위에서 `ufw allow 443/tcp` 를 빼도 443 은 열려 있습니다). 접속할 수 있는 주소를 좁히려면 iptables 의 `DOCKER-USER` 체인에 규칙을 넣거나, `docker-compose.prod.yml` 의 `ports` 에 받을 주소를 적습니다(예: `"<서버의 사내망 IP>:80:80"`). compose 파일은 새 버전 묶음을 풀 때 덮어써지므로(12-1) 고쳤으면 다시 고칩니다.

### 17-3. 보안 업데이트와 로그인 공격 막기

- 서버 운영체제 보안 업데이트를 정기적으로 적용합니다. 폐쇄망 서버는 인터넷이 없으므로 사내 패키지 저장소가 있으면 그것으로 `unattended-upgrades`(자동 보안 업데이트)를 켜고, 없으면 서버 담당 부서의 방식대로 주기적으로 적용합니다.
- SSH 로그인을 계속 틀리는 주소를 막으려면 `fail2ban` 을 설치하고 켭니다(`systemctl enable --now fail2ban`). 폐쇄망 서버는 Docker 처럼 PC 에서 설치 파일을 받아 옮겨 설치합니다(3-1).

### 17-4. 최소 권한

- 설치·운영은 root 로 합니다(`whoami` 가 `root`). docker 그룹에는 아무도 넣지 않습니다. docker 그룹 계정은 sudo 없이 컨테이너 안의 `/run/secrets/master_key` 를 읽을 수 있습니다.
- 서버 root 로 들어올 수 있는 사람을 꼭 필요한 사람으로 줄입니다. root 는 `master_key` 와 `ENC` 값을 모두 풀 수 있습니다(11-3).
- 서버에 소스와 라이선스 발급용 비공개 키를 두지 않습니다(14장).

### 17-5. 디스크 암호화

- 서버를 설치할 때 디스크를 LUKS 로 암호화하면, 꺼진 서버나 디스크를 도난당하거나 버릴 때 내용을 읽을 수 없습니다.
- 켜진 서버에서 root 가 뚫리면 디스크는 이미 풀린 상태라 막지 못합니다. 디스크 암호화는 "꺼진 서버·디스크" 에 대한 방어입니다.
- 앱 백업 파일(`pg_dump`)은 따로 암호화하지 않습니다. 개인정보 칸은 이미 암호문이고 나머지는 ID·날짜·숫자입니다. 백업 사본을 서버 밖에 둘 때는 접근을 제한한 곳에 둡니다(13장).

### 17-6. 배포 전 보안 체크리스트

- [ ] SSH 는 키 로그인만, 비밀번호·root 로그인 차단(17-1)
- [ ] 서버 디스크 암호화(17-5), 운영체제 보안 업데이트 방식 정함(17-3)
- [ ] 관리자 처음 아이디(`admin`)·비밀번호 변경(첫 로그인 때 강제, 10-2). 바꾼 아이디·비밀번호는 따로 안전하게 보관
- [ ] `.env`·`secrets/` 의 DB 이름·사용자·비밀번호, 메일 계정·발신 주소·비밀번호, 공휴일 키가 `ENC(…)` 인지(`setup.sh` 를 다시 실행하면 평문을 찾아 물음, 11장)
- [ ] 라이선스 발급용 비공개 키는 서버 밖에 보관(14장)
- [ ] DB 비밀번호는 `secrets/` 파일(무작위·암호문), 폴더 `700`·파일 `644`(11-1)
- [ ] `secrets/`·`.env` 는 git·공유 폴더에서 제외
- [ ] `secrets/master_key`(마스터 키: 개인정보 칸과 ENC 설정값을 여는 키) 사본을 서버 밖에 따로 보관(7장)
- [ ] 방화벽은 22·80(모드 A 는 443 도)만 개방. 5432·8080 은 외부에 열지 않음(기본 구성이 열지 않음)
- [ ] 정기 DB 백업(시스템 관리 › 백업의 자동 백업, 기본 매일 02:00, 또는 cron)
- [ ] 백업 사본을 서버 밖에도 보관(기본 백업 폴더는 설치 폴더 안 `backups/` 라 서버·설치 폴더와 함께 사라짐, 13장)
- [ ] 서버 시각 확인(`date`). 연차 부여·공휴일 채우기·자동 백업이 서버 시각으로 돌므로, 폐쇄망 서버는 사내 시간 서버에 맞춤
- [ ] 메일 설정 후 계정 메일 수신·스팸함 확인(10-4)

> ❓ 아직 정하지 않은 운영 항목(앱의 DB 슈퍼유저 접속, 모드 B 평문, Caddy 컨테이너 root 실행, pg 클라이언트 최소 버전)은 [보안 점검 2026-10-13](../decisions/2026-10-13-security-review.md)을 참고합니다.

---

## 18. 문제 해결

여기에 없는 문제는 먼저 `docker compose -f docker-compose.prod.yml ps` 로 컨테이너 상태를, `logs backend` 로 마지막 오류를 봅니다. 더 자세한 조치는 개발자 문서 3-13 에 있습니다.

### Docker 설치
| 증상 | 원인 / 조치 |
|------|------------|
| `dpkg -i` 가 `dependency problems` 로 멈추고 `Package … is not installed` 가 나옴 | Docker 가 필요로 하는 OS 패키지(대개 `iptables`·`nftables`)가 없습니다. `dpkg -l iptables nftables apparmor` 로 빠진 것을 보고(줄 맨 앞이 `ii` 면 설치됨), 서버와 같은 OS 버전(`VERSION_CODENAME`)용 `.deb` 를 PC 에서 받아(Ubuntu 는 `https://packages.ubuntu.com/<VERSION_CODENAME>/<패키지 이름>` 의 amd64) `docker-packages` 에 넣고 `dpkg -i ./*.deb` 를 다시 실행합니다. 사내 OS 저장소가 되면 `apt-get -f install` |
| `dpkg -i` 가 `dependency problems` 로 멈추고 `Version of … on system is …` 가 나옴 | 위쪽 `depends on 이름 (>= 요구 버전)` 의 이름이 문제의 파일이고, 서버에 있는 그 패키지가 요구 버전보다 옛 것입니다. Docker 설치 파일 다섯 개 중 하나를 가장 최신 버전으로 받지 않았는지 확인합니다. 3-1 의 다운로드 목록은 이름순이라 숫자 크기순이 아니며, 예를 들어 `2.10.0` 이 `2.2.0` 보다 앞에 나옵니다. 가장 최신 파일을 받아 `docker-packages` 에 넣고, 같은 이름의 옛 버전 파일은 폴더에서 뺀 뒤 `dpkg -i ./*.deb` 를 다시 실행합니다. 어느 패키지가 문제인지는 `dpkg -i ./*.deb 2>&1 | grep -B1 -A3 "depends on"` 로 봅니다(설치를 한 번 더 실행하므로 Docker 가 아직 켜지지 않았을 때만). |
| 컨테이너가 `apparmor_parser: executable file not found` 로 켜지지 않음 | `apparmor` 패키지가 없습니다. 위와 같은 방법으로 받아 `dpkg -i ./apparmor_*.deb` 뒤 `systemctl restart docker` |
| `dpkg -i` 가 `conflicts with` 로 멈춤 | OS 저장소의 `docker.io`·`docker-compose`·`podman-docker`·`containerd`·`runc` 나 snap 의 docker 가 있습니다. `dpkg -l docker.io docker-compose podman-docker containerd runc`, `snap list docker` 로 보고 깔린 것만 지운 뒤 다시 설치합니다. 그 Docker 로 다른 프로그램이 돌 수 있으니 서버 담당자에게 먼저 확인합니다 |
| `install.sh` 가 "Docker 가 없습니다"로 멈춤 | 5-1 대로 Docker 를 먼저 설치합니다 |
| `install.sh` 가 "Docker 가 켜져 있지 않습니다"로 멈춤 | `systemctl enable --now docker` 로 켠 뒤 다시 실행합니다 |
| `install.sh` 가 "Docker 는 있지만 compose 플러그인(docker compose)이 없습니다"로 멈춤 | 5-2 대로 `docker-compose-plugin` 을 설치합니다 |

### 옮기기와 설치 스크립트
| 증상 | 원인 / 조치 |
|------|------------|
| PC 의 `package-deploy.ps1` 이 백엔드 이미지 만들기에서 "PGDG 서명 키 지문이 예상과 다릅니다(받은 값: …)"로 멈춤 | PostgreSQL 공식 저장소(PGDG)가 서명 키를 바꿨거나, 받은 키 파일이 바뀌었습니다. 결과 파일은 만들어지지 않습니다. `https://www.postgresql.org/download/linux/ubuntu/` 의 "Verify the key" 에 실린 지문이 "받은 값"과 같은지 확인하고, 같을 때만 `backend/Dockerfile`(`Dockerfile.source` 도)의 `PGDG_KEY_FINGERPRINT` 값을 새 지문으로 고친 뒤 다시 만듭니다. 다르면 고치지 않고 개발 담당자에게 알립니다 |
| PC 의 `package-deploy.ps1` 이 "백엔드 이미지 만들기"·"웹 이미지 만들기"에서 멈춤 | `--pull` 로 바탕 이미지를 매번 새로 받으므로 PC 가 인터넷(Docker Hub)에 닿아야 합니다. Docker Desktop 이 켜져 있는지, 인터넷 연결을 확인하고 다시 실행합니다 |
| 묶음 풀기(6장의 `tar`)가 `unexpected EOF` 로 멈춤 | 옮기는 도중 파일이 잘렸습니다. 서버의 `ls -l` 크기와 PC 의 파일 크기를 비교하고 4장대로 다시 옮깁니다 |
| "images.tar 를 Docker 에 넣지 못했습니다"로 멈춤 | `images.tar` 가 깨졌을 수 있습니다(스크립트는 이때 파일을 지우지 않음). 설치 묶음을 다시 옮겨 6장부터 다시 합니다 |
| "이미지가 없습니다: …"로 멈춤 | `images.tar` 가 빠졌거나 Docker 에 넣지 못했습니다. PC 에서 만든 설치 묶음을 다시 옮겨 풀고 다시 실행합니다 |
| `setup.sh` 가 "먼저 install.sh 를 실행하세요"로 멈춤 | `.env`·`secrets/` 가 없습니다. 새 서버면 `bash install.sh`(7장)부터 하고, `.env` 를 고친 뒤 `setup.sh` 를 다시 실행합니다 |
| `install.sh` 가 ".env 가 이미 있습니다"라고 끝남 | 정상입니다. `.env` 를 덮어쓰지 않습니다. `bash setup.sh` 를 실행합니다. 처음부터 다시 만들려면 `.env` 를 다른 이름으로 옮긴 뒤 `install.sh` 를 실행합니다(DB 를 이미 만들었다면 `POSTGRES_DB`·`POSTGRES_USER` 의 `ENC(…)` 값을 새 `.env` 에 옮겨 적어야 접속됩니다) |
| `ls` 에 `.env` 가 안 보임 | 숨김 파일이라 `ls -a` 로 보입니다. 여는 방법은 8-1 |
| `install.sh` 가 "DB 볼륨(…)에 이미 만들어진 DB 가 있는데 마스터 키 … 가 없습니다"로 멈춤 | 예전 설치의 DB 볼륨이 남아 있습니다. 그 설치의 키가 있으면 `secrets/master_key` 에 넣고 다시 실행하고, 예전 설치가 남은 경우면 16장대로 정리합니다 |
| "볼륨 안을 확인하지 못했습니다" 또는 "DB 볼륨(…)의 상태를 확인하지 못했습니다"로 멈춤 | 볼륨 안을 보는 데 쓰는 postgres 이미지가 없거나 Docker 오류입니다. `docker images` 에 `postgres`(16-alpine)가 있는지 보고, 없으면 설치 묶음을 다시 옮겨 6장부터 다시 합니다 |
| "이 설치 폴더(…)가 아닌 곳에서 만든 컨테이너가 있습니다" 경고 | 다른 폴더에 설치한 예전 연차관리 컨테이너가 남아 있습니다. 그대로 켜면 `Conflict. The container name "/leave-…" is already in use` 나 포트 80·443 충돌로 켜지지 않습니다. 16장대로 정리합니다 |
| `setup.sh` 가 라이선스를 묻고 멈춤 | `.env` 의 `LICENSE_KEY`·`LICENSE_HOST` 가 비어 있습니다. 채운 뒤 다시 실행하거나, 라이선스 없이 먼저 설치만 하려면 `y` 로 계속합니다(앱은 켜지지만 모든 기능이 막힘, 14장) |
| `setup.sh` 가 "DB 볼륨(…)이 반쯤 만들어진 채로 남아 있습니다"로 멈춤 | DB 만들기가 도중에 끊겼습니다. 데이터가 없는 새 설치라면 `docker compose -f docker-compose.prod.yml rm -sf postgres && docker volume rm annual-leave_pgdata` 뒤 `bash setup.sh init-db`(11-4) |
| `setup.sh` 가 "DB 를 만들지 못했습니다"로 멈춤 | DB 가 3분 안에 켜지지 않았습니다. 함께 나온 로그 마지막 30줄로 원인을 보고, `docker volume rm annual-leave_pgdata` 뒤 `bash setup.sh init-db` 로 다시 만듭니다(같은 이름·사용자·비밀번호를 씀) |
| `install.sh`·`setup.sh` 가 "다른 계정이 고칠 수 있어 멈춥니다"로 멈춤 | 설치 폴더·스크립트·compose·`.env`·`secrets/` 중 주인이 root 가 아니거나 그룹·다른 사람이 쓸 수 있는 것이 있습니다(나온 목록). 예전 묶음을 옵션 없이 푼 경우입니다. 6장 "예전 묶음을 이미 푼 서버"대로 바로잡고 다시 실행합니다 |
| "설치 폴더를 품은 폴더(…)의 주인이 root 가 아니거나 다른 계정이 쓸 수 있어 멈춥니다" | `/home/annual-leave` 를 다른 계정이 쓸 수 있습니다. 설치 폴더 안 파일이 바뀌지 않았는지 확인한 뒤(걱정되면 6장 명령으로 묶음을 다시 풂) `chown root:root /home/annual-leave && chmod 755 /home/annual-leave` 하고 다시 실행합니다 |
| "uid 10001 계정(…)이 있습니다" 경고 | 그 계정도 백업 폴더를 읽을 수 있습니다. 누가 쓰는 계정인지 서버 담당자와 확인합니다(13장) |
| "남은 임시 폴더를 지웠습니다" / "남은 임시 컨테이너(leave-postgres-init)를 멈추고 지웠습니다" 경고 | 지난번 `setup.sh` 의 DB 만들기가 도중에 강제로 끝났습니다. 남은 평문 임시 파일과 임시 컨테이너를 지운 것이므로 그대로 이어 갑니다. DB 볼륨 상태는 `setup.sh` 가 이어서 확인합니다(11-4) |
| `install.sh`·`setup.sh` 가 `BACKUP_DIR(…)` 로 멈춤 | 백업 폴더로 쓸 수 없는 경로입니다(시스템 폴더, 설치 폴더나 그 상위, 파일이 든 남의 폴더 등). 아무것도 바뀌지 않았습니다. `.env` 의 `BACKUP_DIR` 을 비우거나 백업 전용 폴더로 고친 뒤 다시 실행합니다(13장) |

### 켜기와 설정
| 증상 | 원인 / 조치 |
|------|------------|
| postgres 가 "superuser password is not specified" 로 멈춤 | DB 볼륨이 비어 있습니다. `bash setup.sh init-db` 로 만든 뒤 `up -d` 로 켭니다(11-4). 멈췄다 켜지기를 되풀이하는 `leave-postgres` 는 `setup.sh` 가 DB 를 만들기 전에 멈추고 지웁니다 |
| 백엔드가 켜지지 않고 로그에 "암호화된 설정(ENC)…" / "…의 암호화 값(ENC)을 풀지 못했습니다" | 로그에 나온 설정 이름의 값이 다른 마스터 키로 만들어졌거나 잘렸습니다. `secrets/master_key` 가 그 값을 만들 때의 키인지 확인하고, 아니면 `encrypt-config` 로 다시 넣습니다(11-2, 11-3) |
| `secret file … master_key not found` 로 켜지지 않음 | 2026-11-12 전 설치입니다. 설치 폴더에서 `bash setup.sh` 를 실행하면 `data_key` 와 같은 값으로 `master_key` 를 만듭니다(11-1) |
| DB 연결 실패 | `bash setup.sh decrypt-config` 로 `db_password`·`POSTGRES_USER`·`POSTGRES_DB` 가 DB 를 만들 때 값과 같은지 확인합니다(11-2). DB 비밀번호는 DB 를 처음 만들 때만 정해지므로, 나중에 파일만 바꿨다면 11-1 대로 맞춥니다 |
| 설정을 바꿨는데 반영되지 않음 | 앱은 켜질 때만 읽습니다. `docker compose -f docker-compose.prod.yml up -d --force-recreate backend`. `restart` 는 `.env` 의 새 값을 읽지 않습니다 |
| 로그에 "HikariPool … Thread starvation or clock leap detected" | 서버(VM)가 잠깐 멈췄거나 시계가 건너뛴 것입니다. 한 번이면 무시해도 되고, 자주 나오면 `free -h`·`docker stats --no-stream` 으로 메모리·CPU 를, `date` 로 서버 시각을 확인합니다 |

### 접속과 로그인
| 증상 | 원인 / 조치 |
|------|------------|
| 브라우저에서 화면이 열리지 않음 | 10-1 의 `curl -I http://localhost`·`Test-NetConnection` 으로 어디서 막히는지 봅니다. 방화벽 80 개방, 주소에 `http://` 까지 적었는지 확인합니다 |
| 포트 충돌(80/443) | 서버의 nginx·apache 를 멈춥니다(`systemctl stop nginx`). 예전 `leave-web` 이면 16장 |
| 로그인한 뒤 곧바로 로그인 화면으로 돌아감 | HTTP(모드 B)인데 `SESSION_COOKIE_SECURE` 가 `true` 입니다. `.env` 에서 `false` 로 바꾸고 `up -d` 로 다시 켭니다 |
| 모든 기능이 막히고 403 `LICENSE_INVALID` | 라이선스가 없거나 만료·host 불일치입니다. `GET /api/license` 의 사유를 보고 `.env` 를 고친 뒤 `up -d`(14장) |
| 502 Bad Gateway / 화면이 계속 로딩만 됨 | backend 가 아직 켜지는 중(1~2분)입니다. `ps` 에서 backend 가 `(healthy)` 가 된 뒤 다시 엽니다. 메일의 비밀번호 재설정 화면은 열자마자 주소에서 토큰을 지우므로 새로 고침하지 말고 메일의 링크를 다시 누릅니다 |
| 업그레이드 후 로그인 풀림 | 다시 로그인합니다 |
| 새 버전을 올렸는데 화면·동작이 예전 그대로 | `docker image ls annual-leave-backend` 의 `latest` CREATED 가 PC 에서 설치 묶음을 만든 시각인지 봅니다. 아니면 새 묶음이 제대로 옮겨졌는지 확인하고 12-1 ④부터 다시 합니다. 이미지는 새것인데 backend 가 그대로면 `up -d --force-recreate backend web`. 브라우저는 시크릿 창으로 확인합니다 |
| (모드 B) 앱 설치(PWA)가 안 됨 | HTTP 에서는 서비스 워커가 동작하지 않습니다. 정상이며 기능에는 지장이 없습니다 |
| 관리 전용 계정의 비밀번호를 잊음 | 이메일이 없어 재설정 메일을 받을 수 없습니다. 개발자 문서 3-13-10 의 DB 직접 수정 절차를 따릅니다 |

### 메일과 공휴일
| 증상 | 원인 / 조치 |
|------|------------|
| 메일이 안 옴 | `.env` 의 `MAIL_*` 와 `decrypt-config MAIL_USERNAME` 등으로 값을 확인하고, 백엔드 로그의 "메일 발송 실패"와 이벤트 로그의 "메일 발송" 기록을 봅니다. 고쳤다면 `up -d --force-recreate backend`(8-2, 11-2) |
| 로그에 "메일 발송 실패 (MailAuthenticationException)" | 메일 서버가 계정·비밀번호를 거절했습니다. Gmail 이면 앱 비밀번호 16자리(띄어쓰기 없이)를 `encrypt-config` 로 넣고 `up -d --force-recreate backend`(8-2) |
| 엑셀 내려받기(연차현황표·사용자 엑셀)만 누를 때마다 2~3초 걸림 | 정상입니다. 엑셀은 비밀번호 메일이 메일 서버에 넘어간 뒤에야 파일을 주므로, 메일 서버에 접속해 보내는 시간만큼 기다립니다. Gmail 같은 바깥 메일 서버는 접속과 암호화 연결에만 1초 남짓 걸립니다. 다른 메일은 처리 뒤 따로 보내므로 화면이 기다리지 않습니다. 10초 넘게 걸리거나 "비밀번호 메일을 보내지 못해 파일을 내려보내지 않았습니다"가 나오면 위의 "메일이 안 옴"대로 확인합니다 |
| 받는 메일의 보낸 사람이 `MAIL_FROM` 이 아니라 메일 계정 주소 / 메일 서버가 발신 주소를 거절 | Gmail 은 로그인 계정 주소로 바꿔 보냅니다(정상). Office 365 등은 다른 발신 주소를 거절합니다. `MAIL_FROM` 을 `MAIL_USERNAME` 과 같은 주소로 넣습니다(8-2) |
| 메일 서버가 STARTTLS 를 지원하지 않아 메일이 안 나감 | `MAIL_STARTTLS=false`, `MAIL_STARTTLS_REQUIRED=false` 를 함께 적고 다시 켭니다(8-2) |
| 새 사용자가 계정 메일(임시 비밀번호)을 못 받음 | 메일 설정을 고친 뒤 운영 › 시스템 관리 › 사용자 관리에서 그 사람의 "재설정 메일 발송"을 누릅니다. 재설정 링크(30분, 한 번)만 새로 가며, 받은 사람이 링크에서 비밀번호를 정하면 됩니다 |
| 공휴일이 안 들어옴 / 고정 공휴일 8일만 있음 | 폐쇄망이면 정상입니다. 음력 공휴일 등은 psql 로 넣습니다(10-3). 키를 쓰는 서버면 Decoding 키인지, 자동화 탭의 공휴일 동기화 결과와 백엔드 로그의 "공휴일 동기화 실패"를 확인하고, 키를 고쳤다면(`encrypt-config`) `up -d --force-recreate backend` 뒤 시스템 관리 › 공휴일에서 동기화합니다 |

### 백업과 복원
| 증상 | 원인 / 조치 |
|------|------------|
| 화면 복원이 "처음 관리 계정을 바꾸기 전에 만든 백업이라 복원할 수 없습니다. 복원하면 처음 계정이 되살아나 누구나 로그인할 수 있게 됩니다. DB 는 그대로입니다."로 거절됨 | 설치 직후 첫 로그인에서 관리 계정 아이디·비밀번호를 바꾸기 전에 만든 백업입니다. 이 백업은 쓰지 않고, 아이디를 바꾼 뒤에 만든 백업으로 복원합니다(13장). 지금 DB 는 바뀌지 않았습니다 |
