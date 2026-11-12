#!/usr/bin/env bash
# =====================================================================
#  연차관리 시스템 설치 1단계: 새 서버 준비 (서버마다 처음 한 번)
#  - Docker Engine + docker compose 플러그인 설치
#  - 배포 패키지(annual-leave-deploy.tar.gz) 압축 해제
#  - 마스터 키·시크릿 파일 준비, 백업 폴더 준비, 설정 파일 .env 만들기
#  끝나면 .env 를 고친 뒤 2단계 setup.sh 를 실행한다
#  (DB 처음 만들기, 설정값 암호화(ENC), 컨테이너 켜기. 새 버전으로 올릴 때도 setup.sh)
#
#  지원 OS : Ubuntu/Debian(apt) · CentOS/RHEL/Rocky/AlmaLinux(dnf/yum)
#
#  사용법 :
#    sudo bash install.sh                 # 대화형(OS 선택 메뉴)
#    sudo bash install.sh --os ubuntu     # 비대화형: ubuntu | centos
#    sudo bash install.sh -f ~/annual-leave-deploy.tar.gz   # 압축본 지정
#    sudo bash install.sh --offline       # 폐쇄망: 다음 단계 안내에 setup.sh --offline 을 적음(DEPLOY.md 4-1)
#
#  다음 단계 (annual-leave 폴더에서, .env 를 고친 뒤):
#    sudo bash setup.sh                   # 폐쇄망이면 sudo bash setup.sh --offline
#  .env 가 이미 있으면 덮어쓰지 않는다
# =====================================================================
set -euo pipefail

# ---- 설정 ----------------------------------------------------------
COMPOSE_FILE="docker-compose.prod.yml"
DEFAULT_TARBALL="annual-leave-deploy.tar.gz"
APP_DIR="annual-leave"
# 마스터 키·백업 폴더 함수(setup.sh 와 함께 씀). 패키지 폴더 안에 있어 압축을 푼 뒤에 불러온다
COMMON_FILE="install-common.sh"

OS_CHOICE=""
TARBALL=""
OFFLINE=0

# ---- 유틸 ----------------------------------------------------------
# install.sh 는 압축을 풀기 전(공용 파일이 아직 없을 때)에도 돌아야 해서 출력 함수와 root 확보는 따로 둔다
c_info()  { printf '\033[36m[INFO]\033[0m %s\n' "$*"; }
c_ok()    { printf '\033[32m[ OK ]\033[0m %s\n' "$*"; }
c_warn()  { printf '\033[33m[WARN]\033[0m %s\n' "$*"; }
c_err()   { printf '\033[31m[ERR ]\033[0m %s\n' "$*" >&2; }
die()     { c_err "$*"; exit 1; }

# root 권한 확보(필요 시 sudo 로 재실행)
ensure_root() {
  if [ "$(id -u)" -ne 0 ]; then
    c_info "root 권한이 필요합니다. sudo 로 다시 실행합니다..."
    exec sudo -E bash "$0" "$@"
  fi
}

# ---- 인자 파싱 -----------------------------------------------------
# 아래 반복문이 읽은 옵션을 지우므로, sudo 로 다시 실행할 때 넘길 원래 옵션을 먼저 저장한다
ORIG_ARGS=("$@")
while [ $# -gt 0 ]; do
  case "$1" in
    --os)  OS_CHOICE="${2:-}"; shift 2 ;;
    -f|--file) TARBALL="${2:-}"; shift 2 ;;
    --offline) OFFLINE=1; shift ;;
    encrypt-config|decrypt-config|init-db)
      die "$1 은 setup.sh 로 옮겼습니다. annual-leave 폴더에서 실행하세요: sudo bash setup.sh $1" ;;
    -h|--help)
      # 맨 위 설명 묶음만 보여 준다(아래 .env 틀의 # 줄은 빼고)
      awk 'NR==1{next} /^#/{print substr($0,2); next} {exit}' "$0"; exit 0 ;;
    *) die "알 수 없는 옵션: $1 (--help 참고)";;
  esac
done

# 옵션이 없을 때도 set -u 에서 멈추지 않게(bash 4.3 이하는 빈 배열을 "정의 안 됨"으로 본다)
ensure_root ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}

# 다음 단계 명령(폐쇄망이면 --offline)
SETUP_CMD="sudo bash setup.sh"
if [ "$OFFLINE" = 1 ]; then SETUP_CMD="$SETUP_CMD --offline"; fi

# ---- OS 선택 -------------------------------------------------------
detect_os() {
  if [ -r /etc/os-release ]; then
    . /etc/os-release
    case "${ID:-}${ID_LIKE:-}" in
      *ubuntu*|*debian*) echo "ubuntu" ;;
      *rhel*|*centos*|*fedora*|*rocky*|*alma*) echo "centos" ;;
      *) echo "" ;;
    esac
  fi
}

if [ -z "$OS_CHOICE" ]; then
  guess="$(detect_os || true)"
  echo "======================================================"
  echo "  설치할 서버 OS 를 선택하세요"
  echo "------------------------------------------------------"
  echo "   1) Ubuntu / Debian        (apt)"
  echo "   2) CentOS / RHEL / Rocky / AlmaLinux   (dnf/yum)"
  [ -n "$guess" ] && echo "   (자동 감지: $guess)"
  echo "======================================================"
  read -rp "선택 [1-2] (엔터=자동감지): " sel
  case "$sel" in
    1) OS_CHOICE="ubuntu" ;;
    2) OS_CHOICE="centos" ;;
    "") OS_CHOICE="$guess"; [ -n "$OS_CHOICE" ] || die "자동 감지 실패. --os ubuntu|centos 로 지정하세요." ;;
    *) die "잘못된 선택: $sel" ;;
  esac
fi
c_info "대상 OS: $OS_CHOICE"

# ---- Docker 설치 --------------------------------------------------
install_common_tools_ubuntu() {
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -y
  apt-get install -y ca-certificates curl gnupg tar
}

install_docker_ubuntu() {
  if command -v docker >/dev/null 2>&1; then c_ok "Docker 이미 설치됨 — 건너뜀"; return; fi
  c_info "Ubuntu/Debian용 Docker 저장소 등록 및 설치..."
  install_common_tools_ubuntu
  . /etc/os-release
  local repo_os="ubuntu"; case "${ID:-}" in debian) repo_os="debian";; esac
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL "https://download.docker.com/linux/${repo_os}/gpg" | gpg --dearmor -o /etc/apt/keyrings/docker.gpg
  chmod a+r /etc/apt/keyrings/docker.gpg
  local codename="${VERSION_CODENAME:-$(lsb_release -cs 2>/dev/null || echo stable)}"
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/${repo_os} ${codename} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -y
  apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
}

install_docker_centos() {
  if command -v docker >/dev/null 2>&1; then c_ok "Docker 이미 설치됨 — 건너뜀"; return; fi
  c_info "CentOS/RHEL 계열 Docker 저장소 등록 및 설치..."
  local PM="yum"; command -v dnf >/dev/null 2>&1 && PM="dnf"
  $PM install -y tar
  if [ "$PM" = "dnf" ]; then
    dnf install -y dnf-plugins-core
    dnf config-manager --add-repo https://download.docker.com/linux/centos/docker-ce.repo
  else
    yum install -y yum-utils
    yum-config-manager --add-repo https://download.docker.com/linux/centos/docker-ce.repo
  fi
  $PM install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
}

case "$OS_CHOICE" in
  ubuntu) install_docker_ubuntu ;;
  centos) install_docker_centos ;;
  *) die "OS 는 ubuntu 또는 centos 여야 합니다 (입력: $OS_CHOICE)";;
esac

# ---- Docker 서비스 기동 & 권한 ------------------------------------
systemctl enable --now docker 2>/dev/null || service docker start || true
command -v docker >/dev/null 2>&1 || die "Docker 설치 검증 실패. 로그를 확인하세요."
if ! docker compose version >/dev/null 2>&1; then
  # Docker 가 먼저 깔려 있던 서버에서 compose 플러그인만 빠진 경우(Docker 설치를 건너뛰었으므로 여기서 알린다)
  die "Docker 는 있지만 compose 플러그인(docker compose)이 없습니다. 인터넷이 되면 docker-compose-plugin 패키지를 설치하고(apt-get install -y docker-compose-plugin 또는 dnf install -y docker-compose-plugin), 폐쇄망이면 서버 OS 에 맞는 docker-compose-plugin 패키지 파일(.deb/.rpm)을 옮겨 설치한 뒤 다시 실행하세요(DEPLOY.md 4-2)"
fi
c_ok "Docker + compose 설치 확인: $(docker --version) / $(docker compose version | head -n1)"
# sudo 로 실행한 원래 사용자를 docker 그룹에 추가(선택)
if [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != "root" ]; then
  usermod -aG docker "$SUDO_USER" 2>/dev/null && \
    c_info "'$SUDO_USER' 를 docker 그룹에 추가함 (적용하려면 재로그인 필요)"
fi

# ---- 배포 패키지 위치 결정 ----------------------------------------
if [ -f "$COMPOSE_FILE" ]; then
  # 이미 압축을 푼 패키지 폴더 안에서 실행된 경우
  c_ok "현재 폴더가 배포 패키지입니다 ($COMPOSE_FILE 발견) — 압축 해제 생략"
else
  # 압축본 자동 탐색(인자로 준 경우 우선)
  if [ -z "$TARBALL" ]; then
    for cand in "./$DEFAULT_TARBALL" "$HOME/$DEFAULT_TARBALL" "$(dirname "$0")/$DEFAULT_TARBALL"; do
      [ -f "$cand" ] && { TARBALL="$cand"; break; }
    done
  fi

  if [ -n "$TARBALL" ] && [ -f "$TARBALL" ]; then
    c_info "배포 패키지 압축 해제: $TARBALL"
    tar xzf "$TARBALL"
    c_ok "압축 해제 완료 → ./$APP_DIR"
    cd "$APP_DIR"
  elif [ -d "$APP_DIR" ]; then
    c_warn "압축본을 못 찾았지만 '$APP_DIR' 디렉터리가 있습니다 — 이를 사용합니다."
    cd "$APP_DIR"
  else
    c_warn "배포 패키지($DEFAULT_TARBALL)를 찾지 못했습니다."
    c_warn "압축본을 서버로 올린 뒤 -f 로 지정하거나, 같은 폴더에 두고 다시 실행하세요."
    echo
    c_ok "Docker 설치는 완료되었습니다. 이후 수동으로:"
    echo "    tar xzf $DEFAULT_TARBALL && cd $APP_DIR"
    echo "    sudo bash install.sh     # 마스터 키, 백업 폴더, .env 만들기"
    exit 0
  fi
fi

# ---- 공용 함수 불러오기 (패키지 폴더 안) ---------------------------
[ -f "$COMMON_FILE" ] || die "$(pwd) 에 $COMMON_FILE 이 없습니다. 새 배포 패키지($DEFAULT_TARBALL)를 다시 풀고 실행하세요"
# shellcheck source=install-common.sh
. "./$COMMON_FILE"
PKG_DIR="$(pwd)"

# ---- 예전 설치 확인 ------------------------------------------------
# 다른 폴더에 설치한 예전 연차관리 컨테이너(leave-*)가 남아 있으면 알린다(지우지 않음, DEPLOY.md 4-3)
warn_foreign_containers

# ---- 시크릿 준비 (마스터 키 · 빈 메일 비밀번호·공휴일 키 파일) -----
prepare_secrets

# ---- 백업 폴더 준비 (정책 › 백업) ----------------------------------
# 처음 실행 때는 .env 가 아직 없어 기본 위치(설치 폴더 안 backups/)만 만든다. .env 에서 BACKUP_DIR 을 바꾸면 setup.sh 를 실행할 때
# (encrypt-config 등 하위 명령 포함) 그 위치로 만든다
prepare_backup_dir

# ---- .env 만들기 ---------------------------------------------------
# 값 줄 끝에 설명(#)을 붙이지 않는다: env_get 은 docker compose 의 읽는 방식(" #" 뒤 주석, 앞뒤 공백)에 맞췄지만
# 따옴표·$ 처리까지 똑같지는 않으므로 틀은 가장 단순한 KEY=값 모양으로만 쓴다
write_env_template() {
  # 권한은 644(root 소유): docker 그룹 사용자가 sudo 없이 docker compose 를 돌릴 때도 읽어야 한다.
  # 비밀번호·키는 이 파일에 두지 않는다(secrets/ 에 ENC). 줄 끝은 LF 로만 쓴다(CR 이 섞이지 않게 걸러 씀, 재점검 E1)
  ( umask 022; tr -d '\r' > .env <<'EOF'
# =====================================================================
#  연차관리 운영 설정(.env) — install.sh 가 처음 한 번 만든 파일
#  - 고친 뒤 annual-leave 폴더에서: sudo bash setup.sh   (폐쇄망: sudo bash setup.sh --offline)
#  - 값 줄 끝에 설명(#)을 붙이지 마세요. 설명은 줄 위에만 씁니다
#  - 비밀번호·키는 이 파일이 아니라 secrets/ 폴더에 암호문(ENC)으로 들어갑니다(DEPLOY.md 6-2)
#  - 이 파일을 git·메신저·공유 폴더에 올리지 마세요
#  - 이미 켜진 뒤 값을 바꾸면 sudo bash setup.sh 로 다시 켭니다(restart 는 새 값을 읽지 않음)
# =====================================================================

# ── 접속 주소 (아래 두 모드 중 하나로 세 줄을 맞춥니다, DEPLOY.md 1장) ──────
#  [모드 A] 도메인 + HTTPS (권장, 운영용). 도메인의 DNS A 레코드가 이 서버 IP 를 가리켜야 인증서가 자동 발급됩니다
#     SITE_ADDRESS=leave.example.com
#     APP_ORIGIN=https://leave.example.com
#     SESSION_COOKIE_SECURE=true
#  [모드 B] 서버 IP + HTTP (임시·테스트용, 폐쇄망). 통신이 암호화되지 않습니다
#     SITE_ADDRESS=:80
#     APP_ORIGIN=http://<서버 IP>
#     SESSION_COOKIE_SECURE=false
#
# 웹 서버(Caddy)가 받을 주소. 모드 A 는 도메인, 모드 B 는 :80
SITE_ADDRESS=leave.example.com
# 사용자가 브라우저에 입력하는 주소(https:// 또는 http:// 포함, 끝에 / 없이). 메일 속 링크와 허용 출처(CORS)의 기준
APP_ORIGIN=https://leave.example.com
# 로그인 쿠키를 HTTPS 에서만 보낼지. 모드 A 는 true(기본), 모드 B(HTTP)는 false (true 로 두면 로그인되지 않음)
SESSION_COOKIE_SECURE=true

# ── 데이터베이스 ─────────────────────────────────────────────────
# DB 이름과 사용자(기본 annual_leave · leave). setup.sh 가 DB 를 처음 만들기 전에만 바꿀 수 있습니다.
# DB 를 만든 뒤에는 setup.sh 가 두 줄을 암호문 ENC(…) 로 바꿔 둡니다. 그 뒤에는 고치지 마세요
# (DB 안의 이름·사용자는 처음 만들 때 정해져, 이 파일만 바꾸면 접속하지 못합니다).
# DB 비밀번호는 적지 않습니다. setup.sh 가 무작위로 정해 secrets/db_password 에 암호문으로 둡니다
POSTGRES_DB=annual_leave
POSTGRES_USER=leave

# ── 라이선스 (필수) ──────────────────────────────────────────────
# 발급받은 라이선스 문자열. 비어 있거나 틀리면 로그인을 포함한 모든 기능이 막힙니다
LICENSE_KEY=
# 라이선스 발급 때 정한 설치처(host, 보통 도메인). 발급 때 값과 똑같아야 합니다
LICENSE_HOST=

# ── 메일(SMTP) ───────────────────────────────────────────────────
# 계정 생성·비밀번호 재설정·엑셀 내보내기 비밀번호 메일에 필요합니다(DEPLOY.md 6-1-1)
# SMTP 서버 주소. 기본 smtp.gmail.com(Gmail·Google Workspace). 다른 메일 서비스면 그 서버 주소
MAIL_HOST=smtp.gmail.com
# SMTP 포트. 기본 587
MAIL_PORT=587
# SMTP 로그인(인증)을 쓰는지. 기본 true
MAIL_AUTH=true
# STARTTLS(전송 암호화)를 쓰는지. 기본 true
MAIL_STARTTLS=true
# STARTTLS 를 꼭 써야 하는지. true(기본)면 암호화가 안 될 때 평문으로 보내지 않습니다.
# 메일 서버가 STARTTLS 를 지원하지 않아 MAIL_STARTTLS 를 false 로 바꿀 때만 이것도 false
MAIL_STARTTLS_REQUIRED=true
# SMTP 계정(로그인 아이디)과 발신 주소는 여기에 적지 말고 비워 둡니다.
# setup.sh 가 메일 비밀번호·공휴일 API 키와 함께 물어 암호문(ENC)으로 넣습니다(나중에 넣기·바꾸기: sudo bash setup.sh encrypt-config).
# 발신 주소가 비어 있으면 docker-compose.prod.yml 의 기본 발신 주소를 씁니다
MAIL_USERNAME=
MAIL_FROM=

# ── 백업 폴더 ────────────────────────────────────────────────────
# 시스템 설정 › 백업 파일을 두는 서버 폴더. 비워 두면(기본) 설치 폴더 안 backups/ 입니다
# (예: /home/annual-leave 에 설치하면 /home/annual-leave/backups). 새 버전 패키지를 풀어도 지워지지 않지만,
# 설치 폴더를 지우면 백업도 함께 사라지므로 백업 사본은 서버 밖에도 따로 보관하세요.
# 다른 디스크·NAS 에 두려면 백업 전용 폴더를 / 로 시작하는 절대 경로로 적습니다. 다음은 쓸 수 없습니다:
#   - 상대 경로, // · . · .. 가 든 경로, /var · /home 같은 시스템 폴더 자체(링크로 가리켜도 실제 위치로 검사)
#   - 설치 폴더 자체나 그 상위 폴더, secrets/ 안(설치 폴더·마스터 키의 주인이 앱 계정으로 바뀜)
#   - 이미 파일이 든 폴더인데 주인이 앱 계정(uid 10001)이 아닌 곳(예: /var/backups). 아무것도 바꾸지 않고 멈춥니다
# 바꾸면 다음 setup.sh 실행 때 그 폴더를 앱 계정(uid 10001) 소유로 준비하고, 다시 켤 때부터 그 폴더를 씁니다
BACKUP_DIR=
EOF
  )
  chmod 644 .env
}

if [ -f ".env" ]; then
  c_ok ".env 가 이미 있습니다 — 덮어쓰지 않고 그대로 둡니다"
  echo
  c_info "설정을 마무리하거나 새 버전으로 올리려면 setup.sh 를 실행하세요:"
  echo "    cd $PKG_DIR && $SETUP_CMD"
  exit 0
fi

write_env_template
c_ok ".env 를 만들었습니다: $PKG_DIR/.env"
c_warn "setup.sh 를 실행하기 전에 .env 의 아래 값을 고치세요(줄마다 설명이 있습니다):"
echo "    - SITE_ADDRESS · APP_ORIGIN · SESSION_COOKIE_SECURE (접속 주소. 모드 A 도메인+HTTPS / 모드 B 서버 IP+HTTP 는 false)"
echo "    - LICENSE_KEY · LICENSE_HOST (발급받은 라이선스)"
echo "    - (메일 사용 시) MAIL_HOST · MAIL_PORT (회사 메일 서버)"
echo "    - (바꿀 때만) POSTGRES_DB · POSTGRES_USER — DB 를 처음 만들기 전인 지금만 바꿀 수 있습니다"
echo "    - (다른 디스크에 둘 때만) BACKUP_DIR — 비워 두면 $PKG_DIR/backups. 바꾸면 setup.sh 가 그 폴더를 앱 계정(uid 10001) 소유로 준비합니다"
echo "    - MAIL_USERNAME · MAIL_FROM 은 비워 두세요. setup.sh 가 메일 비밀번호·공휴일 키와 함께 물어 암호문(ENC)으로 넣습니다"
echo
echo "    sudo nano $PKG_DIR/.env    # 편집 후 저장"
echo
c_info "고친 뒤 2단계를 실행하세요(DB 처음 만들기, 설정값 암호화, 컨테이너 켜기):"
echo "    cd $PKG_DIR && $SETUP_CMD"
