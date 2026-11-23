#!/usr/bin/env bash
# =====================================================================
#  연차관리 시스템 설치 1단계: 새 서버 준비 (서버마다 처음 한 번)
#  설치 묶음(annual-leave-release.tar)을 푼 설치 폴더(/home/annual-leave/annual-leave)에서 실행한다.
#  - Docker·docker compose 확인(설치하지 않음. 없으면 개발자 문서 3-4 대로 먼저 설치)
#  - 이미지 넣기(images.tar → Docker, 넣은 뒤 images.tar 지움)
#  - 마스터 키·시크릿 파일 준비, 백업 폴더 준비, 설정 파일 .env 만들기
#  끝나면 .env 를 고친 뒤 2단계 setup.sh 를 실행한다
#  (DB 처음 만들기, 설정값 암호화(ENC), 컨테이너 켜기. 새 버전으로 바꿀 때도 setup.sh)
#  서버는 인터넷이 없다고 보고(폐쇄망) 아무것도 내려받지 않는다.
#
#  사용법 (설치 폴더에서):
#    bash install.sh
#
#  다음 단계 (.env 를 고친 뒤):
#    bash setup.sh
#  .env 가 이미 있으면 덮어쓰지 않는다
# =====================================================================
set -euo pipefail

# ---- 공용 함수 불러오기 --------------------------------------------
# 지금 폴더와 상관없이 이 스크립트 옆의 파일을 쓴다(sudo 로 다시 실행해도 같은 경로)
SCRIPT_DIR="$(CDPATH='' cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if [ ! -f "$SCRIPT_DIR/install-common.sh" ]; then
  printf '[ERR ] %s\n' "$SCRIPT_DIR 에 install-common.sh 가 없습니다. 설치 묶음(annual-leave-release.tar)을 다시 풀고, 풀린 annual-leave 폴더에서 실행하세요(개발자 문서 3-5)" >&2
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

# ---- 인자 파싱 -----------------------------------------------------
# 아래 반복문이 읽은 옵션을 지우므로, sudo 로 다시 실행할 때 넘길 원래 옵션을 먼저 저장한다
ORIG_ARGS=("$@")
while [ $# -gt 0 ]; do
  case "$1" in
    # 예전 폐쇄망 옵션. 이제 늘 폐쇄망 방식이라 받기만 하고 무시한다
    --offline) shift ;;
    encrypt-config|decrypt-config|init-db)
      die "$1 은 setup.sh 로 옮겼습니다. 설치 폴더에서 실행하세요: bash setup.sh $1" ;;
    -h|--help)
      # 맨 위 설명 묶음만 보여 준다(아래 .env 틀의 # 줄은 빼고)
      awk 'NR==1{next} /^#/{print substr($0,2); next} {exit}' "$0"; exit 0 ;;
    *) die "알 수 없는 옵션: $1 (--help 참고)";;
  esac
done

# 옵션이 없을 때도 set -u 에서 멈추지 않게(bash 4.3 이하는 빈 배열을 "정의 안 됨"으로 본다)
ensure_root ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}

# ---- 설치 폴더 확인 ------------------------------------------------
# 볼륨 이름이 폴더 이름(annual-leave)에서 나오므로 설치 폴더로 옮겨서 돈다
cd "$SCRIPT_DIR"
PKG_DIR="$(pwd)"
[ -f "$COMPOSE_FILE" ] || die "$PKG_DIR 에 $COMPOSE_FILE 이 없습니다. 설치 묶음(annual-leave-release.tar)을 풀어 나온 annual-leave 폴더의 install.sh 로 실행하세요(개발자 문서 3-5)"
# 설치 폴더·스크립트·compose 등을 다른 계정이 고칠 수 있으면 멈춘다(2026-11-20 점검 M3)
check_install_perms

# ---- Docker 확인 (설치하지 않음) -----------------------------------
command -v docker >/dev/null 2>&1 \
  || die "Docker 가 없습니다. 개발자 문서 3-4 대로 Docker 설치 파일로 먼저 설치한 뒤 다시 실행하세요"
# 꺼져 있으면 켠다(서버를 다시 켜도 자동으로 켜지게)
systemctl enable --now docker >/dev/null 2>&1 || service docker start >/dev/null 2>&1 || true
docker info >/dev/null 2>&1 \
  || die "Docker 가 켜져 있지 않습니다. systemctl enable --now docker 로 켠 뒤 다시 실행하세요(개발자 문서 3-4)"
if ! docker compose version >/dev/null 2>&1; then
  die "Docker 는 있지만 compose 플러그인(docker compose)이 없습니다. docker-compose-plugin 설치 파일을 옮겨 설치한 뒤 다시 실행하세요(개발자 문서 3-4, 3-13-5)"
fi
c_ok "Docker + compose 확인: $(docker --version) / $(docker compose version | head -n1)"
# docker 그룹에는 아무도 넣지 않는다: 그룹 계정은 sudo 없이 컨테이너 안의 /run/secrets/master_key 를 읽을 수 있다.
# 설치·운영은 root 계정으로 한다(2026-11-17 사용자 결정, 개발자 문서 3-1)

# ---- 이미지 넣기 ---------------------------------------------------
# 아래 마스터 키 준비가 DB 볼륨 안을 볼 때 postgres 이미지를 쓰므로 가장 먼저 한다
load_images
require_images
c_ok "이미지 확인: $BACKEND_IMAGE · $WEB_IMAGE · $(pg_image)"

# ---- 예전 설치 확인 ------------------------------------------------
# 다른 폴더에 설치한 예전 연차관리 컨테이너(leave-*)가 남아 있으면 알린다(지우지 않음, 개발자 문서 3-13-6)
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
  # 권한은 644(root 소유): 비밀번호·키는 두지 않으므로(아래) 읽기는 막지 않는다.
  # 비밀번호·키는 이 파일에 두지 않는다(secrets/ 에 ENC). 줄 끝은 LF 로만 쓴다(CR 이 섞이지 않게 걸러 씀, 재점검 E1)
  ( umask 022; tr -d '\r' > .env <<'EOF'
# =====================================================================
#  연차관리 운영 설정(.env) — install.sh 가 처음 한 번 만든 파일
#  - 고친 뒤 설치 폴더(annual-leave)에서: bash setup.sh
#  - 값 줄 끝에 설명(#)을 붙이지 마세요. 설명은 줄 위에만 씁니다
#  - 비밀번호·키는 이 파일이 아니라 secrets/ 폴더에 암호문(ENC)으로 들어갑니다(개발자 문서 3-11)
#  - 이 파일을 git·메신저·공유 폴더에 올리지 마세요
#  - 이미 켜진 뒤 값을 바꾸면 sudo bash setup.sh 로 다시 켭니다(restart 는 새 값을 읽지 않음)
# =====================================================================

# ── 접속 주소 (아래 두 모드 중 하나로 세 줄을 맞춥니다, 개발자 문서 3-7) ──────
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

# ── 자동 로그아웃 ────────────────────────────────────────────────
# 클릭·키보드·스크롤 입력이 이 시간 동안 없으면 로그아웃합니다. 숫자 뒤에 m(분) 또는 h(시간)을 붙입니다(예: 10m, 30m, 1h).
# 단위 없는 숫자(10)는 쓸 수 없습니다(setup.sh 와 앱이 멈춥니다). 줄을 지우거나 비우면 10m.
# 바꾸려면 이 값을 고친 뒤 docker compose -f docker-compose.prod.yml up -d 로 다시 만듭니다
SESSION_TIMEOUT=10m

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
# 계정 생성·비밀번호 재설정·엑셀 내보내기 비밀번호 메일에 필요합니다(개발자 문서 3-7 ④)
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
# 시스템 관리 › 백업 파일을 두는 서버 폴더. 비워 두면(기본) 설치 폴더 안 backups/ 입니다
# (DEPLOY.md 대로 /home/annual-leave 에서 풀었으면 /home/annual-leave/annual-leave/backups). 새 버전 패키지를 풀어도 지워지지 않지만,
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
  echo "    cd $PKG_DIR && bash setup.sh"
  exit 0
fi

write_env_template
c_ok ".env 를 만들었습니다: $PKG_DIR/.env"
c_warn "setup.sh 를 실행하기 전에 .env 의 아래 값을 고치세요(줄마다 설명이 있습니다):"
echo "    - SITE_ADDRESS · APP_ORIGIN · SESSION_COOKIE_SECURE (접속 주소. 모드 A 도메인+HTTPS / 모드 B 서버 IP+HTTP 는 false)"
echo "    - LICENSE_KEY · LICENSE_HOST (발급받은 라이선스)"
echo "    - (메일 사용 시) MAIL_HOST · MAIL_PORT (회사 메일 서버)"
echo "    - (바꿀 때만) SESSION_TIMEOUT — 자동 로그아웃 시간. 기본 10m, 10m·1h 처럼 단위(m·h)를 붙여 적습니다"
echo "    - (바꿀 때만) POSTGRES_DB · POSTGRES_USER — DB 를 처음 만들기 전인 지금만 바꿀 수 있습니다"
echo "    - (다른 디스크에 둘 때만) BACKUP_DIR — 비워 두면 $PKG_DIR/backups. 바꾸면 setup.sh 가 그 폴더를 앱 계정(uid 10001) 소유로 준비합니다"
echo "    - MAIL_USERNAME · MAIL_FROM 은 비워 두세요. setup.sh 가 메일 비밀번호·공휴일 키와 함께 물어 암호문(ENC)으로 넣습니다"
echo
echo "    vi $PKG_DIR/.env    # 편집 후 저장(개발자 문서 3-7)"
echo
c_info "고친 뒤 2단계를 실행하세요(DB 처음 만들기, 설정값 암호화, 컨테이너 켜기):"
echo "    cd $PKG_DIR && bash setup.sh"
