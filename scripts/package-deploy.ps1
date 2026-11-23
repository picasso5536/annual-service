# =====================================================================
# 설치 묶음(annual-leave-release.tar) 만들기 — 작업 PC(Windows, 인터넷 됨)에서 실행 (개발자 문서 3-2 ②)
#   서버는 폐쇄망이라 이미지를 이 PC 에서 모두 만들어 파일 하나로 옮긴다.
#   묶음을 풀면 annual-leave/ 폴더 하나:
#     images.tar(백엔드·웹·postgres 이미지), docker-compose.prod.yml, install.sh, setup.sh, install-common.sh
#   소스·jar·Dockerfile·Caddyfile·DEPLOY.md 는 넣지 않는다(jar 는 백엔드 이미지 안, Caddyfile 은 웹 이미지 안).
#   묶음 안 권한은 폴더 755·파일 644, 주인 root(0:0)로 적고, 다른 권한이 섞이면 만들지 않는다(2026-11-20 점검 M3, Write-ReleaseTar).
#   사내 전용 배포라 난독화는 하지 않는다(2026-10-20 결정).
#
# 준비: Docker Desktop 켜기, 프론트 패키지 받기(cd frontend; npm ci; cd ..)
# 사용 (저장소 맨 위 폴더에서):
#   .\scripts\package-deploy.ps1                         # → 바탕화면\annual-leave-release.tar
#   .\scripts\package-deploy.ps1 -Out D:\release\annual-leave-release.tar
# 어느 단계에서든 실패하면 그 자리에서 멈추고 묶음 파일을 남기지 않는다.
# =====================================================================
param(
  [string]$Out = "$env:USERPROFILE\Desktop\annual-leave-release.tar"
)
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path "$PSScriptRoot\..").Path
# 이미지 이름: docker-compose.prod.yml 의 backend·web image 줄, install-common.sh 의 BACKEND_IMAGE·WEB_IMAGE 와 같게
$BackendImage = 'annual-leave-backend:latest'
$WebImage = 'annual-leave-web:latest'
$Out = [System.IO.Path]::GetFullPath($Out)
# Windows 기본 tar(bsdtar). 묶기는 Write-ReleaseTar 가 직접 하고, 이것은 만든 묶음을 다시 읽어 검사할 때 쓴다.
# PATH 에 Git 의 GNU tar 가 앞서 있으면 C:\… 경로를 원격 주소로 읽으므로 경로를 정해 쓴다
$tarExe = Join-Path $env:SystemRoot 'System32\tar.exe'
if (-not (Test-Path -LiteralPath $tarExe)) { $tarExe = 'tar' }

function Write-Step([string]$Text) { Write-Host ''; Write-Host "==> $Text" -ForegroundColor Cyan }

# 외부 프로그램 실행. PS 5.1 의 ErrorActionPreference=Stop 은 종료 코드를 보지 않으므로 직접 본다.
# docker·gradle 은 진행 상황을 stderr 로 쓰므로 실행하는 동안만 Continue 로 둔다(stderr 를 오류로 바꾸지 않게)
function Invoke-Native([string]$What, [scriptblock]$Command) {
  $global:LASTEXITCODE = 0
  $prev = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  try { & $Command | Out-Host } finally { $ErrorActionPreference = $prev }
  if ($LASTEXITCODE -ne 0) { throw "$What 에 실패했습니다(종료 코드 $LASTEXITCODE). 위 출력을 확인하세요." }
}
# 외부 프로그램의 출력(stdout)을 받는다. stderr 는 버린다
function Get-NativeOutput([string]$What, [scriptblock]$Command) {
  $global:LASTEXITCODE = 0
  $prev = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  try { $result = & $Command 2>$null } finally { $ErrorActionPreference = $prev }
  if ($LASTEXITCODE -ne 0) { throw "$What 에 실패했습니다(종료 코드 $LASTEXITCODE)." }
  return $result
}

# ---- 설치 묶음(tar) 쓰기 (2026-11-20 점검 M3) ----------------------
# Windows 파일에는 유닉스 권한이 없어 tar.exe 로 그냥 묶으면 폴더 777·파일 666 으로 적히고, 서버에서 root 가 풀면 그대로 남아
# 다른 계정이 root 가 실행할 스크립트·compose·이미지를 고칠 수 있다. tar.exe(bsdtar 3.5)는 권한을 정하는 옵션이 없고,
# 권한을 적은 목록(mtree)으로 묶는 방법은 2GB 가 넘는 파일(images.tar)에서 끝없이 써 디스크를 채운다(2026-11-20 확인).
# 그래서 ustar 형식을 직접 쓴다: 폴더 0755·파일 0644, 주인 root(0:0). 다 쓴 뒤 tar.exe 로 다시 읽어 검사한다(6단계).
# 스크립트는 서버에서 bash install.sh 로 실행하므로 실행 권한은 없어도 된다
function Set-TarField([byte[]]$Header, [int]$Offset, [string]$Text) {
  $bytes = [System.Text.Encoding]::ASCII.GetBytes($Text)
  [Array]::Copy($bytes, 0, $Header, $Offset, $bytes.Length)
}
function Write-TarHeader([System.IO.Stream]$Stream, [string]$Name, [string]$Mode, [long]$Size, [string]$Type, [long]$MTime) {
  # ustar 이름 칸은 100바이트. 묶음 이름은 짧은 영문이라 prefix 칸은 쓰지 않는다. 크기 칸(8진수 11자리)은 8GB 미만까지
  if ($Name.Length -gt 99) { throw "묶음에 넣을 이름이 너무 깁니다: $Name" }
  if ($Size -ge 8GB) { throw "8GB 이상인 파일은 묶을 수 없습니다: $Name" }
  $h = New-Object byte[] 512
  Set-TarField $h 0 $Name
  Set-TarField $h 100 ($Mode.PadLeft(7, '0') + "`0")
  Set-TarField $h 108 "0000000`0"
  Set-TarField $h 116 "0000000`0"
  Set-TarField $h 124 ([Convert]::ToString($Size, 8).PadLeft(11, '0') + "`0")
  Set-TarField $h 136 ([Convert]::ToString($MTime, 8).PadLeft(11, '0') + "`0")
  Set-TarField $h 148 '        '
  Set-TarField $h 156 $Type
  Set-TarField $h 257 "ustar`0"
  Set-TarField $h 263 '00'
  Set-TarField $h 265 'root'
  Set-TarField $h 297 'root'
  Set-TarField $h 329 "0000000`0"
  Set-TarField $h 337 "0000000`0"
  # 확인 값: 확인 칸을 공백으로 둔 채 머리 512바이트를 모두 더한 값(8진수 6자리 + NUL + 공백)
  $sum = 0
  foreach ($b in $h) { $sum += $b }
  Set-TarField $h 148 ([Convert]::ToString($sum, 8).PadLeft(6, '0') + "`0 ")
  $Stream.Write($h, 0, 512)
}
# $Base 폴더(annual-leave)와 그 안의 모든 것을 $OutFile 로 묶는다. 묶은 항목(이름 → 크기, 폴더는 -1)을 돌려준다
function Write-ReleaseTar([string]$Base, [string]$OutFile) {
  $baseItem = Get-Item -LiteralPath $Base
  $baseFull = $baseItem.FullName.TrimEnd('\')
  $top = $baseItem.Name
  $mtime = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
  $items = @($baseItem) + @(Get-ChildItem -LiteralPath $baseFull -Recurse -Force | Sort-Object FullName)
  $written = [ordered]@{}
  $out = [System.IO.File]::Open($OutFile, [System.IO.FileMode]::CreateNew)
  try {
    foreach ($item in $items) {
      if (-not $item.FullName.StartsWith($baseFull, [System.StringComparison]::OrdinalIgnoreCase)) { throw "묶음 폴더 밖의 항목입니다: $($item.FullName)" }
      $rel = $top + $item.FullName.Substring($baseFull.Length).Replace('\', '/')
      if ($rel -notmatch '^[A-Za-z0-9._/-]+$') { throw "묶음에 넣을 수 없는 이름입니다(영문·숫자·._- 만): $rel" }
      if ($item.PSIsContainer) {
        Write-TarHeader $out "$rel/" '755' 0 '5' $mtime
        $written["$rel/"] = -1
      } else {
        $len = $item.Length
        Write-TarHeader $out $rel '644' $len '0' $mtime
        $in = [System.IO.File]::OpenRead($item.FullName)
        try { $in.CopyTo($out, 1MB) } finally { $in.Dispose() }
        $pad = (512 - ($len % 512)) % 512
        if ($pad -gt 0) { $out.Write((New-Object byte[] $pad), 0, $pad) }
        $written[$rel] = $len
      }
    }
    # 끝 표시: 빈 블록 두 개, 전체 길이는 10240바이트 단위로(tar 의 기본 묶음 단위)
    $out.Write((New-Object byte[] 1024), 0, 1024)
    $rest = (10240 - ($out.Length % 10240)) % 10240
    if ($rest -gt 0) { $out.Write((New-Object byte[] $rest), 0, $rest) }
  } finally { $out.Dispose() }
  return $written
}

$stageParent = $null
$pushed = $false
$done = $false
try {
  Push-Location -LiteralPath $root
  $pushed = $true

  $outDir = Split-Path -Parent $Out
  if (-not (Test-Path -LiteralPath $outDir -PathType Container)) { throw "결과를 둘 폴더가 없습니다: $outDir" }
  # 이전 묶음은 먼저 지운다(이번에 실패했을 때 예전 파일을 새것으로 알고 옮기지 않게)
  if (Test-Path -LiteralPath $Out) {
    Remove-Item -LiteralPath $Out -Force
    Write-Host "이전 묶음을 지웠습니다: $Out"
  }

  # ---- 1. Docker 확인 ------------------------------------------------
  Write-Step '1/6 Docker 확인(서버와 같은 linux/amd64 인지)'
  if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'docker 명령이 없습니다. Docker Desktop 을 설치하고 켠 뒤 다시 실행하세요.'
  }
  $platform = $null
  try {
    $platform = Get-NativeOutput 'docker version' { docker version --format '{{.Server.Os}}/{{.Server.Arch}}' } | Select-Object -Last 1
  } catch { $platform = $null }
  if (-not $platform) {
    throw 'Docker 에 연결하지 못했습니다. Docker Desktop 이 꺼져 있으면 켜고, 다 켜진 뒤 다시 실행하세요.'
  }
  $platform = "$platform".Trim()
  if ($platform -ne 'linux/amd64') {
    throw "PC 의 Docker 가 linux/amd64 가 아닙니다(지금 $platform). 서버(x86_64)에서 도는 이미지를 만들 수 없습니다. Docker Desktop 이 Linux 컨테이너 모드인지, PC 가 x64 인지 확인하세요."
  }
  Write-Host "Docker: $platform (OK)"

  # ---- 2. 프론트 패키지 확인 -----------------------------------------
  Write-Step '2/6 프론트 패키지 확인'
  if (-not (Test-Path -LiteralPath (Join-Path $root 'frontend\node_modules') -PathType Container)) {
    throw 'frontend\node_modules 가 없습니다. 먼저 프론트 패키지를 받으세요: cd frontend; npm ci; cd ..'
  }
  Write-Host 'frontend\node_modules 있음 (OK)'

  # ---- 3. jar 만들기 -------------------------------------------------
  Write-Step '3/6 jar 만들기(화면 포함, .\gradlew.bat :backend:bootJar)'
  Invoke-Native 'jar 만들기(.\gradlew.bat :backend:bootJar)' { & (Join-Path $root 'gradlew.bat') ':backend:bootJar' }
  $jar = Get-ChildItem -LiteralPath (Join-Path $root 'backend\build\libs') -Filter 'backend-*.jar' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notlike '*-plain.jar' -and $_.Name -ne 'backend-obf.jar' } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if (-not $jar) { throw 'backend\build\libs 에 backend-*.jar 가 없습니다. 위 빌드 출력을 확인하세요.' }
  Copy-Item -LiteralPath $jar.FullName -Destination (Join-Path $root 'backend\app.jar') -Force
  Write-Host "backend\app.jar <- $($jar.Name)"

  # ---- 4. 이미지 만들기·받기 -----------------------------------------
  Write-Step '4/6 이미지 만들기(백엔드·웹)와 DB 이미지 받기'
  # postgres 이미지는 docker-compose.prod.yml 의 image 줄을 그대로 쓴다(서버의 install-common.sh pg_image 와 같은 값)
  $composeText = [System.IO.File]::ReadAllText((Join-Path $root 'docker-compose.prod.yml'))
  $m = [regex]::Match($composeText, '(?m)^\s*image:\s*(postgres:\S+)\s*$')
  if (-not $m.Success) { throw 'docker-compose.prod.yml 에서 postgres 이미지 줄(image: postgres:…)을 찾지 못했습니다.' }
  $PgImage = $m.Groups[1].Value
  Invoke-Native "백엔드 이미지 만들기($BackendImage)" { docker build --pull -t $BackendImage backend }
  Invoke-Native "웹 이미지 만들기($WebImage)" { docker build --pull -t $WebImage frontend }
  Invoke-Native "DB 이미지 받기($PgImage)" { docker pull $PgImage }

  # ---- 5. 묶음 폴더 준비 ---------------------------------------------
  Write-Step '5/6 묶음 폴더 준비(images.tar, compose, 설치 스크립트)'
  $stageParent = Join-Path $env:TEMP ('aldeploy_' + [System.IO.Path]::GetRandomFileName())
  $stage = Join-Path $stageParent 'annual-leave'
  New-Item -ItemType Directory -Force -Path $stage | Out-Null
  $imagesTar = Join-Path $stage 'images.tar'
  Invoke-Native '이미지 저장(docker save)' { docker save -o $imagesTar $BackendImage $WebImage $PgImage }
  if (-not (Test-Path -LiteralPath $imagesTar) -or (Get-Item -LiteralPath $imagesTar).Length -eq 0) {
    throw 'images.tar 가 만들어지지 않았거나 비어 있습니다.'
  }
  # compose 와 리눅스 설치 스크립트는 LF 로 넣는다. install.sh(1단계: 이미지 넣기·마스터 키·.env 만들기) → setup.sh(2단계: DB·ENC·켜기·업데이트),
  # install-common.sh 는 둘이 함께 쓰는 함수. .env 는 install.sh 가 서버에서 만들므로 .env 예시 파일은 넣지 않는다
  foreach ($name in @('docker-compose.prod.yml', 'install.sh', 'setup.sh', 'install-common.sh')) {
    $src = Join-Path $root $name
    if (-not (Test-Path -LiteralPath $src)) { throw "$name 이 없습니다. docker-compose.prod.yml 과 설치 스크립트 세 개(install.sh, setup.sh, install-common.sh)가 모두 있어야 합니다." }
    $text = [System.IO.File]::ReadAllText($src) -replace "`r`n", "`n"
    [System.IO.File]::WriteAllText((Join-Path $stage $name), $text)
  }
  # 묶음에 들어가는 .sh 가 모두 LF 인지 확인(CR 이 남으면 리눅스 bash 가 멈추거나 .env 값에 CR 이 붙는다, 재점검 E1)
  Get-ChildItem -LiteralPath $stage -Recurse -Filter *.sh | ForEach-Object {
    if ([System.IO.File]::ReadAllText($_.FullName).Contains("`r")) {
      throw "$($_.Name) 에 CR(Windows 줄 끝)이 남아 있습니다."
    }
  }
  Write-Host '설치 스크립트 줄 끝 LF 확인 (OK)'

  # ---- 6. 묶기 -------------------------------------------------------
  Write-Step '6/6 annual-leave-release.tar 로 묶기'
  # 이미지는 이미 압축된 상태라 다시 압축하지 않는다(-z 없음). 다 검사한 뒤에야 결과 위치로 옮긴다
  $tmpOut = Join-Path $stageParent 'annual-leave-release.tar'
  # 권한(폴더 755·파일 644)과 주인(root, 0:0)을 정해 직접 묶는다(Write-ReleaseTar, 2026-11-20 점검 M3)
  $written = Write-ReleaseTar $stage $tmpOut
  # 아래 검사는 tar.exe 로 다시 읽어서 한다(직접 쓴 묶음이 tar 로 읽히는지도 함께 확인)
  $list = @(Get-NativeOutput '묶음 목록 보기(tar -tf)' { & $tarExe -tf $tmpOut } | Where-Object { $_ })
  # 넣은 항목이 모두 그대로 읽히는지
  $missing = @($written.Keys | Where-Object { $list -notcontains $_ })
  if ($list.Count -ne $written.Count -or $missing.Count -gt 0) {
    throw "묶음을 다시 읽은 목록이 넣은 것과 다릅니다(넣은 것 $($written.Count)개, 읽힌 것 $($list.Count)개): $($list -join ', ')"
  }
  # 묶인 권한 확인: 모든 항목이 폴더 또는 일반 파일이고, 주인 0:0, 그룹·다른 사람 쓰기 권한이 없고, 파일 크기가 원본과 같아야 한다.
  # 한 줄 모양: drwxr-xr-x  0 0      0           0 <날짜> annual-leave/  (권한, 링크 수, uid, gid, 크기, 날짜, 이름)
  $verbose = @(Get-NativeOutput '묶음 권한 보기(tar -tvf)' { & $tarExe -tvf $tmpOut --numeric-owner } | Where-Object { $_ })
  $badModes = @($verbose | Where-Object {
      if ($_ -match '^([d-])\S\S\S\S([w-])\S\S([w-])\S\s+\d+\s+(\d+)\s+(\d+)\s+(\d+)\s.*\s(annual-leave\S*)$') {
        $expected = $written[$Matches[7]]
        $Matches[2] -eq 'w' -or $Matches[3] -eq 'w' -or $Matches[4] -ne '0' -or $Matches[5] -ne '0' -or
          $null -eq $expected -or ($expected -ge 0 -and [long]$Matches[6] -ne $expected)
      } else { $true }
    })
  if ($verbose.Count -ne $written.Count -or $badModes.Count -gt 0) {
    throw "묶음 안의 권한·크기가 올바르지 않아 만들지 않았습니다(폴더 755·파일 644·주인 0:0, 크기는 원본과 같아야 함): $($badModes -join ' | ')"
  }
  Write-Host '묶음 권한 확인: 폴더 755 · 파일 644 · 주인 root(0:0), 그룹·다른 사람 쓰기 없음 (OK)'
  $srcFiles = @($list | Where-Object { $_ -match '\.java$|\.tsx?$|build\.gradle|proguard|src/|gradlew|\.kts$' })
  if ($srcFiles.Count -gt 0) { Write-Warning "소스 파일이 포함되었습니다! 확인 필요: $($srcFiles -join ', ')" } else { Write-Host '소스 파일 없음 (OK)' }
  # 서버 설치 폴더에만 있어야 하는 것(백업 폴더 backups/, .env, secrets/)이 묶음에 들어가면, 업데이트 때 풀면서
  # 서버의 백업·설정·키를 덮어쓴다(기본 백업 폴더가 설치 폴더 안 backups/ 다, 2026-11-12)
  $serverOnly = @($list | Where-Object { $_ -match '^annual-leave/(backups(/|$)|secrets(/|$)|\.env)' })
  if ($serverOnly.Count -gt 0) {
    throw "묶음에 서버 전용 항목(backups/, secrets/, .env)이 들어 있어 만들지 않았습니다: $($serverOnly -join ', ')"
  }
  Write-Host '서버 전용 항목(backups/, secrets/, .env) 없음 (OK)'
  Move-Item -LiteralPath $tmpOut -Destination $Out
  $done = $true

  $sizeMb = [math]::Round((Get-Item -LiteralPath $Out).Length / 1MB, 1)
  Write-Host ''
  Write-Host "만들었습니다: $Out ($sizeMb MB)" -ForegroundColor Green
  Write-Host '--- 포함 파일 ---'
  $verbose | ForEach-Object { Write-Host $_ }
  Write-Host '다음: 이 파일을 서버의 /home/annual-leave/ 로 옮긴다(개발자 문서 3-3).'
} catch {
  Write-Host ''
  Write-Host "[실패] $($_.Exception.Message)" -ForegroundColor Red
  Write-Host '묶음 파일을 만들지 않았습니다.' -ForegroundColor Red
} finally {
  if ($pushed) { Pop-Location }
  if ($stageParent -and (Test-Path -LiteralPath $stageParent)) {
    Remove-Item -LiteralPath $stageParent -Recurse -Force -ErrorAction SilentlyContinue
  }
}
if (-not $done) { exit 1 }
