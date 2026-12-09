<#
  随记（TempNotes）发版：把确定性步骤一次做完，只把不可逆动作留给人。

  用法：
    .\release.ps1 -Version 2851.19              同步版本号 -> 构建 -> 打包 -> 校验
    .\release.ps1 -Version 2851.19 -SkipBuild   跳过构建（exe 已经是新产物时）
    .\release.ps1 -Version 2851.19 -Force       发布目录已存在时覆盖
    .\release.ps1 -Verify                       只校验版本号是否各处一致，不改任何文件

  本脚本故意不做的三件事（不可逆 / 需要人判断）：
    - git add / commit / tag / push
    - GitHub Release 创建与资产上传
    - 覆盖安装目录（那一步走 .\build.ps1 -Deploy）

  为什么要有它：README 的发版清单第 1 步写着「改 MainWindow.xaml.cs 的启动 banner」，
  而那个 banner 已经不存在了；真正要改的 AssemblyInfo.cs 反而没写进清单。
  文档会漂移，脚本不会 —— 版本号三处、白名单十二项，都写死在下面的数组里。
#>
param(
    [string]$Version = '',
    [string]$OutDir = '',
    [switch]$SkipBuild,
    [switch]$Force,
    [switch]$Verify
)

$ErrorActionPreference = 'Stop'
$root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$dist    = Join-Path $env:LOCALAPPDATA 'Programs\TempNotes'
$asmInfo = Join-Path $root 'src2\Properties\AssemblyInfo.cs'
$appJs   = Join-Path $root 'src2\web\app.js'
$changelog = Join-Path $root 'CHANGELOG.md'
$binDir  = Join-Path $root 'src2\bin\Release'
$webDir  = Join-Path $root 'src2\web'
$relRoot = Join-Path $root '_release'
# -OutDir 用于在临时目录试跑打包流程（不覆盖已发布的产物），也方便以后给别人打好包再拷走
if ($OutDir -ne '') { $relRoot = $OutDir }

# 发布包白名单（12 项）。整目录复制会把 .pdb / 调试截图 / .bak-* 卷进去，
# 历史上一份 626KB 的包被撑到 1.6MB 就是这么来的。
$manifest = @(
    @{ Rel = '随记.exe';                            Src = 'bin'   }
    @{ Rel = 'Microsoft.Web.WebView2.Core.dll';     Src = 'bin'   }
    @{ Rel = 'Microsoft.Web.WebView2.Wpf.dll';      Src = 'bin'   }
    @{ Rel = 'WebView2Loader.dll';                  Src = 'bin'   }
    @{ Rel = 'app.ico';                             Src = 'root'  }
    @{ Rel = 'README.md';                           Src = 'root'  }
    @{ Rel = 'root.txt';                            Src = 'dist'  }
    @{ Rel = 'web\app.js';                          Src = 'web'   }
    @{ Rel = 'web\index.html';                      Src = 'web'   }
    @{ Rel = 'web\md-guide.html';                   Src = 'web'   }
    @{ Rel = 'web\Sortable.min.js';                 Src = 'web'   }
    @{ Rel = 'web\style.css';                       Src = 'web'   }
)

# ---------- 文本读写：保持 UTF-8 无 BOM，且拒绝把非 UTF-8 文件读坏再写坏 ----------
function Read-Utf8([string]$path) {
    $text = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
    if ($text.IndexOf([char]0xFFFD) -ge 0) {
        throw "文件不是合法 UTF-8，拒绝改写（避免二次损坏）：$path"
    }
    return $text
}
function Write-Utf8NoBom([string]$path, [string]$text) {
    $enc = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($path, $text, $enc)
}

# ---------- 从各处读出当前版本号 ----------
function Get-VersionState {
    $state = @{ Asm = ''; AppJs = ''; ChangeLog = ''; LatestZip = ''; ExeFile = '' }

    if (Test-Path -LiteralPath $asmInfo) {
        $t = Read-Utf8 $asmInfo
        if ($t -match 'AssemblyVersion\("([0-9]+)\.([0-9]+)\.') {
            $state.Asm = $Matches[1] + '.' + $Matches[2]
        }
    }
    if (Test-Path -LiteralPath $appJs) {
        $t = Read-Utf8 $appJs
        if ($t -match 'APPJS_VER\s*=\s*"([^"]+)"') {
            # 形如 2026-12-09-2851.18，取最后一段
            $bits = $Matches[1].Split('-')
            $state.AppJs = $bits[$bits.Length - 1]
        }
    }
    if (Test-Path -LiteralPath $changelog) {
        $t = Read-Utf8 $changelog
        # 最新一条（文件里第一条 **vNNNN.N 即最新）。
        # 注意格式有长有短：**v2851.18 / Android 0.9.34**、**v2851.15**、**v2851.13（只改桌面端）**，
        # 所以只匹配到版本号本身，不能要求后面紧跟 ** —— 否则只认无后缀那几条。
        if ($t -match '\*\*v([0-9]{4}\.[0-9]{1,3})') { $state.ChangeLog = $Matches[1] }
    }
    if (Test-Path -LiteralPath $relRoot) {
        $zip = Get-ChildItem -LiteralPath $relRoot -Filter 'TempNotes-*-win-x64.zip' -ErrorAction SilentlyContinue |
               Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($zip -and $zip.Name -match 'TempNotes-([0-9]+\.[0-9]+)-win-x64\.zip') { $state.LatestZip = $Matches[1] }
    }
    $exe = Join-Path $binDir '随记.exe'
    if (Test-Path -LiteralPath $exe) {
        $state.ExeFile = (Get-Item -LiteralPath $exe).VersionInfo.FileVersion
    }
    return $state
}

$state = Get-VersionState

# ---------- -Verify：只体检，一个字都不改 ----------
if ($Verify) {
    Write-Host '=== 版本号体检 ===' -ForegroundColor Cyan
    Write-Host ("  AssemblyInfo.cs      : " + $state.Asm)
    Write-Host ("  web\app.js APPJS_VER : " + $state.AppJs)
    Write-Host ("  CHANGELOG 最新条目    : " + $state.ChangeLog)
    Write-Host ("  最新发布包           : " + $state.LatestZip)
    Write-Host ("  bin\Release\随记.exe : " + $state.ExeFile)

    $bad = 0
    if ($state.Asm -ne $state.AppJs) {
        Write-Host '  [不一致] AssemblyInfo 与 app.js 版本号不同' -ForegroundColor Red; $bad++
    }
    if ($state.LatestZip -ne '' -and $state.LatestZip -ne $state.Asm) {
        Write-Host ('  [提示] 最新发布包是 ' + $state.LatestZip + '，源码是 ' + $state.Asm + '（发版后未打包，或反之）') -ForegroundColor Yellow
    }
    $wantExe = ''
    if ($state.Asm -ne '') { $wantExe = $state.Asm + '.0.0' }
    if ($state.ExeFile -ne '' -and $wantExe -ne '' -and $state.ExeFile -ne $wantExe) {
        Write-Host ('  [提示] bin\Release\随记.exe 的 FileVersion 是 ' + $state.ExeFile + '，与源码 ' + $wantExe + ' 不符（未重新构建）') -ForegroundColor Yellow
    }
    if ($state.ChangeLog -ne '' -and $state.Asm -ne '' -and $state.ChangeLog -ne $state.Asm) {
        Write-Host ('  [提示] CHANGELOG 最新条目是 v' + $state.ChangeLog + '，源码是 ' + $state.Asm) -ForegroundColor Yellow
    }
    if ($bad -eq 0) { Write-Host '  [OK] 版本号一致' -ForegroundColor Green }
    exit $bad
}

# ---------- 正式发版：必须有合法 -Version ----------
if ($Version -eq '') {
    throw '缺少 -Version。例：.\release.ps1 -Version 2851.19（只体检用 -Verify）'
}
if ($Version -notmatch '^[0-9]{4}\.[0-9]{1,3}$') {
    throw ('版本号格式不对：' + $Version + '。要 NNNN.N，例 2851.19（主版本.当日第几次）')
}

$today    = Get-Date -Format 'yyyy-MM-dd'
$pkgName  = 'TempNotes-' + $Version + '-win-x64'
$pkgDir   = Join-Path $relRoot $pkgName
$zipPath  = Join-Path $relRoot ($pkgName + '.zip')

if ((Test-Path -LiteralPath $pkgDir) -and -not $Force) {
    throw ('发布目录已存在：' + $pkgDir + '。确认要覆盖请加 -Force')
}

Write-Host ('=== 发版 v' + $Version + '（' + $today + '）===') -ForegroundColor Cyan

# ---- 1) 版本号写入 AssemblyInfo.cs（两行，AssemblyVersion + AssemblyFileVersion）----
$asmText = Read-Utf8 $asmInfo
$asmNew  = $asmText -replace 'AssemblyVersion\("[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+"\)', ('AssemblyVersion("' + $Version + '.0.0")')
$asmNew  = $asmNew  -replace 'AssemblyFileVersion\("[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+"\)', ('AssemblyFileVersion("' + $Version + '.0.0")')
if ($asmNew -ne $asmText) {
    Write-Utf8NoBom $asmInfo $asmNew
    Write-Host '  [1/5] AssemblyInfo.cs 版本号已写' -ForegroundColor Green
} else {
    Write-Host '  [1/5] AssemblyInfo.cs 版本号无需改动' -ForegroundColor DarkGray
}

# ---- 2) 版本号写入 web\app.js 的 APPJS_VER ----
$jsText = Read-Utf8 $appJs
$jsNew  = $jsText -replace 'APPJS_VER\s*=\s*"[^"]*"', ('APPJS_VER = "' + $today + '-' + $Version + '"')
if ($jsNew -ne $jsText) {
    Write-Utf8NoBom $appJs $jsNew
    Write-Host '  [2/5] web\app.js APPJS_VER 已写' -ForegroundColor Green
} else {
    Write-Host '  [2/5] web\app.js APPJS_VER 无需改动' -ForegroundColor DarkGray
}

# ---- 3) 构建 ----
if ($SkipBuild) {
    Write-Host '  [3/5] 跳过构建（-SkipBuild）' -ForegroundColor DarkGray
} else {
    Write-Host '  [3/5] 构建中…' -ForegroundColor Cyan
    & (Join-Path $root 'build.ps1')
    if ($LASTEXITCODE -ne 0) { throw ('构建失败（exit ' + $LASTEXITCODE + '）') }
}

$exe = Join-Path $binDir '随记.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw ('没有产物：' + $exe) }
$exeVer = (Get-Item -LiteralPath $exe).VersionInfo.FileVersion
$wantVer = $Version + '.0.0'
if ($exeVer -ne $wantVer) {
    throw ('构建产物的 FileVersion 是 ' + $exeVer + '，期望 ' + $wantVer + '。构建没生效？')
}
Write-Host ('  [3/5] 产物 FileVersion = ' + $exeVer) -ForegroundColor Green

# ---- 4) 按白名单打包 ----
if (Test-Path -LiteralPath $pkgDir) { Remove-Item -LiteralPath $pkgDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $pkgDir | Out-Null

$missing = @()
foreach ($item in $manifest) {
    $src = ''
    switch ($item.Src) {
        'bin'  { $src = Join-Path $binDir $item.Rel }
        'root' { $src = Join-Path $root   $item.Rel }
        'dist' { $src = Join-Path $dist   $item.Rel }
        'web'  { $src = Join-Path $webDir (Split-Path $item.Rel -Leaf) }
    }
    if (-not (Test-Path -LiteralPath $src)) { $missing += ($item.Rel + ' <- ' + $src); continue }
    $dstName = $item.Rel
    $dst = Join-Path $pkgDir $dstName
    $dstParent = Split-Path -Parent $dst
    if (-not (Test-Path -LiteralPath $dstParent)) { New-Item -ItemType Directory -Force -Path $dstParent | Out-Null }
    Copy-Item -LiteralPath $src -Destination $dst -Force
}
if ($missing.Count -gt 0) {
    Write-Host '  缺文件，无法打包：' -ForegroundColor Red
    foreach ($m in $missing) { Write-Host ('    ' + $m) -ForegroundColor Red }
    throw '白名单里有文件取不到。root.txt 来自安装目录，先确认随记已在本机装过一次。'
}

$files = Get-ChildItem -LiteralPath $pkgDir -Recurse -File
if ($files.Count -ne $manifest.Count) {
    throw ('包内文件数 ' + $files.Count + '，白名单是 ' + $manifest.Count + '。多出来的通常是调试残留。')
}
Write-Host ('  [4/5] 打包完成：' + $files.Count + ' 个文件') -ForegroundColor Green

if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Compress-Archive -Path (Join-Path $pkgDir '*') -DestinationPath $zipPath -CompressionLevel Optimal

# ---- 5) 校验 ----
$checks = @()

# 5a 包里的 app.js 必须是新版本
$pkgAppJs = Join-Path $pkgDir 'web\app.js'
$pkgJsText = Read-Utf8 $pkgAppJs
if ($pkgJsText -match ('APPJS_VER\s*=\s*"' + [regex]::Escape($today + '-' + $Version) + '"')) {
    $checks += @{ Ok = $true;  Msg = '包内 app.js 版本标记正确' }
} else {
    $checks += @{ Ok = $false; Msg = '包内 app.js 的 APPJS_VER 不是 ' + $today + '-' + $Version }
}

# 5b zip 能读出来、条目数对
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    $entryCount = ($zip.Entries | Where-Object { $_.Name -ne '' }).Count
    if ($entryCount -eq $manifest.Count) {
        $checks += @{ Ok = $true;  Msg = ('zip 内 ' + $entryCount + ' 个文件') }
    } else {
        $checks += @{ Ok = $false; Msg = ('zip 内 ' + $entryCount + ' 个文件，应为 ' + $manifest.Count) }
    }
} finally { $zip.Dispose() }

# 5c CHANGELOG 是否已补本版条目（没补只提示，不阻断：可能先打包后写文档）
$changelogText = Read-Utf8 $changelog
# 负向前瞻：v2851.1 不能误命中 v2851.18
if ($changelogText -match ('\*\*v' + [regex]::Escape($Version) + '(?![0-9])')) {
    $checks += @{ Ok = $true;  Msg = 'CHANGELOG 已有本版条目' }
} else {
    $checks += @{ Ok = $false; Msg = ('CHANGELOG 还没有 **v' + $Version + '** 条目（需手写内容）'); Soft = $true }
}

$hardFail = 0
foreach ($c in $checks) {
    if ($c.Ok) {
        Write-Host ('  [5/5] ' + $c.Msg) -ForegroundColor Green
    } elseif ($c.ContainsKey('Soft')) {
        Write-Host ('  [5/5] ' + $c.Msg) -ForegroundColor Yellow
    } else {
        Write-Host ('  [5/5] ' + $c.Msg) -ForegroundColor Red
        $hardFail++
    }
}
if ($hardFail -gt 0) { throw '校验未通过，包不可发布。' }

$exeHash = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $pkgDir '随记.exe')).Hash
$zipHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $zipPath).Hash
$zipMb   = [math]::Round((Get-Item -LiteralPath $zipPath).Length / 1MB, 2)

Write-Host ''
Write-Host ('=== 打包完成 v' + $Version + ' ===') -ForegroundColor Green
Write-Host ('  包：  ' + $zipPath)
Write-Host ('  大小：' + $zipMb + ' MB（' + $files.Count + ' 个文件）')
Write-Host ('  exe SHA256：' + $exeHash)
Write-Host ('  zip SHA256：' + $zipHash)
Write-Host ''
Write-Host '  注意：包内 root.txt 是本机数据目录指针：' -ForegroundColor Yellow
if (Test-Path -LiteralPath (Join-Path $pkgDir 'root.txt')) {
    Write-Host ('    ' + (Read-Utf8 (Join-Path $pkgDir 'root.txt'))) -ForegroundColor Yellow
}
Write-Host '    别的机器首次安装要改这个文件（或删掉，让它回落到安装目录\data）。' -ForegroundColor Yellow
Write-Host ''
Write-Host '  剩下三件必须人工确认的（不可逆）：' -ForegroundColor Cyan
Write-Host '    1) git add -A && git commit -m "release: v' -NoNewline
Write-Host ($Version + '"') -NoNewline
Write-Host ' && git push origin main'
Write-Host ('    2) gh release create v' + $Version + ' "' + $zipPath + '" --title "随记 v' + $Version + '" --notes-file _release\RELEASE-' + $Version + '.md --latest')
Write-Host '    3) .\build.ps1 -Deploy     （本机安装；笔记本另装）'
Write-Host ''
