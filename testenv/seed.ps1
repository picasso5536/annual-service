# 테스트 환경 전용: 가짜 조직·직원·휴가 신청을 API 로 넣는다(앱이 직접 계산하므로 연차가 실제와 같게 맞는다).
# 비밀번호만 DB 에 직접 넣는다(모든 테스트 계정 공통, README 참고). setup.ps1 이 처음 한 번 부른다.
param()
$here = $PSScriptRoot
$compose = Join-Path $here "docker-compose.yml"
$base = "http://localhost:8088/api"
$baseUri = [Uri]$base
$ok = 0; $fail = 0

function Step($name, $cond, $extra = "") {
  if ($cond) { $script:ok++; Write-Host "  [OK]   $name $extra" }
  else { $script:fail++; Write-Host "  [FAIL] $name $extra" -ForegroundColor Red }
}
function Sql($sql) {
  return docker compose -f $compose exec -T postgres psql -U leave -d annual_leave -Atc $sql
}
function XsrfToken($sess) {
  $c = $sess.Cookies.GetCookies($baseUri) | Where-Object { $_.Name -eq "XSRF-TOKEN" } | Select-Object -First 1
  if ($c) { return $c.Value }
  return $null
}
function Send($p) {
  return Invoke-WebRequest @p
}
function NewSession() {
  $s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
  try { Send @{ Uri = "$base/auth/csrf"; WebSession = $s; UseBasicParsing = $true } | Out-Null } catch {}
  return $s
}
function Req($method, $path, $sess, $body = $null) {
  try {
    $h = @{}
    if ($method -ne "GET") { $tok = XsrfToken $sess; if ($tok) { $h["X-XSRF-TOKEN"] = $tok } }
    $p = @{ Method = $method; Uri = "$base$path"; Headers = $h; WebSession = $sess; UseBasicParsing = $true }
    if ($body -ne $null) {
      $p.ContentType = "application/json; charset=utf-8"
      $p.Body = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Depth 5))
    }
    $r = Send $p
    $text = [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray())
    return @{ ok = $true; status = [int]$r.StatusCode; data = ($text | ConvertFrom-Json).data }
  } catch {
    $resp = $_.Exception.Response; $code = 0; $msg = $_.Exception.Message
    if ($resp) {
      $code = [int]$resp.StatusCode
      try { $sr = New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8); $msg = ($sr.ReadToEnd() | ConvertFrom-Json).error.message } catch {}
    }
    return @{ ok = $false; status = $code; data = $null; error = $msg }
  }
}
function Login($loginId, $password = $TestPassword) {
  $s = NewSession
  $r = Req POST "/auth/login" $s @{ email = $loginId; password = $password }
  if (-not $r.ok) { Write-Host "  [FAIL] 로그인 $loginId ($($r.status) $($r.error))" -ForegroundColor Red; return $null }
  try { Send @{ Uri = "$base/auth/csrf"; WebSession = $s; UseBasicParsing = $true } | Out-Null } catch {}
  return $s
}

# 테스트 계정 공통 비밀번호 qwer1234 의 BCrypt 해시(2026-10-22 사용자 요청).
# 새 비밀번호 규칙(2종류면 10자 이상)에는 맞지 않지만, DB 에 직접 넣는 값이라 로그인은 된다
$TestPassword = "qwer1234"
$TestHash = '$2a$10$QEKgCyX0DtaISNPCePtV8epv0lo68xTAxKV1NPB4R7l8.5mHVeX/u'

# 처음 관리 계정(V1 이 만듦: admin / admin1234!)은 첫 로그인 때 아이디·비밀번호를 함께 바꿔야 다른 API 를 쓸 수 있다(2026-11-12).
# 테스트 환경은 아래 아이디로 바꾼다(README 계정 표). admin 이 들어간 아이디는 거절되므로(2026-11-23) sysadmin 이 아니라 sysop 이다. 새 비밀번호는 규칙을 지켜야 해서 잠깐 $AdminTempPassword 로 바꾼 뒤
# 다른 테스트 계정처럼 DB 에서 qwer1234 로 맞춘다
$AdminLoginId = "sysop"
$AdminInitialPassword = "admin1234!"
$AdminTempPassword = "Testenv-1234!"

Write-Host "===== 1. 관리자 ====="
$first = Login "admin" $AdminInitialPassword
if ($first -eq $null) { exit 1 }
Step "admin 처음 로그인" $true
$r = Req POST "/auth/initial-account" $first @{ currentPassword = $AdminInitialPassword; newLoginId = $AdminLoginId; newPassword = $AdminTempPassword }
Step "처음 관리 계정 아이디 admin → $AdminLoginId" $r.ok $r.error
if (-not $r.ok) { exit 1 }
Sql "UPDATE employees SET password_hash='$TestHash', password_change_required=false WHERE system_account = true" | Out-Null
$admin = Login $AdminLoginId
if ($admin -eq $null) { exit 1 }
Step "$AdminLoginId 로그인" $true

Write-Host "===== 2. 부서 ====="
$rootId = (Req GET "/departments" $admin).data[0].id
function NewDept($name, $parentId) {
  $r = Req POST "/departments" $admin @{ name = $name; parentId = $parentId }
  Step "부서 $name" $r.ok $r.error
  return $r.data.id
}
$dMgmt = NewDept "경영지원팀" $rootId
$dDev = NewDept "개발팀" $rootId
$dPlatform = NewDept "플랫폼파트" $dDev
$dService = NewDept "서비스파트" $dDev
$dDesign = NewDept "디자인팀" $rootId
$dSales = NewDept "영업팀" $rootId

Write-Host "===== 3. 직원(계정 생성 메일은 mailpit 으로) ====="
$newHire = (Get-Date).Date.AddMonths(-3).ToString("yyyy-MM-dd", [Globalization.CultureInfo]::InvariantCulture)
$people = @(
  @{ email = "hr@example.com";             name = "김인사";   dept = $dMgmt;     position = "인사팀장";   hire = "2019-03-04"; role = "HR_ADMIN" },
  @{ email = "finance.staff@example.com";  name = "박재무";   dept = $dMgmt;     position = "재무 담당";  hire = "2023-06-12"; role = "EMPLOYEE" },
  @{ email = "dev.lead@example.com";       name = "이개발";   dept = $dDev;      position = "개발팀장";   hire = "2016-01-04"; role = "TEAM_LEAD" },
  @{ email = "platform.lead@example.com";  name = "최플랫폼"; dept = $dPlatform; position = "파트장";     hire = "2021-07-05"; role = "TEAM_LEAD" },
  @{ email = "platform.staff@example.com"; name = "정백엔드"; dept = $dPlatform; position = "엔지니어";   hire = "2024-05-13"; role = "EMPLOYEE" },
  @{ email = "platform.new@example.com";   name = "한신입";   dept = $dPlatform; position = "엔지니어";   hire = $newHire;     role = "EMPLOYEE" },
  @{ email = "service.lead@example.com";   name = "강서비스"; dept = $dService;  position = "파트장";     hire = "2022-02-14"; role = "TEAM_LEAD" },
  @{ email = "service.staff@example.com";  name = "윤프론트"; dept = $dService;  position = "엔지니어";   hire = "2025-01-06"; role = "EMPLOYEE" },
  @{ email = "design.lead@example.com";    name = "오디자인"; dept = $dDesign;   position = "디자인팀장"; hire = "2020-09-01"; role = "TEAM_LEAD" },
  @{ email = "design.staff@example.com";   name = "문디자인"; dept = $dDesign;   position = "디자이너";   hire = "2024-10-07"; role = "EMPLOYEE" },
  @{ email = "sales.lead@example.com";     name = "송영업";   dept = $dSales;    position = "영업팀장";   hire = "2022-11-21"; role = "TEAM_LEAD" },
  @{ email = "sales.staff@example.com";    name = "배영업";   dept = $dSales;    position = "영업 매니저"; hire = "2025-08-04"; role = "EMPLOYEE" }
)
# 직급 목록(V32): 시스템 관리 › 직급에 먼저 만들고 id 로 부여한다
$positionIds = @{}
foreach ($name in @($people | ForEach-Object { $_.position } | Select-Object -Unique)) {
  $r = Req POST "/positions" $admin @{ name = $name }
  Step "직급 $name" $r.ok $r.error
  $positionIds[$name] = $r.data.id
}
foreach ($p in $people) {
  # 권한은 목록(V20 매핑 테이블): 사원은 빈 목록, 팀장은 소속 부서를 맡는다. 김인사는 예전처럼 경영지원팀 팀장도 겸한다
  $roles = @(switch ($p.role) { "EMPLOYEE" { } "HR_ADMIN" { "HR_ADMIN"; "TEAM_LEAD" } default { $p.role } })
  $r = Req POST "/employees" $admin @{ email = $p.email; name = $p.name; departmentIds = @($p.dept); positionId = $positionIds[$p.position]; hireDate = $p.hire; roles = $roles }
  Step "직원 $($p.name) ($($p.role))" $r.ok $r.error
}
# 테스트 계정은 메일의 임시 비밀번호 대신 공통 비밀번호로(변경 강제 없음)
Sql "UPDATE employees SET password_hash='$TestHash', password_change_required=false WHERE system_account = false" | Out-Null

Write-Host "===== 4. 휴가 신청(결재함·캘린더용) ====="
# 오늘 + 7일 뒤부터 주말·공휴일을 뺀 근무일
$holidays = @(Sql "SELECT holiday_date FROM holidays" | Where-Object { $_ -match '^\d{4}-\d{2}-\d{2}$' })
$workdays = @()
$d = (Get-Date).Date.AddDays(7)
while ($workdays.Count -lt 10) {
  $ds = $d.ToString("yyyy-MM-dd", [Globalization.CultureInfo]::InvariantCulture)
  if ($d.DayOfWeek -ne [DayOfWeek]::Saturday -and $d.DayOfWeek -ne [DayOfWeek]::Sunday -and $holidays -notcontains $ds) { $workdays += $ds }
  $d = $d.AddDays(1)
}
$types = (Req GET "/leave-types" $admin).data
$annual = ($types | Where-Object { $_.code -eq "ANNUAL" }).id
$halfAm = ($types | Where-Object { $_.code -eq "HALF_AM" }).id

function Apply($who, $typeId, $start, $end, $reason) {
  $s = Login $who
  if ($s -eq $null) { return $null }
  $r = Req POST "/leave-requests" $s @{ leaveTypeId = $typeId; startDate = $start; endDate = $end; reason = $reason }
  Step "신청 $who $start~$end" $r.ok $r.error
  return $r.data
}
function Approve($who, $req) {
  if ($req -eq $null) { return }
  $s = Login $who
  if ($s -eq $null) { return }
  $r = Req POST "/leave-requests/$($req.id)/approve" $s
  Step "승인 $who → #$($req.id)" $r.ok $r.error
}

# 대기 중(팀장 결재함에 보임)
Apply "platform.staff@example.com" $annual $workdays[0] $workdays[0] "개인 일정" | Out-Null
Apply "finance.staff@example.com" $annual $workdays[2] $workdays[3] "가족 행사" | Out-Null
if ($halfAm) { Apply "design.staff@example.com" $halfAm $workdays[4] $workdays[4] "병원 방문" | Out-Null }
# 승인됨(캘린더·대시보드에 보임)
$r1 = Apply "service.staff@example.com" $annual $workdays[1] $workdays[2] "여행"
Approve "service.lead@example.com" $r1
# 승인 뒤 취소 요청(결재함에 취소 승인 대기)
$r2 = Apply "sales.staff@example.com" $annual $workdays[5] $workdays[5] "개인 휴식"
Approve "sales.lead@example.com" $r2
if ($r2) {
  $s = Login "sales.staff@example.com"
  $c = Req POST "/leave-requests/$($r2.id)/cancel" $s @{ reason = "일정 변경" }
  Step "취소 요청 sales.staff → #$($r2.id)" $c.ok $c.error
}

Write-Host ""
Write-Host "테스트 데이터: 성공 $ok, 실패 $fail"
if ($fail -gt 0) { exit 1 }
