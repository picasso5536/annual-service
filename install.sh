#!/usr/bin/env bash
# =====================================================================
#  연차관리 시스템 설치 스크립트
#  - Docker Engine + docker compose 플러그인 설치
#  - 배포 패키지(annual-leave-deploy.tar.gz) 압축 해제
#  - 마스터 키 준비, DB 처음 만들기, 설정값 암호화(ENC), (선택) 컨테이너 기동
#
#  지원 OS : Ubuntu/Debian(apt) · CentOS/RHEL/Rocky/AlmaLinux(dnf/yum)
#
#  사용법 :
#    sudo bash install.sh                 # 대화형(OS 선택 메뉴)
#    sudo bash install.sh --os ubuntu     # 비대화형: ubuntu | centos
#    sudo bash install.sh -f ~/annual-leave-deploy.tar.gz   # 압축본 지정
#    sudo bash install.sh --offline       # 폐쇄망: 이미지를 만들지 않고 docker load 한 이미지를 씀(DEPLOY.md 4-1)
#
#  설치 뒤 (annual-leave 폴더에서):
#    sudo bash install.sh encrypt-config        # 메일 계정·발신 주소·메일 비밀번호·공휴일 키를 평문으로 입력 → ENC 로 저장
#    sudo bash install.sh decrypt-config 이름   # 저장된 값을 평문으로 보기(화면에 평문이 나옴)
#                                               #   이름: POSTGRES_DB POSTGRES_USER MAIL_USERNAME MAIL_FROM
#                                               #         db_password mail_password holiday_api_key
#    sudo bash install.sh init-db               # DB 볼륨이 비었을 때 같은 이름·사용자·비밀번호로 다시 만들기
#    (세 명령 모두 --offline 을 붙이면 이미지를 만들지 않음)
# =====================================================================
set -euo pipefail

# ---- 설정 ----------------------------------------------------------
COMPOSE_FILE="docker-compose.prod.yml"
DEFAULT_TARBALL="annual-leave-deploy.tar.gz"
APP_DIR="annual-leave"
# 설정값 암호화 도구(앱 jar 안). 서버에는 자바가 없으므로 백엔드 이미지로 돌린다
TOOL_MAIN="com.company.leave.common.crypto.ConfigCipherTool"
TOOL_LAUNCHER="org.springframework.boot.loader.launch.PropertiesLauncher"
INIT_CONTAINER="leave-postgres-init"

OS_CHOICE=""
TARBALL=""
OFFLINE=0
SUBCMD=""
SUBARG=""
INIT_TMP=""

# ---- 유틸 ----------------------------------------------------------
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
    encrypt-config|init-db) SUBCMD="$1"; shift ;;
    decrypt-config) SUBCMD="$1"; SUBARG="${2:-}"; shift; [ $# -gt 0 ] && shift ;;
    -h|--help)
      grep '^#' "$0" | sed 's/^#//'; exit 0 ;;
    *) die "알 수 없는 옵션: $1 (--help 참고)";;
  esac
done

# 옵션이 없을 때도 set -u 에서 멈추지 않게(bash 4.3 이하는 빈 배열을 "정의 안 됨"으로 본다)
ensure_root ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}

# ---- 시크릿·설정값 도우미 -----------------------------------------
gen_secret() {  # $1=길이
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -base64 64 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"
  else
    head -c 128 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"
  fi
}

# compose 프로젝트 이름(폴더 이름 annual-leave). 이미지·볼륨 이름이 여기서 나온다(DEPLOY.md 4-1 의 -p annual-leave 와 같게)
project_name() {
  local n="${COMPOSE_PROJECT_NAME:-$(basename "$(pwd)")}"
  printf '%s' "$n" | tr 'A-Z' 'a-z' | tr -cd 'a-z0-9_-'
}
backend_image() { printf '%s-backend' "$(project_name)"; }
pgdata_volume() { printf '%s_pgdata' "$(project_name)"; }
db_exists() { docker volume inspect "$(pgdata_volume)" >/dev/null 2>&1; }

# 암호화 도구 실행. 값은 표준 입력으로만 넘긴다(명령 인자·프로세스 목록에 남지 않게). $1=encrypt|decrypt
cipher() {
  docker run --rm -i --network none --entrypoint java \
    -v "$(pwd)/secrets/master_key:/run/keys/master_key:ro,z" "$(backend_image)" \
    -Dloader.main="$TOOL_MAIN" -cp /app/app.jar "$TOOL_LAUNCHER" "$1" --key-file /run/keys/master_key
}
# $1 은 셸 변수로만 넘어간다(printf 는 셸 내장이라 새 프로세스를 만들지 않음)
encrypt_value() { printf '%s' "$1" | cipher encrypt; }
decrypt_value() { printf '%s' "$1" | cipher decrypt; }
is_enc() { case "$1" in ENC\(*) return 0 ;; *) return 1 ;; esac; }
# ENC 면 풀고, 아니면 그대로
plain_of() { if is_enc "$1"; then decrypt_value "$1"; else printf '%s' "$1"; fi; }

# .env 값 읽기(따옴표 한 겹은 벗긴다)
env_get() {
  [ -f .env ] || return 0
  local line
  line="$(grep -E "^$1=" .env | tail -n 1 || true)"
  line="${line#*=}"; line="${line%\"}"; line="${line#\"}"
  printf '%s' "$line"
}
# .env 값 쓰기: 있으면 바꾸고 없으면 끝에 더한다. 파일 권한·주인은 그대로 둔다(cat > 로 덮어씀)
env_set() {
  local tmp
  tmp="$(mktemp)"
  awk -v k="$1" -v v="$2" 'BEGIN{done=0} index($0, k"=")==1 {print k"="v; done=1; next} {print} END{if(!done) print k"="v}' \
    .env > "$tmp"
  cat "$tmp" > .env
  rm -f "$tmp"
}
secret_get() { [ -f "secrets/$1" ] && cat "secrets/$1" || true; }
secret_set() { printf '%s' "$2" > "secrets/$1"; chmod 644 "secrets/$1"; }

# 백엔드 이미지(암호화 도구가 든 jar). 폐쇄망은 docker load 한 것을 쓰고, 아니면 지금 패키지의 app.jar 로 만든다
ensure_backend_image() {
  if [ "$OFFLINE" = 1 ]; then
    docker image inspect "$(backend_image)" >/dev/null 2>&1 \
      || die "백엔드 이미지 $(backend_image) 가 없습니다. 인터넷 PC 에서 만든 이미지를 docker load 하세요(DEPLOY.md 4-1)"
    return 0
  fi
  c_info "백엔드 이미지 만들기(설정값 암호화 도구가 이 이미지의 app.jar 안에 있습니다)"
  docker compose -f "$COMPOSE_FILE" build backend \
    || die "백엔드 이미지를 만들지 못했습니다. 인터넷이 안 되면 --offline 으로 실행하세요(DEPLOY.md 4-1)"
}

# 마스터 키: 개인정보 칸과 ENC 설정값을 모두 여는 유일한 평문 파일
prepare_master_key() {
  [ -f secrets/master_key ] && return 0
  if [ -s secrets/data_key ]; then
    # 예전 이름. 같은 값으로 새 이름을 만들고, data_key 는 바꾸지도 지우지도 않는다(키가 바뀌면 저장된 개인정보를 못 푼다)
    cp -p secrets/data_key secrets/master_key
    c_ok "secrets/data_key 와 같은 값으로 secrets/master_key 를 만들었습니다(data_key 는 그대로 둡니다)"
    return 0
  fi
  if db_exists; then
    die "DB($(pgdata_volume))는 있는데 마스터 키(secrets/master_key, 예전 data_key)가 없습니다. 새 키를 만들면 저장된 개인정보를 풀 수 없으니, 서버 밖에 보관한 키를 secrets/master_key 에 넣고 다시 실행하세요"
  fi
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -hex 32 | tr -d '\n' > secrets/master_key
  else
    head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' > secrets/master_key
  fi
  c_ok "secrets/master_key 생성(무작위 마스터 키)"
  c_warn "secrets/master_key 사본을 서버 밖에 따로 보관하세요. 잃으면 개인정보(이메일·이름·사유)·백업·ENC 설정값을 풀 수 없습니다"
}

# 시크릿 폴더: 마스터 키(평문)와 ENC 값 파일들. DB 비밀번호는 DB 를 처음 만들 때(init_db) 정한다
prepare_secrets() {
  mkdir -p secrets
  chmod 700 secrets
  prepare_master_key
  [ -f secrets/mail_password ]   || { : > secrets/mail_password;   c_ok "secrets/mail_password 생성(빈 파일)"; }
  [ -f secrets/holiday_api_key ] || { : > secrets/holiday_api_key; c_ok "secrets/holiday_api_key 생성(빈 파일)"; }
  # 파일은 644: 컨테이너 비-root(appuser) 사용자가 /run/secrets 를 읽어야 함.
  # 상위 디렉터리가 700 이라 호스트의 다른 사용자는 진입 불가 → 실질 보호 유지.
  find secrets -maxdepth 1 -type f -exec chmod 644 {} +
}

# 백업 폴더(정책 › 백업). 앱은 컨테이너 안에서 일반 계정(appuser, uid 10001)으로 돈다. 서버 폴더가 없으면 Docker 가
# root 소유로 만들어 앱이 백업 파일을 쓰지 못하므로, 미리 만들고 주인을 앱 계정으로 바꿔 둔다.
# 위치는 .env 의 BACKUP_DIR(있으면), 없으면 docker-compose.prod.yml 기본값과 같은 /var/backups/annual-leave.
# install.sh 를 실행할 때마다(하위 명령 포함) .env 를 다시 읽어 준비한다. 이미 있으면 주인·권한만 다시 맞춘다
prepare_backup_dir() {
  local dir
  dir="$(env_get BACKUP_DIR | tr -d '\r')"
  # 비어 있으면 compose(${BACKUP_DIR:-…})와 같은 기본 위치
  dir="${dir:-/var/backups/annual-leave}"
  # 아래에서 chown -R 하므로 위험한 위치는 아무것도 바꾸지 않고 멈춘다(2026-11-10 점검 L11).
  # 끝의 / 는 떼고 비교한다(/var/ = /var). 하위 폴더(/var/backups/annual-leave 등)는 괜찮다
  while [ "${#dir}" -gt 1 ] && [ "${dir%/}" != "$dir" ]; do dir="${dir%/}"; done
  case "$dir" in
    /*) ;;
    *) die "BACKUP_DIR($dir)은 / 로 시작하는 절대 경로여야 합니다. .env 를 고친 뒤 다시 실행하세요(예: /var/backups/annual-leave)" ;;
  esac
  case "$dir" in
    /|/bin|/boot|/dev|/etc|/home|/lib|/lib32|/lib64|/libx32|/media|/mnt|/opt|/proc|/root|/run|/sbin|/srv|/sys|/tmp|/usr|/var)
      die "BACKUP_DIR($dir)은 시스템 폴더라 쓸 수 없습니다(폴더 전체의 주인을 바꾸게 됩니다). .env 에 /var/backups/annual-leave 같은 하위 폴더를 적은 뒤 다시 실행하세요" ;;
  esac
  # //var 나 /var/../etc 처럼 적어 위 검사를 비껴가지 못하게
  case "$dir/" in
    *//*|*/../*|*/./*) die "BACKUP_DIR($dir)에 // 나 . · .. 을 쓸 수 없습니다. .env 에 실제 폴더 경로를 적은 뒤 다시 실행하세요" ;;
  esac
  mkdir -p "$dir/import"
  chown -R 10001:10001 "$dir"
  # 백업 파일에는 전 직원 정보가 들어 있으므로 앱 계정(과 root)만 접근
  chmod 700 "$dir"
  c_ok "백업 폴더 준비: $dir (주인 uid 10001)"
}

cleanup_init() {
  if [ -n "$INIT_TMP" ]; then rm -rf "$INIT_TMP"; INIT_TMP=""; fi
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
}

# DB 처음 만들기(볼륨이 없을 때만). postgres 이미지는 DB 이름·사용자·비밀번호를 데이터 폴더가 비었을 때 한 번만 쓰고
# 암호문은 풀 수 없다. 그래서 평문 임시 파일(root 만, 600)로 한 번 만들고, 끝나면 .env·secrets 에 ENC 만 남긴다.
# 볼륨을 다시 만들 때(복원·재설치)도 같은 함수: 지금 .env·secrets 의 값(ENC 면 풀어서)을 그대로 쓴다
init_db() {
  local vol cur db user pw enc_db enc_user enc_pw i ok
  vol="$(pgdata_volume)"
  if db_exists; then
    c_ok "DB 볼륨($vol)이 이미 있습니다 — DB 만들기 건너뜀"
    return 0
  fi
  c_info "DB 를 처음 만듭니다(볼륨 $vol)"
  cur="$(env_get POSTGRES_DB)";   db="$(plain_of "${cur:-annual_leave}")"   || die "POSTGRES_DB 를 풀지 못했습니다(master_key 확인)"
  cur="$(env_get POSTGRES_USER)"; user="$(plain_of "${cur:-leave}")"       || die "POSTGRES_USER 를 풀지 못했습니다(master_key 확인)"
  cur="$(secret_get db_password)"
  if [ -n "$cur" ]; then
    pw="$(plain_of "$cur")" || die "secrets/db_password 를 풀지 못했습니다(master_key 확인)"
  else
    pw="$(gen_secret 28)"
  fi
  [ -n "$db" ] && [ -n "$user" ] && [ -n "$pw" ] || die "DB 이름·사용자·비밀번호 중 빈 값이 있습니다"
  # 먼저 암호문을 만들어 둔다(DB 를 만든 뒤 암호화가 실패해 비밀번호를 잃는 일이 없게)
  enc_db="$(encrypt_value "$db")"     || die "설정값 암호화 도구를 실행하지 못했습니다"
  enc_user="$(encrypt_value "$user")" || die "설정값 암호화 도구를 실행하지 못했습니다"
  enc_pw="$(encrypt_value "$pw")"     || die "설정값 암호화 도구를 실행하지 못했습니다"

  trap cleanup_init EXIT
  INIT_TMP="$(mktemp -d "$(pwd)/secrets/.init.XXXXXX")"
  printf '%s' "$db"   > "$INIT_TMP/db"
  printf '%s' "$user" > "$INIT_TMP/user"
  printf '%s' "$pw"   > "$INIT_TMP/password"
  chmod 600 "$INIT_TMP"/*
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
  # *_FILE: 평문을 명령 인자·컨테이너 환경에 남기지 않는다(진입 스크립트가 root 로 한 번 읽고 지움)
  docker compose -f "$COMPOSE_FILE" run -d --no-deps --name "$INIT_CONTAINER" \
    -e POSTGRES_DB_FILE=/run/init/db -e POSTGRES_USER_FILE=/run/init/user -e POSTGRES_PASSWORD_FILE=/run/init/password \
    -v "$INIT_TMP:/run/init:ro,z" postgres >/dev/null
  # 처음 만들기(소켓 전용 임시 서버)가 끝나고 진짜 서버가 TCP 로 열릴 때까지 기다린다(최대 3분)
  ok=0
  for i in $(seq 1 90); do
    [ "$(docker inspect -f '{{.State.Running}}' "$INIT_CONTAINER" 2>/dev/null || true)" = "true" ] || break
    if docker exec "$INIT_CONTAINER" sh -c 'pg_isready -q -h "$(hostname)" -p 5432' >/dev/null 2>&1; then ok=1; break; fi
    sleep 2
  done
  if [ "$ok" != 1 ]; then
    docker logs --tail 30 "$INIT_CONTAINER" >&2 || true
    cleanup_init
    die "DB 를 만들지 못했습니다. 위 로그를 확인하고, 볼륨을 지운 뒤(docker volume rm $vol) 다시 실행하세요"
  fi
  docker stop "$INIT_CONTAINER" >/dev/null
  cleanup_init
  trap - EXIT

  env_set POSTGRES_DB "$enc_db"
  env_set POSTGRES_USER "$enc_user"
  secret_set db_password "$enc_pw"
  c_ok "DB 를 만들었습니다. DB 이름·사용자(.env)와 비밀번호(secrets/db_password)는 암호문(ENC)으로만 남겼습니다"
}

# 평문으로 남은 설정값을 ENC 로 바꾼다(예전 설치·사람이 평문으로 적은 값). 평문이어도 앱은 돌지만 바꾸기를 권한다
convert_plaintext() {
  local names=() name v ans enc
  for name in MAIL_USERNAME MAIL_FROM POSTGRES_DB POSTGRES_USER; do
    v="$(env_get "$name")"
    [ -n "$v" ] && ! is_enc "$v" && names+=("$name")
  done
  for name in mail_password holiday_api_key db_password; do
    v="$(secret_get "$name")"
    [ -n "$v" ] && ! is_enc "$v" && names+=("$name")
  done
  [ ${#names[@]} -eq 0 ] && return 0
  c_warn "평문으로 저장된 설정값이 있습니다: ${names[*]}"
  read -rp "암호문(ENC)으로 바꿀까요? [Y/n]: " ans || ans=""
  case "$ans" in n|N) c_info "그대로 둡니다(앱은 평문도 읽습니다)"; return 0 ;; esac
  for name in "${names[@]}"; do
    case "$name" in
      MAIL_USERNAME|MAIL_FROM|POSTGRES_DB|POSTGRES_USER)
        enc="$(encrypt_value "$(env_get "$name")")" || die "$name 을 암호화하지 못했습니다"
        env_set "$name" "$enc" ;;
      *)
        enc="$(encrypt_value "$(secret_get "$name")")" || die "$name 을 암호화하지 못했습니다"
        secret_set "$name" "$enc" ;;
    esac
    c_ok "$name → ENC"
  done
}

# 하위 명령 encrypt-config: 평문을 입력받아 ENC 로 저장(비밀번호·키는 화면에 보이지 않게 입력)
encrypt_config() {
  local name label kind current state val enc changed=0
  echo "======================================================"
  echo "  설정값 넣기 · 바꾸기 (입력한 평문은 ENC 암호문으로 저장됩니다)"
  echo "  엔터만 누르면 지금 값을 그대로 둡니다"
  echo "======================================================"
  for item in "MAIL_USERNAME|env|메일 계정(SMTP 로그인 아이디)" "MAIL_FROM|env|메일 발신 주소" \
              "mail_password|secret|메일 계정 비밀번호" "holiday_api_key|secret|공공데이터포털 Decoding 키"; do
    IFS='|' read -r name kind label <<< "$item"
    if [ "$kind" = env ]; then current="$(env_get "$name")"; else current="$(secret_get "$name")"; fi
    if [ -z "$current" ]; then state="비어 있음"; elif is_enc "$current"; then state="암호화됨"; else state="평문"; fi
    if [ "$kind" = secret ]; then
      read -rsp "$label ($name, 지금: $state): " val || val=""; echo
    else
      read -rp "$label ($name, 지금: $state): " val || val=""
    fi
    [ -z "$val" ] && continue
    enc="$(encrypt_value "$val")" || die "$name 을 암호화하지 못했습니다"
    if [ "$kind" = env ]; then env_set "$name" "$enc"; else secret_set "$name" "$enc"; fi
    c_ok "$name 저장(ENC)"
    changed=1
  done
  val=""
  if [ "$changed" = 1 ]; then
    c_info "앱은 켜질 때만 읽습니다. 이미 켜져 있으면 백엔드를 다시 만듭니다:"
    echo "    docker compose -f $COMPOSE_FILE up -d --force-recreate backend"
  fi
}

# 하위 명령 decrypt-config 이름: 운영자 확인용. 화면에 평문이 나온다
decrypt_config() {
  local v
  case "$SUBARG" in
    POSTGRES_DB|POSTGRES_USER|MAIL_USERNAME|MAIL_FROM) v="$(env_get "$SUBARG")" ;;
    db_password|mail_password|holiday_api_key) v="$(secret_get "$SUBARG")" ;;
    *) die "이름은 POSTGRES_DB POSTGRES_USER MAIL_USERNAME MAIL_FROM db_password mail_password holiday_api_key 중 하나입니다" ;;
  esac
  [ -n "$v" ] || die "$SUBARG 값이 비어 있습니다"
  c_warn "화면에 평문이 나옵니다. 주변을 확인하고, 화면 기록·복사에 주의하세요" >&2
  v="$(plain_of "$v")" || die "$SUBARG 를 풀지 못했습니다(master_key 확인)"
  printf '%s\n' "$v"
}

# 하위 명령: 압축을 푼 annual-leave 폴더에서만. OS 선택·Docker 설치는 하지 않는다
if [ -n "$SUBCMD" ]; then
  [ -f "$COMPOSE_FILE" ] || die "$COMPOSE_FILE 이 있는 annual-leave 폴더에서 실행하세요"
  command -v docker >/dev/null 2>&1 || die "Docker 가 없습니다. 먼저 sudo bash install.sh 로 설치하세요"
  [ -f .env ] || die ".env 가 없습니다. 먼저 sudo bash install.sh 를 실행하세요"
  prepare_secrets
  prepare_backup_dir
  if ! docker image inspect "$(backend_image)" >/dev/null 2>&1; then ensure_backend_image; fi
  case "$SUBCMD" in
    encrypt-config) encrypt_config ;;
    decrypt-config) decrypt_config ;;
    init-db)        init_db ;;
  esac
  exit 0
fi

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
if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then
  c_ok "Docker + compose 설치 확인: $(docker --version) / $(docker compose version | head -n1)"
else
  die "Docker 설치 검증 실패. 로그를 확인하세요."
fi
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
    echo "    sudo bash install.sh     # .env 준비, 마스터 키, DB 처음 만들기, 설정값 암호화"
    exit 0
  fi
fi

# ---- 시크릿 준비 (마스터 키 · 빈 메일 비밀번호·공휴일 키 파일) -----
# 마스터 키만 평문 파일이고, 나머지 값은 ENC 암호문으로 둔다(2026-11-12). 폴더 700
# (회사 키 관리를 들이기 전 임시 방식, 2026-11-05)
prepare_secrets

# ---- 백업 폴더 준비 (정책 › 백업) ----------------------------------
# 처음 실행 때는 .env 가 아직 없어 기본 위치만 만든다. .env 에서 BACKUP_DIR 을 바꾸면 install.sh 를 다시 실행할 때
# (encrypt-config 등 하위 명령 포함) 그 위치로 만든다
prepare_backup_dir

# ---- .env 준비 ----------------------------------------------------
if [ ! -f ".env" ]; then
  cp .env.prod.example .env
  c_warn ".env 를 생성했습니다. 반드시 값을 수정하세요:"
  echo "    - SITE_ADDRESS / APP_ORIGIN (접속 주소·포트)"
  echo "    - LICENSE_KEY / LICENSE_HOST (발급받은 라이선스)"
  echo "    - (메일 사용 시) MAIL_HOST·MAIL_PORT"
  echo "    - (백업 폴더를 바꿀 때) BACKUP_DIR — install.sh 를 다시 실행해야 그 폴더가 앱 계정(uid 10001) 소유로 준비됩니다"
  echo "    - MAIL_USERNAME·MAIL_FROM·메일 비밀번호·공휴일 키는 다음 실행 때 install.sh 가 물어 암호문(ENC)으로 넣습니다"
  echo "      (나중에: sudo bash install.sh encrypt-config)"
  echo
  echo "    nano .env    # 편집 후 저장"
  echo
  c_info "수정을 마쳤으면 install.sh 를 다시 실행하세요:"
  echo "    sudo bash install.sh$([ "$OFFLINE" = 1 ] && echo ' --offline')"
  exit 0
fi

# ---- 이미지 · DB 처음 만들기 · 설정값 암호화 ------------------------
ensure_backend_image
init_db
convert_plaintext
mail_user="$(env_get MAIL_USERNAME)"
if [ -z "$mail_user" ] || [ ! -s secrets/mail_password ] || [ ! -s secrets/holiday_api_key ]; then
  c_warn "메일 계정·메일 비밀번호·공휴일 API 키 중 비어 있는 것이 있습니다(쓰지 않으면 그대로 둬도 됩니다)."
  read -rp "지금 넣을까요? (평문으로 입력하면 ENC 로 저장) [y/N]: " ans || ans=""
  case "$ans" in
    y|Y) encrypt_config ;;
    *) c_info "나중에 넣으려면: sudo bash install.sh encrypt-config" ;;
  esac
fi

# ---- 기동 여부 확인 ------------------------------------------------
UP_CMD="docker compose -f $COMPOSE_FILE up -d"
[ "$OFFLINE" = 1 ] || UP_CMD="$UP_CMD --build"
echo
read -rp "지금 컨테이너를 기동할까요? (.env 설정이 끝났을 때만) [y/N]: " go
case "$go" in
  y|Y)
    $UP_CMD
    echo
    docker compose -f "$COMPOSE_FILE" ps
    c_ok "기동 완료. 브라우저에서 접속 주소로 확인하세요."
    ;;
  *)
    c_info ".env 확인 후 아래로 기동하세요:"
    echo "    $UP_CMD"
    ;;
esac
