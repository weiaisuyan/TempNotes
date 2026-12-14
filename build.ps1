<#
  随记（TempNotes）一键构建 / 部署

  用法：
    .\build.ps1                 只构建
    .\build.ps1 -Deploy         构建 + 覆盖安装版（备份 → 关进程 → 复制 → 重启 → 校验）
    .\build.ps1 -Deploy -NoRestart

  说明：
    · 源码真源是 src2\，产物 src2\bin\Release\随记.exe，前端在 src2\web\
    · 根目录下的 web\ 是历史副本，构建不读它
    · .NET Framework 4.8 引用程序集：优先用 _refs\build\，没有就要求本机装了
      .NET Framework 4.8 Developer Pack（否则 MSB3644）
#>
param(
    [switch]$Deploy,
    [switch]$NoRestart
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$proj = Join-Path $root 'src2\TempNotes2.csproj'
$refs = Join-Path $root '_refs\build\'
# 安装目录两端不一样（台式机在 LOCALAPPDATA，笔记本在 D:\程序），
# 按「哪个目录里已经躺着随记.exe」自动选，别再写死一个只对一台机器成立的路径。
$dist = Join-Path $env:LOCALAPPDATA 'Programs\TempNotes'
foreach ($c in @($dist, 'D:\程序\TempNotes', 'E:\程序\TempNotes')) {
    if (Test-Path -LiteralPath (Join-Path $c '随记.exe')) { $dist = $c; break }
}

# ---- 1) 找 MSBuild ----
$msb = $null
$fwMsb = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\MSBuild.exe'
$candidates = @(
    'C:\Program Files\Microsoft Visual Studio\18\Community\MSBuild\Current\Bin\MSBuild.exe',
    'C:\Program Files\Microsoft Visual Studio\2022\Community\MSBuild\Current\Bin\MSBuild.exe',
    'C:\Program Files\Microsoft Visual Studio\2022\Professional\MSBuild\Current\Bin\MSBuild.exe',
    'C:\Program Files\Microsoft Visual Studio\2022\Enterprise\MSBuild\Current\Bin\MSBuild.exe',
    'C:\Program Files (x86)\Microsoft Visual Studio\2019\Community\MSBuild\Current\Bin\MSBuild.exe',
    # .NET Framework 4.x 自带的 MSBuild：本机没装 Visual Studio 时靠这个（只有 MSB3644 警告，
    # 引用程序集回落到 _refs\build\ 或 GAC）。放最后兜底 —— VS 那套功能更全，有就优先用。
    $fwMsb
)
foreach ($c in $candidates) { if (Test-Path -LiteralPath $c) { $msb = $c; break } }
if (-not $msb) {
    $vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
    if (Test-Path -LiteralPath $vswhere) {
        $found = & $vswhere -latest -requires Microsoft.Component.MSBuild -find 'MSBuild\**\Bin\MSBuild.exe' 2>$null | Select-Object -First 1
        if ($found) { $msb = $found }
    }
}
if (-not $msb) { throw '找不到 MSBuild。请装 Visual Studio（含 .NET 桌面开发），或把 MSBuild.exe 路径写进本脚本。' }

# ---- 2) 构建 ----
# /p:UseSharedCompilation=false：本机同时存在 VS 18 和 .NET Framework 两个 MSBuild，
# 它们共用一个 VBCSCompiler 编译服务进程，版本 hash 对不上就会报
# 「CompilerServer: fatal error - server reports different hash version than build task」。
# 关掉共享编译服务对这个小工程没有可感知的耗时影响，换来的是「不挑用哪个 MSBuild 都能编」。
$msbArgs = @($proj, '/p:Configuration=Release', '/p:Platform=x64', '/p:UseSharedCompilation=false', '/v:minimal', '/nologo', '/clp:ErrorsOnly')
if (Test-Path -LiteralPath $refs) {
    $msbArgs += "/p:TargetFrameworkRootPath=$refs"
} else {
    Write-Host '注意：没有 _refs\build\，需要本机安装 .NET Framework 4.8 Developer Pack' -ForegroundColor Yellow
}

Write-Host "MSBuild：$msb"
Write-Host "工程：  $proj"
& $msb @msbArgs
# 2026-12-14：这台机器有 VS 的 MSBuild、但没装 .NET Framework 4.8 目标包，
# VS 那套直接 MSB3644 失败；Framework 自带的 MSBuild 用 GAC 兜底能编过（只有警告）。
# 任一次失败都换 Framework 再试一次，避免「有 VS 反而编不了」。
if ($LASTEXITCODE -ne 0 -and $msb -ne $fwMsb -and (Test-Path -LiteralPath $fwMsb)) {
    Write-Host ('首次构建失败（exit ' + $LASTEXITCODE + '），改用 Framework MSBuild 重试…') -ForegroundColor Yellow
    $msb = $fwMsb
    & $msb @msbArgs
}
if ($LASTEXITCODE -ne 0) { throw "构建失败（exit $LASTEXITCODE）" }

$exe = Join-Path $root 'src2\bin\Release\随记.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw "没有产物：$exe" }
Write-Host ('产物：' + $exe)
Write-Host ('SHA256：' + (Get-FileHash -Algorithm SHA256 -LiteralPath $exe).Hash)

if (-not $Deploy) { exit 0 }

# ---- 3) 部署 ----
if (-not (Test-Path -LiteralPath $dist)) { throw "没找到安装目录：$dist" }
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
Copy-Item -LiteralPath (Join-Path $dist '随记.exe') -Destination (Join-Path $dist "随记.exe.bak-$stamp") -Force
if (Test-Path -LiteralPath (Join-Path $dist 'web\app.js')) {
    Copy-Item -LiteralPath (Join-Path $dist 'web\app.js') -Destination (Join-Path $dist "web\app.js.bak-$stamp") -Force
}

if (-not $NoRestart) {
    $p = Get-Process -Name '随记' -ErrorAction SilentlyContinue
    if ($p) { $p.CloseMainWindow() | Out-Null; Start-Sleep -Seconds 3 }
    $p = Get-Process -Name '随记' -ErrorAction SilentlyContinue
    if ($p) { Stop-Process -Id $p.Id -Force; Start-Sleep -Seconds 2 }
}

Copy-Item -LiteralPath $exe -Destination (Join-Path $dist '随记.exe') -Force
# WebView2 的三个托管依赖：本机装过就在，新机器/重装必须补上，
# 少了会直接 FileNotFoundException 起不来（2026-11-30 笔记本首次安装踩到）
foreach ($f in @('Microsoft.Web.WebView2.Core.dll', 'Microsoft.Web.WebView2.Wpf.dll', 'WebView2Loader.dll')) {
    $s = Join-Path $root "src2\bin\Release\$f"
    if (Test-Path -LiteralPath $s) { Copy-Item -LiteralPath $s -Destination (Join-Path $dist $f) -Force }
}
foreach ($f in @('app.js', 'index.html', 'style.css', 'md-guide.html', 'Sortable.min.js')) {
    $s = Join-Path $root "src2\web\$f"
    if (Test-Path -LiteralPath $s) { Copy-Item -LiteralPath $s -Destination (Join-Path $dist "web\$f") -Force }
}

if (-not $NoRestart) {
    Start-Process -FilePath (Join-Path $dist '随记.exe') -WorkingDirectory $dist
    Start-Sleep -Seconds 8
    $p = Get-Process -Name '随记' -ErrorAction SilentlyContinue
    if ($p) { Write-Host "已启动 PID=$($p.Id)" } else { Write-Host '进程没起来，检查安装目录的 error.log' -ForegroundColor Red }
    Write-Host ('安装版 SHA256：' + (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $dist '随记.exe')).Hash)
}
Write-Host "备份后缀：$stamp"
