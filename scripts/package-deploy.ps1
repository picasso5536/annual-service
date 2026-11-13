# =====================================================================
# 소스 없는 "런타임 전용" 배포 패키지 생성
#   서버에는 app.jar(프론트 화면 포함) + 도커 설정만 올라갑니다 (소스 미포함).
#   사내 전용 배포라 난독화는 하지 않습니다(2026-10-20 결정, bootJarObf 는 쓰지 않음).
#
# 사용 (자세한 절차: docs/operations/DEPLOY.md 12장):
#   1) (사전) 프론트+백엔드 빌드 & app.jar 교체
#        cd <프로젝트 실제 경로>
#        .\gradlew.bat :backend:bootJar
#        copy backend\build\libs\backend-0.1.0.jar backend\app.jar
#   2) .\scripts\package-deploy.ps1
#        → 바탕화면(기본)에 annual-leave-deploy.tar.gz 생성
# =====================================================================
param(
  [string]$Out = "$env:USERPROFILE\Desktop\annual-leave-deploy.tar.gz"
)
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path "$PSScriptRoot\..").Path
$appJar = Join-Path $root "backend\app.jar"
if (-not (Test-Path $appJar)) {
  throw "backend\app.jar 가 없습니다. 먼저 .\gradlew.bat :backend:bootJar 로 빌드한 뒤 backend\build\libs\backend-0.1.0.jar 를 backend\app.jar 로 복사하세요 (docs/operations/DEPLOY.md 12장)."
}

$stageParent = Join-Path $env:TEMP ("aldeploy_" + [System.IO.Path]::GetRandomFileName())
$stage = Join-Path $stageParent "annual-leave"
New-Item -ItemType Directory -Force -Path (Join-Path $stage "backend") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $stage "frontend") | Out-Null

# 런타임에 필요한 파일만 복사 (소스/빌드파일 제외)
Copy-Item (Join-Path $root "docker-compose.prod.yml") $stage
if (Test-Path (Join-Path $root "docs/operations/DEPLOY.md")) { Copy-Item (Join-Path $root "docs/operations/DEPLOY.md") $stage }
# 리눅스 설치 스크립트(LF 보장). install.sh(1단계: Docker·마스터 키·.env 만들기) → setup.sh(2단계: DB·ENC·켜기·업데이트),
# install-common.sh 는 둘이 함께 쓰는 함수(2026-11-12 나눔). .env 는 install.sh 가 서버에서 만들므로 .env 예시 파일은 넣지 않는다.
# 시크릿 암호화·복호화 스크립트는 쓰지 않아 지웠다(2026-11-10)
foreach ($shName in @("install.sh", "setup.sh", "install-common.sh")) {
  $src = Join-Path $root $shName
  if (-not (Test-Path $src)) { throw "$shName 이 없습니다. 설치 스크립트 세 개(install.sh, setup.sh, install-common.sh)가 모두 있어야 합니다." }
  $sh = [System.IO.File]::ReadAllText($src) -replace "`r`n", "`n"
  [System.IO.File]::WriteAllText((Join-Path $stage $shName), $sh)
}
# 패키지에 들어가는 .sh 가 모두 LF 인지 확인(CR 이 남으면 리눅스 bash 가 멈추거나 .env 값에 CR 이 붙는다, 재점검 E1)
Get-ChildItem -Path $stage -Recurse -Filter *.sh | ForEach-Object {
  if ([System.IO.File]::ReadAllText($_.FullName).Contains("`r")) {
    Remove-Item $stageParent -Recurse -Force
    throw "$($_.Name) 에 CR(Windows 줄 끝)이 남아 있습니다. 패키지를 만들지 않았습니다."
  }
}
Write-Host "설치 스크립트 줄 끝 LF 확인 (OK)"
Copy-Item (Join-Path $root "backend\Dockerfile")  (Join-Path $stage "backend")
Copy-Item $appJar                                  (Join-Path $stage "backend")
Copy-Item (Join-Path $root "frontend\Dockerfile") (Join-Path $stage "frontend")
Copy-Item (Join-Path $root "frontend\Caddyfile")  (Join-Path $stage "frontend")

if (Test-Path $Out) { Remove-Item $Out -Force }
tar -czf $Out -C $stageParent annual-leave
Remove-Item $stageParent -Recurse -Force

Write-Host "생성됨: $Out"
Write-Host "--- 포함 파일 ---"
tar -tzf $Out
$src = (tar -tzf $Out | Select-String -Pattern "\.java$|\.tsx?$|build\.gradle|proguard|src/|gradlew|\.kts$")
if ($src) { Write-Warning "소스 파일이 포함되었습니다! 확인 필요:"; $src } else { Write-Host "소스 파일 없음 (OK)" }
# 서버 설치 폴더에만 있어야 하는 것(백업 폴더 backups/, .env, secrets/)이 패키지에 들어가면, 업데이트 때 압축을 풀면서
# 서버의 백업·설정·키를 덮어쓴다(2026-11-12: 기본 백업 폴더가 설치 폴더 안 backups/ 로 바뀜)
$serverOnly = (tar -tzf $Out | Select-String -Pattern "^annual-leave/(backups(/|$)|secrets(/|$)|\.env)")
if ($serverOnly) {
  Remove-Item $Out -Force
  throw "패키지에 서버 전용 항목(backups/, secrets/, .env)이 들어 있어 지웠습니다: $($serverOnly -join ', ')"
}
Write-Host "서버 전용 항목(backups/, secrets/, .env) 없음 (OK)"
