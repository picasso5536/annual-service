# shellcheck shell=bash
# =====================================================================
#  연차관리 설치 스크립트 공용 함수 (직접 실행하지 않음)
#  install.sh(1단계: 새 서버 준비)와 setup.sh(2단계: 설정 마무리·업데이트)가 불러 쓴다.
#  설치 묶음(annual-leave-release.tar)을 풀면 나오는 annual-leave 폴더(설치 폴더)에 두 스크립트와 함께 들어 있다.
#  불러 쓰는 쪽은 설치 폴더로 옮긴 뒤 불러야 한다(아래 함수는 지금 폴더의 .env·secrets/·images.tar 를 쓴다).
# =====================================================================

# ---- 설정 ----------------------------------------------------------
COMPOSE_FILE="docker-compose.prod.yml"
# 설정값 암호화 도구(앱 jar 안). 서버에는 자바가 없으므로 백엔드 이미지로 돌린다
TOOL_MAIN="com.company.leave.common.crypto.ConfigCipherTool"
TOOL_LAUNCHER="org.springframework.boot.loader.launch.PropertiesLauncher"
# 앱 이미지 이름. docker-compose.prod.yml 의 backend·web image 줄과 같아야 한다(PC 의 package-deploy.ps1 이 이 이름으로 만든다)
BACKEND_IMAGE="annual-leave-backend:latest"
WEB_IMAGE="annual-leave-web:latest"
# 설치 묶음 안의 이미지 파일(이미지 세 개). Docker 에 넣은 뒤 지운다(2026-11-16)
IMAGES_TAR="images.tar"

# ---- 유틸 ----------------------------------------------------------
c_info()  { printf '\033[36m[INFO]\033[0m %s\n' "$*"; }
c_ok()    { printf '\033[32m[ OK ]\033[0m %s\n' "$*"; }
c_warn()  { printf '\033[33m[WARN]\033[0m %s\n' "$*"; }
c_err()   { printf '\033[31m[ERR ]\033[0m %s\n' "$*" >&2; }
die()     { c_err "$*"; exit 1; }

# root 권한 확보(필요 시 sudo 로 재실행). "$0" 은 불러 쓴 스크립트(install.sh·setup.sh)다
ensure_root() {
  if [ "$(id -u)" -ne 0 ]; then
    c_info "root 권한이 필요합니다. sudo 로 다시 실행합니다..."
    exec sudo -E bash "$0" "$@"
  fi
}

# ---- 설치 폴더 권한 확인 (2026-11-20 점검 M3) ----------------------
# root 가 실행·읽는 파일(설치 스크립트 셋, compose, images.tar, .env, secrets/)과 설치 폴더를 다른 계정이 고칠 수 있으면
# 그 계정이 넣은 명령이 다음 실행 때 root 로 돈다. 예전 설치 묶음(Windows tar 로 묶음)을 그냥 풀면 폴더 777·파일 666 이 된다.
# $1 = 경로. 주인이 root(uid 0)이고 그룹·다른 사람 쓰기 권한이 없으면 0. 링크는 권한이 777 로 보여 늘 1
root_only_writable() {
  case "$(stat -c '%u %a' -- "$1" 2>/dev/null || true)" in
    "0 "[0-7][0145][0145]|"0 "[0-7][0-7][0145][0145]) return 0 ;;
    *) return 1 ;;
  esac
}
# 지금 폴더(설치 폴더)에서 부른다. 하나라도 걸리면 아무것도 바꾸지 않고 멈춘다
check_install_perms() {
  local inst parent p label bad=()
  inst="$(pwd -P)"
  for p in . install.sh setup.sh install-common.sh "$COMPOSE_FILE" "$IMAGES_TAR" .env secrets; do
    [ -e "$p" ] || [ -L "$p" ] || continue
    label="$p"; [ "$p" = . ] && label="설치 폴더"
    root_only_writable "$p" || bad+=("$label($(stat -c '주인 %U, 권한 %a' -- "$p" 2>/dev/null || echo '확인 못 함'))")
  done
  # secrets/ 안의 파일·폴더는 모두 root 가 만든다. 다른 계정 것이면 그 계정이 미리 만든 키일 수 있다
  if [ -d secrets ] && [ ! -L secrets ]; then
    while IFS= read -r p; do bad+=("$p"); done < <(find secrets -mindepth 1 \( ! -uid 0 -o -perm /022 \) -printf '%p(주인 %u, 권한 %m)\n' 2>/dev/null)
  fi
  if [ ${#bad[@]} -gt 0 ]; then
    c_err "설치 폴더($inst)에서 root 가 실행하거나 읽는 파일을 다른 계정이 고칠 수 있어 멈춥니다(아무것도 바꾸지 않았습니다):"
    for p in "${bad[@]}"; do c_err "  - $p"; done
    die "예전 설치 묶음을 그대로 풀어 권한이 열린 경우입니다. 다른 계정이 파일을 고치지 않았는지 확인한 뒤(걱정되면 설치 묶음을 tar --no-same-owner --no-same-permissions -xf 로 다시 풀어 덮어씀) root 로 바로잡고 다시 실행하세요:
       chmod -R go-w $inst
       chown root:root $inst $inst/install.sh $inst/setup.sh $inst/install-common.sh $inst/$COMPOSE_FILE   (images.tar 가 남아 있으면 그것도)
       .env 나 secrets/ 의 주인이 root 가 아니면 다른 계정이 만든 것일 수 있습니다. 내용을 확인한 뒤 chown root:root $inst/.env, chown -R root:root $inst/secrets
       (backups/ 는 앱 계정 uid 10001 소유가 맞으므로 주인을 바꾸지 않습니다. 자세한 순서: DEPLOY.md 6장)"
  fi
  # 설치 폴더를 품은 폴더(보통 /home/annual-leave)를 다른 계정이 쓸 수 있으면 설치 폴더를 통째로 바꿔치기해
  # root 가 실행할 스크립트를 넣어 둘 수 있다. 설치 폴더 안 파일과 같이 멈춘다
  parent="$(dirname -- "$inst")"
  if ! root_only_writable "$parent"; then
    c_err "설치 폴더를 품은 폴더($parent)의 주인이 root 가 아니거나 다른 계정이 쓸 수 있어 멈춥니다(아무것도 바꾸지 않았습니다): $(stat -c '주인 %U, 권한 %a' -- "$parent" 2>/dev/null || echo '확인 못 함')"
    die "그 계정이 설치 폴더를 통째로 바꿔 둘 수 있습니다. 설치 폴더 안 파일을 다른 계정이 바꾸지 않았는지 확인한 뒤(걱정되면 설치 묶음을 tar --no-same-owner --no-same-permissions -xf 로 다시 풀어 덮어씀) root 로 바로잡고 다시 실행하세요:
       chown root:root $parent && chmod 755 $parent   (DEPLOY.md 6장)"
  fi
  return 0
}

# ---- 시크릿·설정값 도우미 -----------------------------------------
gen_secret() {  # $1=길이
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -base64 64 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"
  else
    head -c 128 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"
  fi
}

# compose 프로젝트 이름(폴더 이름 annual-leave). DB 볼륨 이름(annual-leave_pgdata)이 여기서 나온다(개발자 문서 3-5).
# 이미지 이름은 폴더와 상관없이 고정이다(위 BACKEND_IMAGE·WEB_IMAGE)
project_name() {
  local n="${COMPOSE_PROJECT_NAME:-$(basename "$(pwd)")}"
  printf '%s' "$n" | tr 'A-Z' 'a-z' | tr -cd 'a-z0-9_-'
}
backend_image() { printf '%s' "$BACKEND_IMAGE"; }
pgdata_volume() { printf '%s_pgdata' "$(project_name)"; }
db_exists() { docker volume inspect "$(pgdata_volume)" >/dev/null 2>&1; }
# postgres 이미지 이름(docker-compose.prod.yml 의 postgres 서비스 image 줄). 못 읽으면 지금 compose 의 값
pg_image() {
  local img
  img="$(grep -E '^[[:space:]]*image:[[:space:]]*postgres:' "$COMPOSE_FILE" 2>/dev/null | head -n 1 | sed -E 's/^[[:space:]]*image:[[:space:]]*//; s/[[:space:]]+$//' || true)"
  printf '%s' "${img:-postgres:16-alpine}"
}

# 설치 묶음의 images.tar 가 설치 폴더에 있으면 Docker 에 넣고 지운다(서버는 인터넷이 없어 이미지를 받거나 만들지 않는다).
# 없으면 아무것도 하지 않는다(이미 넣은 경우). 넣지 못하면 파일을 지우지 않고 멈춘다
load_images() {
  [ -f "$IMAGES_TAR" ] || return 0
  c_info "이미지 넣기: $IMAGES_TAR (몇 분 걸릴 수 있습니다)"
  if ! docker load -i "$IMAGES_TAR"; then
    die "$IMAGES_TAR 를 Docker 에 넣지 못했습니다. 옮기는 도중 파일이 깨졌을 수 있습니다. PC 의 설치 묶음을 다시 옮겨 풀고 다시 실행하세요(개발자 문서 3-13-4)"
  fi
  rm -f "$IMAGES_TAR"
  c_ok "이미지를 넣고 $IMAGES_TAR 를 지웠습니다"
}

# 이미지 세 개(백엔드·웹·postgres)가 Docker 에 있는지 본다. 하나라도 없으면 멈춘다
require_images() {
  local img missing=()
  for img in "$BACKEND_IMAGE" "$WEB_IMAGE" "$(pg_image)"; do
    docker image inspect "$img" >/dev/null 2>&1 || missing+=("$img")
  done
  [ ${#missing[@]} -eq 0 ] && return 0
  die "이미지가 없습니다: ${missing[*]}. 설치 묶음(annual-leave-release.tar)의 $IMAGES_TAR 가 빠졌거나 Docker 에 넣지 못한 것으로 보입니다. PC 에서 만든 설치 묶음을 다시 옮겨 풀고 다시 실행하세요(개발자 문서 3-5)"
}

# DB 볼륨 안을 들여다본다(읽기 전용으로 붙이고 네트워크 없이, 평문 없음).
#   ready   = 초기화된 DB 가 있음(PG_VERSION 있음)
#   empty   = 빈 볼륨
#   partial = 그 밖(DB 만들기가 도중에 끊김. initdb 가 PG_VERSION 을 쓰기 전이라 데이터는 없음)
#   (빈 출력) = 확인하지 못함(postgres 이미지가 없음·Docker 오류)
# install.sh(마스터 키를 새로 만들어도 되는지)와 setup.sh(DB 를 만들어야 하는지)가 함께 쓴다.
# compose 를 거치지 않는다: install.sh 첫 실행 때는 .env·secrets 파일이 아직 없어 compose 가 설정을 읽지 못할 수 있다
pgdata_state() {
  docker run --rm --network none --log-driver none --entrypoint sh \
    -v "$(pgdata_volume):/var/lib/postgresql/data:ro" "$(pg_image)" -c \
    'd=/var/lib/postgresql/data; if [ -s "$d/PG_VERSION" ]; then echo ready; elif [ -z "$(ls -A "$d" 2>/dev/null)" ]; then echo empty; else echo partial; fi' \
    2>/dev/null | tail -n 1 || true
}

# 이 설치 폴더가 아닌 곳에서 만든 같은 이름의 컨테이너(leave-web·leave-backend·leave-postgres)가 있으면 알린다.
# 예전에 다른 폴더에 설치한 연차관리가 서버에 남은 경우다. 새 설치와 컨테이너 이름·포트(80·443)가 같아 함께 켤 수 없다.
# 아무것도 지우지 않는다(같은 서버의 다른 프로그램을 건드리지 않게. 정리는 사람이 개발자 문서 3-13-6 대로 한다)
warn_foreign_containers() {
  local here here_p name dir dir_p found=()
  here="$(pwd)"; here_p="$(pwd -P)"
  for name in leave-web leave-backend leave-postgres; do
    docker container inspect "$name" >/dev/null 2>&1 || continue
    # docker compose 가 붙이는 표시: 그 컨테이너를 만든 compose 파일의 폴더
    dir="$(docker container inspect -f '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}' "$name" 2>/dev/null || true)"
    [ "$dir" = "<no value>" ] && dir=""
    if [ -n "$dir" ]; then
      if [ "$dir" = "$here" ] || [ "$dir" = "$here_p" ]; then continue; fi
      dir_p="$(cd "$dir" 2>/dev/null && pwd -P || true)"
      if [ -n "$dir_p" ] && [ "$dir_p" = "$here_p" ]; then continue; fi
    fi
    found+=("$name(${dir:-만든 폴더 표시 없음})")
  done
  [ ${#found[@]} -eq 0 ] && return 0
  c_warn "이 설치 폴더($here_p)가 아닌 곳에서 만든 컨테이너가 있습니다: ${found[*]}"
  c_warn "예전에 설치한 연차관리가 남아 있는 것으로 보입니다. 새 설치와 컨테이너 이름·포트(80·443)가 같아 함께 켤 수 없습니다"
  c_warn "스크립트는 아무것도 지우지 않습니다. 확인: sudo docker ps -a --format '{{.Names}} {{.Image}} {{.Status}}'"
  c_warn "정리 순서(DB 덤프 먼저, 이름을 적어 하나씩 지우기): 개발자 문서 3-13-6"
  return 0
}

# 암호화 도구 실행. 값은 표준 입력으로만 넘긴다(명령 인자·프로세스 목록에 남지 않게). $1=encrypt|decrypt
# --log-driver none: decrypt 는 평문을 출력하므로, 서버 기본 로그 드라이버가 journald·syslog 여도 시스템 로그에 남기지 않는다.
# 출력은 attach 로 그대로 받는다(재점검 E3)
cipher() {
  docker run --rm -i --log-driver none --network none --entrypoint java \
    -v "$(pwd)/secrets/master_key:/run/keys/master_key:ro,z" "$(backend_image)" \
    -Dloader.main="$TOOL_MAIN" -cp /app/app.jar "$TOOL_LAUNCHER" "$1" --key-file /run/keys/master_key
}
# $1 은 셸 변수로만 넘어간다(printf 는 셸 내장이라 새 프로세스를 만들지 않음)
encrypt_value() { printf '%s' "$1" | cipher encrypt; }
decrypt_value() { printf '%s' "$1" | cipher decrypt; }
is_enc() { case "$1" in ENC\(*) return 0 ;; *) return 1 ;; esac; }
# ENC 면 풀고, 아니면 그대로
plain_of() { if is_enc "$1"; then decrypt_value "$1"; else printf '%s' "$1"; fi; }

# .env 값 읽기. docker compose(compose-go dotenv)가 읽는 방식에 맞춘다(재점검 E1·N7). 둘이 다르게 읽으면 스크립트가
# 검사·준비한 값(예: BACKUP_DIR)과 compose 가 실제로 쓰는 값이 달라진다.
#  - 키: 앞 공백·"export " 허용, = 앞뒤 공백 허용. 같은 키가 여러 번이면 마지막 줄
#  - 따옴표 없는 값: 앞뒤 공백을 지우고, " #"(공백 다음 #) 부터는 주석으로 버린다("값#글자" 의 # 은 값). 줄 끝 CR(Windows CRLF)도 지운다
#  - "…" · '…' 값: 닫는 따옴표까지(뒤의 " # 주석" 은 버림). compose 의 \ 이스케이프·$변수 풀기는 하지 않는다
#    (스크립트가 읽는 값은 ENC 암호문·이름·경로라 쓰지 않음. BACKUP_DIR 에 $ 등이 있으면 prepare_backup_dir 가 멈춘다)
# 키 줄 정규식(grep -E·awk 공용). printf 가 \t 를 진짜 탭으로 바꾼다(옛 mawk 는 [[:space:]] 를 모름)
env_key_re() { printf '^[ \t]*(export[ \t]+)?%s[ \t]*=' "$1"; }
env_get() {
  [ -f .env ] || return 0
  local line
  line="$(grep -E "$(env_key_re "$1")" .env | tail -n 1 || true)"
  [ -n "$line" ] || return 0
  line="${line#*=}"
  # 앞 공백
  line="${line#"${line%%[![:space:]]*}"}"
  case "$line" in
    \"*) line="${line#\"}"; line="${line%%\"*}" ;;
    \'*) line="${line#\'}"; line="${line%%\'*}" ;;
    *)
      line="${line%% #*}"
      # 뒤 공백(CR 포함)
      line="${line%"${line##*[![:space:]]}"}" ;;
  esac
  printf '%s' "$line"
}
# .env 값 쓰기: 같은 키 줄(위 env_get 이 읽는 모양 모두)의 첫 줄을 KEY=값 으로 바꾸고 나머지 같은 키 줄은 지운다
# (예전 평문 줄이 남지 않게). 없으면 끝에 더한다. 파일 권한·주인은 그대로 둔다(cat > 로 덮어씀)
env_set() {
  local tmp
  tmp="$(mktemp)"
  awk -v k="$1" -v v="$2" -v re="$(env_key_re "$1")" \
    'BEGIN{done=0} $0 ~ re {if(!done) print k"="v; done=1; next} {print} END{if(!done) print k"="v}' \
    .env > "$tmp"
  cat "$tmp" > .env
  rm -f "$tmp"
}
# .env 의 SESSION_TIMEOUT(자동 로그아웃 시간) 모양 검사. 비었거나 줄이 없으면 compose 가 10m 을 넘긴다.
# 숫자 + m(분)·h(시간)만 받는다. 단위 없는 숫자(10)는 앱이 초로 읽으므로 막는다(앱도 켜질 때 같은 식으로 검사, SessionTimeoutSettingCheck)
check_session_timeout() {
  local v
  v="$(env_get SESSION_TIMEOUT)"
  [ -z "$v" ] && return 0
  [[ "$v" =~ ^[1-9][0-9]*[mh]$ ]] && return 0
  die ".env 의 SESSION_TIMEOUT 형식이 올바르지 않습니다. 숫자 뒤에 m(분) 또는 h(시간)을 붙여 SESSION_TIMEOUT=10m 이나 SESSION_TIMEOUT=1h 처럼 적은 뒤 다시 실행하세요(단위 없는 숫자는 초로 읽혀 쓸 수 없습니다. 비워 두면 10m)"
}
secret_get() { [ -f "secrets/$1" ] && cat "secrets/$1" || true; }
secret_set() { printf '%s' "$2" > "secrets/$1"; chmod 644 "secrets/$1"; }

# 마스터 키: 개인정보 칸과 ENC 설정값을 모두 여는 유일한 평문 파일
prepare_master_key() {
  [ -f secrets/master_key ] && return 0
  if [ -s secrets/data_key ]; then
    # 예전 이름. 같은 값으로 새 이름을 만들고, data_key 는 바꾸지도 지우지도 않는다(키가 바뀌면 저장된 개인정보를 못 푼다)
    cp -p secrets/data_key secrets/master_key
    c_ok "secrets/data_key 와 같은 값으로 secrets/master_key 를 만들었습니다(data_key 는 그대로 둡니다)"
    return 0
  fi
  # DB 볼륨이 있으면 안을 본다. 초기화된 DB 가 있을 때만 멈춘다(새 키로는 그 DB 의 개인정보를 풀 수 없다).
  # 빈 볼륨·반쯤 만들어진 볼륨에는 데이터가 없으므로 새 키를 만든다. 안을 확인하지 못하면 멈춘다
  if db_exists; then
    local vol state
    vol="$(pgdata_volume)"
    state="$(pgdata_state)"
    case "$state" in
      empty)
        c_info "DB 볼륨($vol)은 있지만 비어 있습니다(데이터 없음) — 새 마스터 키를 만듭니다" ;;
      partial)
        c_warn "DB 볼륨($vol)이 반쯤 만들어진 채 남아 있습니다(데이터 없음) — 새 마스터 키를 만듭니다. setup.sh 가 이 볼륨을 다시 만드는 방법을 안내합니다" ;;
      ready)
        die "DB 볼륨($vol)에 이미 만들어진 DB 가 있는데 마스터 키(secrets/master_key, 예전 data_key)가 없습니다. 새 키를 만들면 그 DB 의 개인정보를 풀 수 없으므로 멈춥니다(아무것도 지우지 않았습니다).
       - 이 설치의 키를 서버 밖에 보관했다면: 그 키를 $(pwd -P)/secrets/master_key 에 넣고 다시 실행하세요.
       - 예전에 설치한 연차관리가 이 서버에 남아 있는 경우(다른 폴더에 설치, 컨테이너 leave-web·leave-backend·leave-postgres):
         2026-11-12 전에 만든 DB 는 새 버전에서 쓸 수 없습니다(DB 기준 구조 V1 이 바뀜). 설치한 사람에게 확인한 뒤
         개발자 문서 3-13-6 순서대로 덤프를 받고, 예전 컨테이너와 볼륨을 이름을 적어 지운 뒤 다시 실행하세요.
         확인: sudo docker ps -a --format '{{.Names}} {{.Image}} {{.Status}}' · sudo docker volume ls" ;;
      *)
        die "DB 볼륨($vol)이 있는데 마스터 키(secrets/master_key, 예전 data_key)가 없고, 볼륨 안을 확인하지 못했습니다(postgres 이미지 $(pg_image) 가 없거나 Docker 오류). 새 키를 만들면 그 안의 DB 를 풀 수 없을 수 있어 멈춥니다(아무것도 지우지 않았습니다).
       - sudo docker images 에 $(pg_image) 가 없으면 설치 묶음을 다시 옮겨 풀고 다시 실행하세요(개발자 문서 3-5).
       - 직접 확인: sudo docker run --rm -v $vol:/d:ro $(pg_image) ls -A /d
         PG_VERSION 이 보이면 만들어진 DB 가 있는 것입니다(예전 설치가 남은 경우 개발자 문서 3-13-6). 아무것도 나오지 않으면 빈 볼륨입니다." ;;
    esac
  fi
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -hex 32 | tr -d '\n' > secrets/master_key
  else
    head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' > secrets/master_key
  fi
  c_ok "secrets/master_key 생성(무작위 마스터 키)"
  c_warn "secrets/master_key 사본을 서버 밖에 따로 보관하세요. 잃으면 개인정보(이메일·이름·사유)·백업·ENC 설정값을 풀 수 없습니다"
}

# 시크릿 폴더: 마스터 키(평문)와 ENC 값 파일들. DB 비밀번호는 DB 를 처음 만들 때(setup.sh 의 init_db) 정한다.
# 마스터 키만 평문 파일이고, 나머지 값은 ENC 암호문으로 둔다(2026-11-12). 폴더 700
# (회사 키 관리를 들이기 전 임시 방식, 2026-11-05).
# install.sh 가 처음 만들고, setup.sh 도 실행할 때마다 다시 부른다(이미 있으면 권한만 맞춤. 예전 data_key 옮기기 포함)
prepare_secrets() {
  local left
  mkdir -p secrets
  chmod 700 secrets
  # setup.sh 의 DB 처음 만들기가 강제로 끝나(kill -9, 전원 끊김 등) 남은 평문 임시 폴더를 지운다(2026-11-20 점검 L7).
  # 그 안에는 DB 이름·사용자·비밀번호 평문이 있다. 신호(HUP·INT·TERM)로 끝난 경우는 setup.sh 가 그 자리에서 지운다
  for left in secrets/.init.*; do
    [ -e "$left" ] || continue
    rm -rf -- "$left"
    c_warn "지난번 DB 만들기가 도중에 끊겨 남은 임시 폴더를 지웠습니다: $left (DB 이름·사용자·비밀번호 평문이 있던 곳)"
  done
  prepare_master_key
  [ -f secrets/mail_password ]   || { : > secrets/mail_password;   c_ok "secrets/mail_password 생성(빈 파일)"; }
  [ -f secrets/holiday_api_key ] || { : > secrets/holiday_api_key; c_ok "secrets/holiday_api_key 생성(빈 파일)"; }
  # 파일은 644: 컨테이너 비-root(appuser) 사용자가 /run/secrets 를 읽어야 함.
  # 상위 디렉터리가 700 이라 호스트의 다른 사용자는 진입 불가 → 실질 보호 유지.
  find secrets -maxdepth 1 -type f -exec chmod 644 {} +
}

# 백업 폴더(정책 › 백업). 앱은 컨테이너 안에서 일반 계정(appuser, uid 10001)으로 돈다. 서버 폴더가 없으면 Docker 가
# root 소유로 만들어 앱이 백업 파일을 쓰지 못하므로, 미리 만들고 주인을 앱 계정으로 바꿔 둔다.
# 위치는 .env 의 BACKUP_DIR(있으면), 없으면 설치 폴더(annual-leave) 안의 backups/
# (docker-compose.prod.yml 기본값 ./backups 와 같은 곳. compose 는 상대 경로를 compose 파일 폴더 기준으로 읽는다, 2026-11-12).
# install.sh 와 setup.sh 를 실행할 때마다(setup.sh 하위 명령 포함) .env 를 다시 읽어 준비한다. 이미 있으면 주인·권한만 다시 맞춘다.
# 부르기 전에 설치 폴더로 옮겨 있어야 한다(지금 폴더 = 설치 폴더)

# 시스템 폴더 자체(폴더 전체의 주인을 바꾸게 되는 곳)면 멈춘다. $1=검사할 경로, $2=안내에 보일 이름
reject_system_dir() {
  case "$1" in
    /|/bin|/boot|/dev|/etc|/home|/lib|/lib32|/lib64|/libx32|/media|/mnt|/opt|/proc|/root|/run|/sbin|/srv|/sys|/tmp|/usr|/var)
      die "BACKUP_DIR($2)은 시스템 폴더라 쓸 수 없습니다(폴더 전체의 주인을 바꾸게 됩니다). .env 의 BACKUP_DIR 을 비워 설치 폴더 안 backups/ 를 쓰거나, 백업 전용 하위 폴더를 적은 뒤 다시 실행하세요" ;;
  esac
}

prepare_backup_dir() {
  local raw dir real inst owner shown
  # 설치 폴더(링크를 푼 실제 경로)
  inst="$(pwd -P)"
  raw="$(env_get BACKUP_DIR)"
  # docker compose 와 다르게 읽힐 수 있거나 볼륨 줄(${BACKUP_DIR}:/backups:z)을 깨는 글자는 받지 않는다(재점검 N7).
  # 공백(경로 안), #, $(compose 가 변수로 풂), 따옴표, \, :(볼륨 구분자)
  case "$raw" in
    *[[:space:]]*|*'#'*|*'$'*|*\"*|*\'*|*\\*|*:*)
      die "BACKUP_DIR($raw)에 공백·#·\$·따옴표·\\·: 를 쓸 수 없습니다(docker compose 가 다르게 읽거나 볼륨 설정이 깨집니다). .env 의 BACKUP_DIR 줄을 BACKUP_DIR=/백업/폴더 모양으로만 적고(줄 끝 설명 없이) 다시 실행하세요" ;;
  esac
  # 비어 있으면 compose(${BACKUP_DIR:-./backups})와 같은 기본 위치: 설치 폴더 안 backups/
  dir="${raw:-$inst/backups}"
  # 아래에서 chown -R 하므로 위험한 위치는 아무것도 바꾸지 않고 멈춘다(2026-11-10 점검 L11, 2026-11-12 재점검 N1).
  # 끝의 / 는 떼고 비교한다(/var/ = /var). 백업 전용 하위 폴더는 괜찮다
  while [ "${#dir}" -gt 1 ] && [ "${dir%/}" != "$dir" ]; do dir="${dir%/}"; done
  case "$dir" in
    /*) ;;
    *) die "BACKUP_DIR($dir)은 / 로 시작하는 절대 경로여야 합니다. .env 를 고친 뒤 다시 실행하세요(비워 두면 설치 폴더 안 backups/)" ;;
  esac
  reject_system_dir "$dir" "$dir"
  # //var 나 /var/../etc 처럼 적어 위 검사를 비껴가지 못하게
  case "$dir/" in
    *//*|*/../*|*/./*) die "BACKUP_DIR($dir)에 // 나 . · .. 을 쓸 수 없습니다. .env 에 실제 폴더 경로를 적은 뒤 다시 실행하세요" ;;
  esac

  # 링크(심볼릭 링크)로 다른 곳을 가리켜도 실제 위치로 다시 검사한다. 아직 없는 폴더도 풀 수 있게 -m
  real="$(realpath -m -- "$dir" 2>/dev/null || readlink -m -- "$dir" 2>/dev/null || true)"
  [ -n "$real" ] || die "BACKUP_DIR($dir)의 실제 경로를 확인하지 못했습니다(realpath 또는 readlink 가 필요합니다)"
  shown="$dir"; [ "$real" = "$dir" ] || shown="$dir → 실제 $real"
  case "$real" in
    /*) ;;
    *) die "BACKUP_DIR($shown)의 실제 경로가 절대 경로가 아닙니다. .env 를 확인하세요" ;;
  esac
  reject_system_dir "$real" "$shown"

  # 설치 폴더 자체나 그 상위 폴더면 설치 폴더 전체(secrets/ 포함)의 주인이 앱 계정으로 바뀐다. secrets/ 안도 마찬가지
  if [ "$real" = "$inst" ]; then
    die "BACKUP_DIR($shown)이 설치 폴더와 같습니다. 설치 폴더 전체의 주인이 앱 계정으로 바뀌므로 쓸 수 없습니다. .env 의 BACKUP_DIR 을 비워 $inst/backups 를 쓰세요"
  fi
  case "$inst/" in
    "$real"/*) die "BACKUP_DIR($shown)이 설치 폴더($inst)를 품은 상위 폴더입니다. 마스터 키가 든 secrets/ 까지 앱 계정 소유가 되므로 쓸 수 없습니다. .env 의 BACKUP_DIR 을 비워 $inst/backups 를 쓰세요" ;;
  esac
  case "$real/" in
    "$inst/secrets"/*) die "BACKUP_DIR($shown)이 secrets/ 폴더 안입니다. 마스터 키 폴더의 주인이 바뀌므로 쓸 수 없습니다. .env 의 BACKUP_DIR 을 비워 $inst/backups 를 쓰세요" ;;
  esac

  # 이미 있는 폴더: 다른 용도로 쓰던 폴더(예: /var/backups 의 시스템 백업)를 통째로 가져가지 않게,
  # 비어 있지 않은데 주인이 앱 계정(uid 10001)이 아니면 아무것도 바꾸지 않고 멈춘다
  if [ -e "$real" ] && [ ! -d "$real" ]; then
    die "BACKUP_DIR($shown)이 폴더가 아니라 파일입니다. .env 의 BACKUP_DIR 을 확인하세요"
  fi
  if [ -d "$real" ] && [ -n "$(ls -A -- "$real" 2>/dev/null)" ]; then
    owner="$(stat -c %u -- "$real" 2>/dev/null || true)"
    if [ "$owner" != 10001 ]; then
      die "BACKUP_DIR($shown)은 이미 파일이 든 폴더이고 주인이 앱 계정(uid 10001)이 아닙니다(지금 주인 uid ${owner:-?}). 다른 프로그램이 쓰는 폴더일 수 있어 아무것도 바꾸지 않았습니다. ls -la $real 로 안의 파일을 확인하고, 백업 전용 새 폴더를 적거나 BACKUP_DIR 을 비워 설치 폴더 안 backups/ 를 쓰세요. 이 폴더가 예전 백업 폴더가 맞으면 직접 sudo chown -R 10001:10001 $real 한 뒤 다시 실행하세요"
    fi
  fi

  mkdir -p "$real/import"
  chown -R 10001:10001 "$real"
  # 백업 파일에는 전 직원 정보가 들어 있으므로 앱 계정(과 root)만 접근
  chmod 700 "$real"
  c_ok "백업 폴더 준비: $shown (주인 uid 10001)"
  # 컨테이너의 앱 계정 uid 10001 은 서버에서도 같은 숫자다. 서버에 그 uid 를 쓰는 계정(사내 LDAP 계정 등)이 있으면
  # 그 계정도 백업(전 직원 정보)을 읽고 import/ 에 복원용 파일을 넣을 수 있다. 멈추지 않고 계정 이름만 알린다(2026-11-20 점검 L9)
  local acct
  acct="$(getent passwd 10001 2>/dev/null | head -n 1 | cut -d: -f1 || true)"
  if [ -n "$acct" ]; then
    c_warn "이 서버에 uid 10001 계정($acct)이 있습니다. 백업 폴더의 주인이 uid 10001(앱 계정)이라 이 계정도 백업 파일을 읽고 import/ 에 파일을 넣을 수 있습니다."
    c_warn "누가 쓰는 계정인지 서버 담당자와 확인하세요. 쓰지 않는 계정이면 정리하고, 쓰는 계정이면 그 계정으로 이 서버에 접속하지 않게 합니다"
  fi
}
