#!/usr/bin/env bash
# =====================================================================
#  연차관리 시스템 설치 2단계: 설정 마무리 · 켜기 (새 버전으로 올릴 때도 이것)
#  먼저 install.sh(1단계)로 Docker 설치, 마스터 키, .env 만들기를 끝내고 .env 를 고친 뒤 실행한다.
#  - 백업 폴더 준비(.env 의 BACKUP_DIR, 실행할 때마다)
#  - 백엔드 이미지 만들기(폐쇄망 --offline 이면 docker load 한 이미지 확인만)
#  - DB 처음 만들기(DB 볼륨이 없을 때만), 평문 설정값을 암호문(ENC)으로 바꾸기
#  - 비어 있는 메일 계정·메일 비밀번호·공휴일 키 넣기, (선택) 컨테이너 켜기
#
#  사용법 (annual-leave 폴더에서):
#    sudo bash setup.sh                   # 처음 설치 마무리 · 새 버전 올리기
#    sudo bash setup.sh --offline         # 폐쇄망: 이미지를 만들지 않고 docker load 한 이미지를 씀(DEPLOY.md 4-1)
#
#  하위 명령:
#    sudo bash setup.sh encrypt-config        # 메일 계정·발신 주소·메일 비밀번호·공휴일 키를 평문으로 입력 → ENC 로 저장
#    sudo bash setup.sh decrypt-config 이름   # 저장된 값을 평문으로 보기(화면에 평문이 나옴)
#                                             #   이름: POSTGRES_DB POSTGRES_USER MAIL_USERNAME MAIL_FROM
#                                             #         db_password mail_password holiday_api_key
#    sudo bash setup.sh init-db               # DB 볼륨이 비었을 때 같은 이름·사용자·비밀번호로 다시 만들기
#    (세 명령 모두 --offline 을 붙이면 이미지를 만들지 않음)
# =====================================================================
set -euo pipefail

# ---- 공용 함수 불러오기 --------------------------------------------
# 지금 폴더와 상관없이 이 스크립트 옆의 파일을 쓴다(sudo 로 다시 실행해도 같은 경로)
SCRIPT_DIR="$(CDPATH='' cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if [ ! -f "$SCRIPT_DIR/install-common.sh" ]; then
  printf '[ERR ] %s\n' "$SCRIPT_DIR 에 install-common.sh 가 없습니다. 배포 패키지를 다시 풀고, 먼저 install.sh 를 실행하세요" >&2
  exit 1
fi
# shellcheck source=install-common.sh
. "$SCRIPT_DIR/install-common.sh"

# ---- 설정 ----------------------------------------------------------
INIT_CONTAINER="leave-postgres-init"

OFFLINE=0
SUBCMD=""
SUBARG=""
INIT_TMP=""

# ---- 인자 파싱 -----------------------------------------------------
# 아래 반복문이 읽은 옵션을 지우므로, sudo 로 다시 실행할 때 넘길 원래 옵션을 먼저 저장한다
ORIG_ARGS=("$@")
while [ $# -gt 0 ]; do
  case "$1" in
    --offline) OFFLINE=1; shift ;;
    encrypt-config|init-db) SUBCMD="$1"; shift ;;
    decrypt-config) SUBCMD="$1"; SUBARG="${2:-}"; shift; [ $# -gt 0 ] && shift ;;
    --os|-f|--file)
      die "$1 은 install.sh 의 옵션입니다(setup.sh 는 Docker 설치·압축 해제를 하지 않습니다)" ;;
    -h|--help)
      awk 'NR==1{next} /^#/{print substr($0,2); next} {exit}' "$0"; exit 0 ;;
    *) die "알 수 없는 옵션: $1 (--help 참고)";;
  esac
done

# 옵션이 없을 때도 set -u 에서 멈추지 않게(bash 4.3 이하는 빈 배열을 "정의 안 됨"으로 본다)
ensure_root ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}

# ---- 먼저 install.sh 를 했는지 확인 --------------------------------
# 이미지·볼륨 이름이 폴더 이름(annual-leave)에서 나오므로 패키지 폴더로 옮겨서 돈다
cd "$SCRIPT_DIR"
[ -f "$COMPOSE_FILE" ] || die "$COMPOSE_FILE 이 없습니다. 압축을 푼 annual-leave 폴더 안의 setup.sh 로 실행하세요"
command -v docker >/dev/null 2>&1 || die "Docker 가 없습니다. 먼저 install.sh 를 실행하세요: sudo bash install.sh"
[ -f .env ] || die ".env 가 없습니다. 먼저 install.sh 를 실행하세요(.env 를 만들어 줍니다): sudo bash install.sh"
[ -d secrets ] || die "secrets 폴더가 없습니다. 먼저 install.sh 를 실행하세요: sudo bash install.sh"

# ---- 시크릿 · 백업 폴더 (실행할 때마다) ---------------------------
# 시크릿: 이미 있으면 권한만 다시 맞춘다. 2026-11-12 전 설치는 여기서 data_key 와 같은 값으로 master_key 를 만든다
prepare_secrets
# 백업 폴더: .env 의 BACKUP_DIR 을 바꿨으면 그 위치로 준비한다(하위 명령 포함, 2026-11-10 점검 L18)
prepare_backup_dir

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

cleanup_init() {
  if [ -n "$INIT_TMP" ]; then rm -rf "$INIT_TMP"; INIT_TMP=""; fi
  docker rm -f "$INIT_CONTAINER" >/dev/null 2>&1 || true
}

# DB 볼륨 안을 들여다본다(읽기만, 평문 없음): ready = 초기화됨(PG_VERSION 있음), empty = 빈 볼륨, partial = 그 밖(도중에 끊김)
pgdata_state() {
  docker compose -f "$COMPOSE_FILE" run --rm --no-deps -T --entrypoint sh postgres -c \
    'd=/var/lib/postgresql/data; if [ -s "$d/PG_VERSION" ]; then echo ready; elif [ -z "$(ls -A "$d" 2>/dev/null)" ]; then echo empty; else echo partial; fi' \
    2>/dev/null | tail -n 1 || true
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
        c_info "DB 볼륨($vol)은 있지만 비어 있습니다(DB 를 만들기 전에 켜 본 경우 등) — 이 볼륨에 DB 를 만듭니다" ;;
      partial)
        die "DB 볼륨($vol)이 반쯤 만들어진 채로 남아 있습니다(DB 만들기가 도중에 끊긴 것으로 보입니다). 볼륨은 자동으로 지우지 않습니다. 데이터가 없는 새 설치라면: sudo docker compose -f $COMPOSE_FILE rm -sf postgres && sudo docker volume rm $vol 뒤 sudo bash setup.sh init-db 를 실행하세요. 데이터가 있을 수 있으면 먼저 DEPLOY.md 6-4·13장을 보세요" ;;
      *)
        die "DB 볼륨($vol)의 상태를 확인하지 못했습니다(postgres 이미지·Docker 상태 확인). 폐쇄망이면 postgres:16-alpine 이미지를 docker load 했는지 확인하세요" ;;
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

  trap cleanup_init EXIT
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
  trap - EXIT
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

# ---- 하위 명령 (이미지가 없을 때만 만든다) ------------------------
if [ -n "$SUBCMD" ]; then
  if ! docker image inspect "$(backend_image)" >/dev/null 2>&1; then ensure_backend_image; fi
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
  c_warn "라이선스 키가 없으면 앱은 켜지지만 로그인을 포함한 모든 기능이 막힙니다(LicenseEnforcementFilter)."
  read -rp "그래도 계속할까요? [y/N]: " ans || ans=""
  case "$ans" in
    y|Y) c_info "계속합니다. 라이선스를 받으면 .env 에 넣고 sudo bash setup.sh 로 다시 켜세요" ;;
    *) c_info "멈췄습니다. .env 의 ${missing[*]} 를 채운 뒤 다시 실행하세요: sudo nano $(pwd)/.env"; exit 1 ;;
  esac
}
check_license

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
    *) c_info "나중에 넣으려면: sudo bash setup.sh encrypt-config" ;;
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
