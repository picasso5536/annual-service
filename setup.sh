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
