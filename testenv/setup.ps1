# 테스트 환경 준비: 배포용 jar 빌드 → 컨테이너 기동. 자세한 내용은 README.md
# 새 DB 는 서버 첫 설치와 같은 빈 DB 다(admin 첫 로그인부터, 2026-11-24 사용자 요청). 테스트 데이터는 -Seed 를 줄 때만 넣는다.
#   .\testenv\setup.ps1              빌드하고 띄운다(데이터는 그대로)
#   .\testenv\setup.ps1 -SkipBuild   지금 jar 그대로 띄운다
#   .\testenv\setup.ps1 -Reset       DB·백업·메일을 모두 지우고 빈 DB 로 처음부터
#   .\testenv\setup.ps1 -Reset -Seed 위와 같지만 가짜 조직·직원·휴가 테스트 데이터를 넣는다(seed.ps1, 관리 계정 sysop)
#   .\testenv\setup.ps1 -Lan         사내망(휴대폰·다른 PC)에도 연다. -Lan 없이 다시 실행하면 이 PC 전용으로 닫힌다
#                                    IP 를 직접 정하려면 -LanIp 192.168.0.10
param([switch]$SkipBuild, [switch]$Reset, [switch]$Seed, [switch]$Lan, [string]$LanIp)
$here = $PSScriptRoot
$root = Split-Path $here -Parent
$compose = Join-Path $here "docker-compose.yml"

function Fail($msg) { Write-Host "[오류] $msg" -ForegroundColor Red; exit 1 }

# ---- 접속 범위: 기본은 이 PC 만, -Lan 이면 사내망 ----
$appUrl = "http://localhost:8088"
if ($Lan -or $LanIp) {
  if (-not $LanIp) {
    # 기본 경로(인터넷으로 나가는 쪽) 랜카드의 IPv4
    $route = Get-NetRoute -DestinationPrefix "0.0.0.0/0" -ErrorAction SilentlyContinue | Sort-Object RouteMetric | Select-Object -First 1
    if ($route) {
      $LanIp = (Get-NetIPAddress -InterfaceIndex $route.ifIndex -AddressFamily IPv4 -ErrorAction SilentlyContinue | Select-Object -First 1).IPAddress
    }
    if (-not $LanIp) { Fail "이 PC 의 IP 를 찾지 못했습니다. -LanIp 192.168.0.10 처럼 직접 적어 주세요" }
  }
  $appUrl = "http://${LanIp}:8088"
  $env:TESTENV_BIND = "0.0.0.0"
  $env:TESTENV_ORIGIN = $appUrl
} else {
  Remove-Item Env:TESTENV_BIND, Env:TESTENV_ORIGIN -ErrorAction SilentlyContinue
}

if ($Reset) {
  Write-Host "== 테스트 환경을 지웁니다(DB·백업·메일) =="
  docker compose -f $compose down -v
}

# ---- 비밀 값(testenv/secrets, git 제외) ----
$secrets = Join-Path $here "secrets"
New-Item -ItemType Directory -Force $secrets | Out-Null
function WriteSecret($name, $value) {
  $path = Join-Path $secrets $name
  if (-not (Test-Path $path)) { [IO.File]::WriteAllText($path, $value) }
}
$chars = [char[]]"ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
$rng = New-Object Security.Cryptography.RNGCryptoServiceProvider
$bytes = New-Object byte[] 32
$rng.GetBytes($bytes)
WriteSecret "db_password" (-join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] }))
WriteSecret "mail_password" ""
# 마스터 키(16진수 64자리): 개인정보 칸과 ENC 설정값을 모두 연다. 처음 한 번만 만든다: 바꾸면 이 DB 의 이메일·이름 등을
# 풀 수 없다(-Reset 도 지우지 않는다). 예전 이름 data_key 가 있으면 같은 값을 복사만 하고, data_key 는 바꾸거나 지우지 않는다
$masterKey = Join-Path $secrets "master_key"
$dataKey = Join-Path $secrets "data_key"
if (-not (Test-Path $masterKey)) {
  if (Test-Path $dataKey) {
    Copy-Item $dataKey $masterKey
    Write-Host "testenv/secrets/data_key 와 같은 값으로 master_key 를 만들었습니다(data_key 는 그대로)"
  } else {
    $keyBytes = New-Object byte[] 32
    $rng.GetBytes($keyBytes)
    WriteSecret "master_key" (-join ($keyBytes | ForEach-Object { $_.ToString("x2") }))
  }
}
# 공휴일 API 키: 개발용 backend/application-secret.yml 에 있으면 같은 키를 쓴다(없으면 공휴일 동기화만 안 됨)
$holidayKey = ""
$devSecret = Join-Path $root "backend\application-secret.yml"
if (Test-Path $devSecret) {
  $m = Select-String -Path $devSecret -Pattern '^\s*service-key:\s*"?([^"\s#]+)"?' | Select-Object -First 1
  if ($m) { $holidayKey = $m.Matches[0].Groups[1].Value }
}
WriteSecret "holiday_api_key" $holidayKey

# ---- 배포용 jar(프론트엔드 포함) ----
$jar = Join-Path $here "build\app.jar"
if (-not $SkipBuild -or -not (Test-Path $jar)) {
  Write-Host "== 배포용 jar 빌드(gradlew :backend:bootJar, 프론트엔드 빌드 포함) =="
  & (Join-Path $root "gradlew.bat") -p $root :backend:bootJar -q
  if ($LASTEXITCODE -ne 0) { Fail "jar 빌드 실패" }
  $built = Get-ChildItem (Join-Path $root "backend\build\libs") -Filter "backend-*.jar" |
    Where-Object { $_.Name -notlike "*-plain.jar" -and $_.Name -notlike "*-obf.jar" } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $built) { Fail "backend\build\libs 에 jar 가 없습니다" }
  New-Item -ItemType Directory -Force (Join-Path $here "build") | Out-Null
  Copy-Item $built.FullName $jar -Force
}

# ---- 이미지 빌드 ----
Write-Host "== 이미지 빌드(처음에는 몇 분 걸림) =="
docker compose -f $compose build
if ($LASTEXITCODE -ne 0) { Fail "docker compose build 실패" }

# ---- 운영처럼 설정값을 ENC(…) 로(2026-11-12) ----
# 운영 install.sh 와 같은 도구(jar 안 ConfigCipherTool)를 백엔드 이미지로 돌린다. 평문은 표준 입력으로만 넘긴다.
# 결과는 testenv/secrets/enc/ (git 제외). postgres 는 평문 db_password 로 처음 한 번 DB 를 만들고, 백엔드만 ENC 를 읽는다
$encDir = Join-Path $secrets "enc"
New-Item -ItemType Directory -Force $encDir | Out-Null
$OutputEncoding = New-Object Text.UTF8Encoding $false
function Encrypt($plain) {
  $enc = $plain | docker run --rm -i --network none --entrypoint java `
    -v "${masterKey}:/run/keys/master_key:ro" annual-leave-test-backend `
    "-Dloader.main=com.company.leave.common.crypto.ConfigCipherTool" -cp /app/app.jar `
    org.springframework.boot.loader.launch.PropertiesLauncher encrypt --key-file /run/keys/master_key
  if ($LASTEXITCODE -ne 0 -or -not "$enc".StartsWith("ENC(")) { Fail "설정값 암호화 실패(testenv/secrets/master_key 확인)" }
  return "$enc".Trim()
}
$configEnv = @(
  "DB_NAME=$(Encrypt 'annual_leave')",
  "DB_USERNAME=$(Encrypt 'leave')",
  "MAIL_FROM=$(Encrypt 'no-reply@annual-leave.test')"
)
[IO.File]::WriteAllText((Join-Path $encDir "config.env"), ($configEnv -join "`n") + "`n")
[IO.File]::WriteAllText((Join-Path $encDir "db_password"), (Encrypt ([IO.File]::ReadAllText((Join-Path $secrets "db_password")))))
$holidayPlain = [IO.File]::ReadAllText((Join-Path $secrets "holiday_api_key"))
$holidayEnc = ""
if ($holidayPlain) { $holidayEnc = Encrypt $holidayPlain }
[IO.File]::WriteAllText((Join-Path $encDir "holiday_api_key"), $holidayEnc)

# ---- 기동 ----
Write-Host "== 컨테이너 기동 =="
docker compose -f $compose up -d
if ($LASTEXITCODE -ne 0) { Fail "docker compose up 실패" }

Write-Host "== 서버가 뜨기를 기다립니다 =="
$ready = $false
for ($i = 0; $i -lt 90; $i++) {
  $code = curl.exe -s -o NUL -w "%{http_code}" http://localhost:8088/api/auth/csrf
  if ($code -eq "200") { $ready = $true; break }
  Start-Sleep -Seconds 2
}
if (-not $ready) { Fail "3분 안에 서버가 뜨지 않았습니다. 로그: docker compose -f testenv\docker-compose.yml logs backend" }

# ---- 테스트 데이터(-Seed 이고 admin 말고 아무도 없을 때만) ----
$count = docker compose -f $compose exec -T postgres psql -U leave -d annual_leave -Atc "SELECT count(*) FROM employees"
$initialLogin = docker compose -f $compose exec -T postgres psql -U leave -d annual_leave -Atc "SELECT count(*) FROM employees WHERE system_account AND password_change_required"
$seeded = $false
if ($Seed -and [int]$count -le 1 -and [int]$initialLogin -eq 1) {
  Write-Host "== 테스트 데이터 넣기(-Seed) =="
  & (Join-Path $here "seed.ps1")
  if ($LASTEXITCODE -ne 0) { Fail "테스트 데이터 일부가 들어가지 않았습니다(위 [FAIL] 참고)" }
  $seeded = $true
}

Write-Host ""
Write-Host "준비 완료"
Write-Host "  앱        $appUrl"
if ($Lan -or $LanIp) {
  Write-Host "  ※ 사내망에 열려 있습니다(테스트 계정 비밀번호가 모두 같음). 끝나면 -Lan 없이 다시 실행해 닫으세요." -ForegroundColor Yellow
  # 빈 DB(첫 로그인 전)의 처음 관리 계정 아이디·비밀번호는 문서에 적혀 있어, 먼저 로그인한 사람이 바꾸면 시스템 관리자를 가져간다
  if (-not $seeded -and [int]$initialLogin -eq 1) {
    Write-Host "  ※ 아직 첫 로그인 전입니다. 사내망의 다른 사람이 먼저 첫 로그인을 하면 관리 계정을 가져갈 수 있습니다." -ForegroundColor Red
    Write-Host "     -Lan 없이 다시 실행해 이 PC 에서 첫 로그인(아이디·비밀번호 바꾸기)을 마친 뒤 -Lan 으로 여세요." -ForegroundColor Red
  }
}
Write-Host "  받은 메일 http://localhost:8025"
if ($Seed -and -not $seeded) {
  # 데이터가 있거나 첫 로그인을 마친 DB 에는 넣지 않는다(지금 데이터를 지키려고)
  Write-Host "  -Seed     이 DB 는 빈 DB 가 아니라 테스트 데이터를 넣지 않았습니다(-Seed 는 -Reset 과 함께 쓰세요)" -ForegroundColor Yellow
}
if ($seeded) {
  Write-Host "  계정      로그인 전에 testenv\README.md 를 먼저 읽으세요(테스트 계정·비밀번호, 관리 계정은 sysop)" -ForegroundColor Yellow
} elseif ([int]$initialLogin -eq 1) {
  Write-Host "  계정      빈 DB 입니다: 처음 관리 계정(admin)으로 로그인해 아이디·비밀번호부터 바꿉니다(처음 비밀번호는 README.md · DEPLOY.md 10장)" -ForegroundColor Yellow
} else {
  Write-Host "  계정      지금 DB 의 계정 그대로입니다(-Reset 하지 않으면 데이터는 바뀌지 않음)" -ForegroundColor Yellow
}
