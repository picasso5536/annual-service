# =====================================================================
# 설치 묶음(annual-leave-release.tar) 만들기 — 작업 PC(Windows, 인터넷 됨)에서 실행 (개발자 문서 3-2 ②)
#   서버는 폐쇄망이라 이미지를 이 PC 에서 모두 만들어 파일 하나로 옮긴다.
#   묶음을 풀면 annual-leave/ 폴더 하나:
#     images.tar(백엔드·웹·postgres 이미지), docker-compose.prod.yml, install.sh, setup.sh, install-common.sh
#   소스·jar·Dockerfile·Caddyfile·DEPLOY.md 는 넣지 않는다(jar 는 백엔드 이미지 안, Caddyfile 은 웹 이미지 안).
#   사내 전용 배포라 난독화는 하지 않는다(2026-10-20 결정, bootJarObf 는 쓰지 않음).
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
# Windows 기본 tar(bsdtar). PATH 에 Git 의 GNU tar 가 앞서 있으면 C:\… 경로를 원격 주소로 읽으므로 경로를 정해 쓴다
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
  Invoke-Native "백엔드 이미지 만들기($BackendImage)" { docker build -t $BackendImage backend }
  Invoke-Native "웹 이미지 만들기($WebImage)" { docker build -t $WebImage frontend }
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
  Invoke-Native '묶기(tar -cf)' { & $tarExe -cf $tmpOut -C $stageParent 'annual-leave' }
  $list = @(Get-NativeOutput '묶음 목록 보기(tar -tf)' { & $tarExe -tf $tmpOut })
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
  $list | ForEach-Object { Write-Host $_ }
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
