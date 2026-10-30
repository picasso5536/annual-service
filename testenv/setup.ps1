# 테스트 환경 준비: 배포용 jar 빌드 → 컨테이너 기동 → (처음이면) 테스트 데이터. 자세한 내용은 README.md
#   .\testenv\setup.ps1              빌드하고 띄운다(데이터는 그대로)
#   .\testenv\setup.ps1 -SkipBuild   지금 jar 그대로 띄운다
#   .\testenv\setup.ps1 -Reset       DB·백업·메일을 모두 지우고 처음부터(테스트 데이터 다시 넣음)
#   .\testenv\setup.ps1 -Lan         사내망(휴대폰·다른 PC)에도 연다. -Lan 없이 다시 실행하면 이 PC 전용으로 닫힌다
#                                    IP 를 직접 정하려면 -LanIp 192.168.0.10
param([switch]$SkipBuild, [switch]$Reset, [switch]$Lan, [string]$LanIp)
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
# 개인정보 암호화 키(16진수 64자리). 처음 한 번만 만든다: 바꾸면 이 DB 의 이메일·이름 등을 풀 수 없다(-Reset 도 지우지 않는다)
$keyBytes = New-Object byte[] 32
$rng.GetBytes($keyBytes)
WriteSecret "data_key" (-join ($keyBytes | ForEach-Object { $_.ToString("x2") }))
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

# ---- 기동 ----
Write-Host "== 컨테이너 기동(처음에는 이미지 빌드로 몇 분 걸림) =="
docker compose -f $compose up -d --build
if ($LASTEXITCODE -ne 0) { Fail "docker compose up 실패" }

Write-Host "== 서버가 뜨기를 기다립니다 =="
$ready = $false
for ($i = 0; $i -lt 90; $i++) {
  $code = curl.exe -s -o NUL -w "%{http_code}" http://localhost:8088/api/auth/csrf
  if ($code -eq "200") { $ready = $true; break }
  Start-Sleep -Seconds 2
}
if (-not $ready) { Fail "3분 안에 서버가 뜨지 않았습니다. 로그: docker compose -f testenv\docker-compose.yml logs backend" }

# ---- 테스트 데이터(admin 말고 아무도 없을 때만) ----
$count = docker compose -f $compose exec -T postgres psql -U leave -d annual_leave -Atc "SELECT count(*) FROM employees"
if ([int]$count -le 1) {
  Write-Host "== 테스트 데이터 넣기 =="
  & (Join-Path $here "seed.ps1")
  if ($LASTEXITCODE -ne 0) { Fail "테스트 데이터 일부가 들어가지 않았습니다(위 [FAIL] 참고)" }
}

Write-Host ""
Write-Host "준비 완료"
Write-Host "  앱        $appUrl"
if ($Lan -or $LanIp) {
  Write-Host "  ※ 사내망에 열려 있습니다(테스트 계정 비밀번호가 모두 같음). 끝나면 -Lan 없이 다시 실행해 닫으세요." -ForegroundColor Yellow
}
Write-Host "  받은 메일 http://localhost:8025"
Write-Host "  계정      testenv\README.md 참고"
