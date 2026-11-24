#!/usr/bin/env bash
# =====================================================================
#  연차관리 시스템 설치 2단계: 설정 마무리 · 켜기 (새 버전으로 바꿀 때도 이것)
#  먼저 install.sh(1단계)로 이미지 넣기, 마스터 키, .env 만들기를 끝내고 .env 를 고친 뒤 실행한다.
#  - 이미지 넣기(설치 폴더에 images.tar 가 있으면 Docker 에 넣고 지움. 이미지를 만들거나 내려받지 않음)
#  - 백업 폴더 준비(.env 의 BACKUP_DIR, 실행할 때마다)
#  - DB 처음 만들기(DB 볼륨이 없을 때만), 평문 설정값을 암호문(ENC)으로 바꾸기
#  - 비어 있는 메일 계정·메일 비밀번호·공휴일 키 넣기, (선택) 컨테이너 켜기
#
#  사용법 (설치 폴더 annual-leave 에서):
#    bash setup.sh                        # 처음 설치 마무리 · 새 버전으로 바꾸기(개발자 문서 3-8, 3-10)
#
#  하위 명령 (images.tar 가 있으면 먼저 넣는다):
#    bash setup.sh encrypt-config        # 메일 계정·발신 주소·메일 비밀번호·공휴일 키를 평문으로 입력 → ENC 로 저장
#    bash setup.sh decrypt-config 이름   # 저장된 값을 평문으로 보기(화면에 평문이 나옴)
#                                        #   이름: POSTGRES_DB POSTGRES_USER MAIL_USERNAME MAIL_FROM
#                                        #         db_password mail_password holiday_api_key
#    bash setup.sh init-db               # DB 볼륨이 비었을 때 같은 이름·사용자·비밀번호로 다시 만들기
# =====================================================================
set -euo pipefail

# ---- 공용 함수 불러오기 --------------------------------------------
# 지금 폴더와 상관없이 이 스크립트 옆의 파일을 쓴다(sudo 로 다시 실행해도 같은 경로)
SCRIPT_DIR="$(CDPATH='' cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if [ ! -f "$SCRIPT_DIR/install-common.sh" ]; then
  printf '[ERR ] %s\n' "$SCRIPT_DIR 에 install-common.sh 가 없습니다. 설치 묶음(annual-leave-release.tar)을 다시 풀고, 먼저 install.sh 를 실행하세요(개발자 문서 3-5)" >&2
  exit 1
fi
# 공용 함수 파일은 root 가 불러 실행하므로, 다른 계정이 고칠 수 있으면 불러오기 전에 멈춘다(주인 root, 그룹·다른 사람 쓰기 없음).
# 나머지 파일·폴더는 아래 check_install_perms 가 본다(2026-11-20 점검 M3)
case "$(stat -c '%u %a' -- "$SCRIPT_DIR/install-common.sh" 2>/dev/null || true)" in
  "0 "[0-7][0145][0145]|"0 "[0-7][0-7][0145][0145]) ;;
  *)
    printf '[ERR ] %s\n' "$SCRIPT_DIR/install-common.sh 의 주인이 root 가 아니거나 다른 계정이 고칠 수 있어 멈춥니다(지금: $(stat -c '주인 %U, 권한 %a' -- "$SCRIPT_DIR/install-common.sh" 2>/dev/null || echo '확인 못 함')). 다른 계정이 고치지 않았는지 확인한 뒤 root 로 바로잡고 다시 실행하세요: chmod -R go-w $SCRIPT_DIR && chown root:root $SCRIPT_DIR $SCRIPT_DIR/*.sh $SCRIPT_DIR/docker-compose.prod.yml (DEPLOY.md 6장)" >&2
    exit 1 ;;
esac
# shellcheck source=install-common.sh
. "$SCRIPT_DIR/install-common.sh"

# ---- 설정 ----------------------------------------------------------
INIT_CONTAINER="leave-postgres-init"

SUBCMD=""
SUBARG=""
INIT_TMP=""

# ---- 인자 파싱 -----------------------------------------------------
# 아래 반복문이 읽은 옵션을 지우므로, sudo 로 다시 실행할 때 넘길 원래 옵션을 먼저 저장한다
ORIG_ARGS=("$@")
while [ $# -gt 0 ]; do
  case "$1" in
    # 예전 폐쇄망 옵션. 이제 늘 폐쇄망 방식(이미지를 만들지 않음)이라 받기만 하고 무시한다
    --offline) shift ;;
    encrypt-config|init-db) SUBCMD="$1"; shift ;;
    decrypt-config) SUBCMD="$1"; SUBARG="${2:-}"; shift; [ $# -gt 0 ] && shift ;;
    -h|--help)
      awk 'NR==1{next} /^#/{print substr($0,2); next} {exit}' "$0"; exit 0 ;;
    *) die "알 수 없는 옵션: $1 (--help 참고)";;
  esac
done

# 옵션이 없을 때도 set -u 에서 멈추지 않게(bash 4.3 이하는 빈 배열을 "정의 안 됨"으로 본다)
ensure_root ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}

# ---- 먼저 install.sh 를 했는지 확인 --------------------------------
# 볼륨 이름이 폴더 이름(annual-leave)에서 나오므로 설치 폴더로 옮겨서 돈다
cd "$SCRIPT_DIR"
[ -f "$COMPOSE_FILE" ] || die "$COMPOSE_FILE 이 없습니다. 설치 묶음을 풀어 나온 annual-leave 폴더 안의 setup.sh 로 실행하세요"
# 설치 폴더·스크립트·compose·.env·secrets/ 를 다른 계정이 고칠 수 있으면 멈춘다(2026-11-20 점검 M3)
check_install_perms
command -v docker >/dev/null 2>&1 || die "Docker 가 없습니다. 개발자 문서 3-4 대로 설치하고, 먼저 install.sh 를 실행하세요: bash install.sh"
[ -f .env ] || die ".env 가 없습니다. 먼저 install.sh 를 실행하세요(.env 를 만들어 줍니다): bash install.sh"
[ -d secrets ] || die "secrets 폴더가 없습니다. 먼저 install.sh 를 실행하세요: bash install.sh"

# ---- 이미지 넣기 (실행할 때마다, 하위 명령 포함) -------------------
# 새 버전 묶음을 풀었으면 images.tar 를 Docker 에 넣고 지운다. 이미지를 만들거나 내려받지 않는다(폐쇄망).
# 아래 시크릿 준비·DB 만들기·암호화 도구가 이 이미지들을 쓴다
load_images
require_images

# ---- 예전 설치 확인 ------------------------------------------------
# 다른 폴더에 설치한 예전 연차관리 컨테이너(leave-*)가 남아 있으면 알린다(지우지 않음, 개발자 문서 3-13-6)
warn_foreign_containers

# ---- 지난번 DB 만들기가 끊겨 남은 것 정리 (2026-11-20 점검 L7) ------
# 임시 컨테이너는 따로(-d) 돌므로 setup.sh 가 강제로 끝나도 남는다. 그대로 두면 다음에 켤 leave-postgres 와 같은 DB 볼륨을
# 함께 쓰게 되므로 먼저 멈추고 지운다(정상 종료로 멈춰 DB 를 깨끗이 닫음). 평문 임시 폴더(secrets/.init.*)는 prepare_secrets 가 지운다
if docker container inspect "$INIT_CONTAINER" >/dev/null 2>&1; then
  docker stop -t 30 "$INIT_CONTAINER" >/dev/null 2>&1 || true
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
  c_warn "지난번 DB 만들기가 도중에 끊겨 남은 임시 컨테이너($INIT_CONTAINER)를 멈추고 지웠습니다"
fi

# ---- 시크릿 · 백업 폴더 (실행할 때마다) ---------------------------
# 시크릿: 이미 있으면 권한만 다시 맞춘다. 2026-11-12 전 설치는 여기서 data_key 와 같은 값으로 master_key 를 만든다
prepare_secrets
# 백업 폴더: .env 의 BACKUP_DIR 을 바꿨으면 그 위치로 준비한다(하위 명령 포함, 2026-11-10 점검 L18)
prepare_backup_dir

cleanup_init() {
  if [ -n "$INIT_TMP" ]; then rm -rf "$INIT_TMP"; INIT_TMP=""; fi
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
}

# DB 볼륨 안 보기(pgdata_state: ready·empty·partial·빈 출력)는 install-common.sh 에 있다
# (install.sh 가 마스터 키를 새로 만들어도 되는지 볼 때도 같은 검사를 쓴다)

# 빈 DB 볼륨($1)을 붙이고 있는 컨테이너를 멈추고 지운다. setup.sh 전에 docker compose up -d 를 하면 leave-postgres 가
# "uninitialized" 로 멈췄다가 재시작 정책(unless-stopped)으로 계속 다시 켜진다. 그대로 두면 임시 컨테이너가 DB 를 만드는 도중
# 다시 켜진 leave-postgres 가 같은 데이터 폴더를 열 수 있다. 빈 볼륨이라 지울 데이터는 없고, 다음 up -d 가 다시 만든다.
# 붙은 컨테이너가 없으면 아무것도 하지 않는다. 지운 뒤에도 남아 있으면 DB 를 만들지 않고 멈춘다
stop_pgdata_users() {
  local vol="$1" ids id name left
  ids="$(docker ps -aq --filter "volume=$vol" 2>/dev/null || true)"
  [ -n "$ids" ] || return 0
  for id in $ids; do
    name="$(docker container inspect -f '{{.Name}}' "$id" 2>/dev/null || true)"
    name="${name#/}"
    # 정상 종료로 멈춘다(임시 컨테이너 정리와 같은 방식). 사람이 멈춘 것으로 표시되어 재시작 정책이 다시 켜지 않는다
    docker stop -t 30 "$id" >/dev/null 2>&1 || true
    docker rm -f "$id" >/dev/null 2>&1 || true
    c_warn "DB 볼륨($vol)을 붙이고 있던 컨테이너(${name:-$id})를 멈추고 지웠습니다(DB 를 만들기 전에 켜 둔 경우). DB 를 만든 뒤 다시 켜면 새로 만들어집니다"
  done
  left="$(docker ps -aq --filter "volume=$vol" 2>/dev/null || true)"
  [ -z "$left" ] || die "DB 볼륨($vol)을 붙이고 있는 컨테이너를 지우지 못해 DB 를 만들지 않고 멈춥니다. sudo docker ps -a --filter volume=$vol 로 확인하고, sudo docker compose -f $COMPOSE_FILE rm -sf postgres 뒤 다시 실행하세요"
}

# 값 하나를 ENC 로: 이미 ENC 면 그대로 둔다(같은 암호문 유지), 아니면 평문을 암호화. $1=지금 값(ENC 또는 평문), $2=평문
enc_of() { if is_enc "$1"; then printf '%s' "$1"; else encrypt_value "$2"; fi; }

# DB 처음 만들기(볼륨이 없거나 빈 볼륨일 때만). postgres 이미지는 DB 이름·사용자·비밀번호를 데이터 폴더가 비었을 때 한 번만 쓰고
# 암호문은 풀 수 없다. 그래서 평문 임시 파일(root 만, 600)로 한 번 만들고, .env·secrets 에는 ENC 만 남긴다.
# 볼륨을 다시 만들 때(복원·재설치)도 같은 함수: 지금 .env·secrets 의 값(ENC 면 풀어서)을 그대로 쓴다
init_db() {
  local vol state cur db user pw enc_db enc_user enc_pw i ok
  vol="$(pgdata_volume)"
  # 볼륨이 있기만 하면 건너뛰지 않고, 초기화가 끝났는지 본다(재점검 E4). 반쯤 만들어진 볼륨은 지우지 않고 멈춘다
  if db_exists; then
    state="$(pgdata_state)"
    case "$state" in
      ready)
        c_ok "DB 볼륨($vol)이 이미 만들어져 있습니다 — DB 만들기 건너뜀"
        return 0 ;;
      empty)
        c_info "DB 볼륨($vol)은 있지만 비어 있습니다(DB 를 만들기 전에 켜 본 경우 등) — 이 볼륨에 DB 를 만듭니다"
        # 먼저 켜 둔 leave-postgres 가 같은 데이터 폴더를 함께 열지 않게 내린다
        stop_pgdata_users "$vol" ;;
      partial)
        die "DB 볼륨($vol)이 반쯤 만들어진 채로 남아 있습니다(DB 만들기가 도중에 끊긴 것으로 보입니다). 볼륨은 자동으로 지우지 않습니다. 데이터가 없는 새 설치라면: sudo docker compose -f $COMPOSE_FILE rm -sf postgres && sudo docker volume rm $vol 뒤 sudo bash setup.sh init-db 를 실행하세요. 데이터가 있을 수 있으면 먼저 개발자 문서 3-13-14·10-2 장을 보세요" ;;
      *)
        die "DB 볼륨($vol)의 상태를 확인하지 못했습니다(postgres 이미지·Docker 상태 확인). sudo docker images 에 $(pg_image) 가 있는지 확인하세요(개발자 문서 3-13-9)" ;;
    esac
  else
    c_info "DB 를 처음 만듭니다(볼륨 $vol)"
  fi
  cur="$(env_get POSTGRES_DB)";   db="$(plain_of "${cur:-annual_leave}")"   || die "POSTGRES_DB 를 풀지 못했습니다(master_key 확인)"
  enc_db="$(enc_of "$cur" "$db")"     || die "설정값 암호화 도구를 실행하지 못했습니다"
  cur="$(env_get POSTGRES_USER)"; user="$(plain_of "${cur:-leave}")"       || die "POSTGRES_USER 를 풀지 못했습니다(master_key 확인)"
  enc_user="$(enc_of "$cur" "$user")" || die "설정값 암호화 도구를 실행하지 못했습니다"
  cur="$(secret_get db_password)"
  if [ -n "$cur" ]; then
    # 지난번에 도중에 끊겼어도 그때 적어 둔 같은 비밀번호를 쓴다
    pw="$(plain_of "$cur")" || die "secrets/db_password 를 풀지 못했습니다(master_key 확인)"
  else
    pw="$(gen_secret 28)"
  fi
  enc_pw="$(enc_of "$cur" "$pw")"     || die "설정값 암호화 도구를 실행하지 못했습니다"
  [ -n "$db" ] && [ -n "$user" ] && [ -n "$pw" ] || die "DB 이름·사용자·비밀번호 중 빈 값이 있습니다"
  # DB 를 만들기 **전에** 암호문을 .env·secrets 에 먼저 적는다(재점검 E4). 도중에 끊겨도 다시 실행하면 같은 이름·사용자·비밀번호를 쓰고,
  # DB 를 만든 뒤 적기가 실패해 비밀번호를 잃는 일도 없다
  env_set POSTGRES_DB "$enc_db"
  env_set POSTGRES_USER "$enc_user"
  secret_set db_password "$enc_pw"
  c_ok "DB 이름·사용자(.env)와 비밀번호(secrets/db_password)를 암호문(ENC)으로 먼저 적었습니다"

  # 끝날 때 평문 임시 폴더와 임시 컨테이너를 지운다. SSH 끊김(HUP)·Ctrl+C(INT)·kill(TERM)도 잡는다: 비대화형 bash 는
  # 잡지 않은 신호로 끝나면 EXIT trap 을 돌리지 않을 수 있다(2026-11-20 점검 L7). kill -9·전원 끊김은 다음 실행 때 지운다(위 정리, prepare_secrets)
  trap cleanup_init EXIT
  trap 'cleanup_init; exit 129' HUP
  trap 'cleanup_init; exit 130' INT
  trap 'cleanup_init; exit 143' TERM
  INIT_TMP="$(mktemp -d "$(pwd)/secrets/.init.XXXXXX")"
  printf '%s' "$db"   > "$INIT_TMP/db"
  printf '%s' "$user" > "$INIT_TMP/user"
  printf '%s' "$pw"   > "$INIT_TMP/password"
  # 임시 컨테이너 로그는 json-file 로: 서버 기본 로그 드라이버가 journald·syslog 면 DB 이름·사용자가 든 오류 줄이
  # 시스템 로그에 남을 수 있다. json-file 은 컨테이너와 함께 지워지고(cleanup_init), 실패 때 docker logs 로 원인을 볼 수 있다(재점검 E3)
  printf 'services:\n  postgres:\n    logging:\n      driver: json-file\n' > "$INIT_TMP/compose-init.yml"
  chmod 600 "$INIT_TMP"/*
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
  # *_FILE: 평문을 명령 인자·컨테이너 환경에 남기지 않는다(진입 스크립트가 root 로 한 번 읽고 지움)
  docker compose -f "$COMPOSE_FILE" -f "$INIT_TMP/compose-init.yml" run -d --no-deps --name "$INIT_CONTAINER" \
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
    die "DB 를 만들지 못했습니다. 위 로그를 확인하고, 볼륨을 지운 뒤(sudo docker volume rm $vol) sudo bash setup.sh init-db 로 다시 만드세요(이름·사용자·비밀번호는 적어 둔 같은 값을 씁니다)"
  fi
  docker stop "$INIT_CONTAINER" >/dev/null
  cleanup_init
  trap - EXIT HUP INT TERM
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
  echo "  입력한 앞뒤 공백도 그대로 저장됩니다(공백이 들어가지 않게 주의하세요)"
  echo "======================================================"
  for item in "MAIL_USERNAME|env|메일 계정(SMTP 로그인 아이디)" "MAIL_FROM|env|메일 발신 주소" \
              "mail_password|secret|메일 계정 비밀번호" "holiday_api_key|secret|공공데이터포털 Decoding 키"; do
    IFS='|' read -r name kind label <<< "$item"
    if [ "$kind" = env ]; then current="$(env_get "$name")"; else current="$(secret_get "$name")"; fi
    if [ -z "$current" ]; then state="비어 있음"; elif is_enc "$current"; then state="암호화됨"; else state="평문"; fi
    # IFS= : 앞뒤 공백을 지우지 않고 입력 그대로 받는다(-r 은 \ 도 그대로, 재점검 E6)
    if [ "$kind" = secret ]; then
      IFS= read -rsp "$label ($name, 지금: $state): " val || val=""; echo
    else
      IFS= read -rp "$label ($name, 지금: $state): " val || val=""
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

# ---- 하위 명령 (이미지는 위에서 넣고 확인함) -----------------------
if [ -n "$SUBCMD" ]; then
  case "$SUBCMD" in
    encrypt-config) encrypt_config ;;
    decrypt-config) decrypt_config ;;
    init-db)        init_db ;;
  esac
  exit 0
fi

# ---- 라이선스 확인 (켜기 전 흐름에서만, 하위 명령에서는 묻지 않음) --
check_license() {
  local missing=() ans
  [ -n "$(env_get LICENSE_KEY)" ]  || missing+=("LICENSE_KEY")
  [ -n "$(env_get LICENSE_HOST)" ] || missing+=("LICENSE_HOST")
  [ ${#missing[@]} -eq 0 ] && return 0
  c_warn ".env 의 라이선스 값이 비어 있습니다: ${missing[*]}"
  c_warn "라이선스 키가 없거나, 키에 설치처가 있는데 LICENSE_HOST 가 비어 있거나 다르면 앱은 켜지지만 로그인을 포함한 모든 기능이 막힙니다(LicenseEnforcementFilter)."
  read -rp "그래도 계속할까요? [y/N]: " ans || ans=""
  case "$ans" in
    y|Y) c_info "계속합니다. 라이선스를 받으면 .env 에 넣고 sudo bash setup.sh 로 다시 켜세요" ;;
    *) c_info "멈췄습니다. .env 의 ${missing[*]} 를 채운 뒤 다시 실행하세요: vi $(pwd)/.env"; exit 1 ;;
  esac
}
# 자동 로그아웃 시간: 형식이 틀리면 앱이 켜지지 않으므로 DB 만들기·켜기 전에 멈춘다(묻기 전에)
check_session_timeout
check_license

# ---- DB 처음 만들기 · 설정값 암호화 --------------------------------
init_db
convert_plaintext
mail_user="$(env_get MAIL_USERNAME)"
if [ -z "$mail_user" ] || [ ! -s secrets/mail_password ] || [ ! -s secrets/holiday_api_key ]; then
  c_warn "메일 계정·메일 비밀번호·공휴일 API 키 중 비어 있는 것이 있습니다(쓰지 않으면 그대로 둬도 됩니다)."
  read -rp "지금 넣을까요? (평문으로 입력하면 ENC 로 저장) [y/N]: " ans || ans=""
  case "$ans" in
    y|Y) encrypt_config ;;
    *) c_info "나중에 넣으려면: sudo bash setup.sh encrypt-config" ;;
  esac
fi

# ---- 기동 여부 확인 ------------------------------------------------
# 이미지는 위에서 넣은 것을 쓴다(만들지 않음). 이미지가 바뀐 컨테이너만 새로 만든다
UP_CMD="docker compose -f $COMPOSE_FILE up -d"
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
