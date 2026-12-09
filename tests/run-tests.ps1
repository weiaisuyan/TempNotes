# 数据层回归：在临时目录编译 + 运行，不碰真实笔记。
# 用法：powershell -ExecutionPolicy Bypass -File .\run-tests.ps1
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$src  = Join-Path $root 'src2'
$tmp  = Join-Path $env:TEMP ('tn-tests-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
$work = Join-Path $tmp 'src'
New-Item -ItemType Directory -Force -Path (Join-Path $work 'Core\Native') | Out-Null

Copy-Item -LiteralPath (Join-Path $src 'Bridge.cs') -Destination $work -Force
foreach ($f in @('Models.cs', 'Store.cs', 'WeChatRecord.cs', 'LinkResolver.cs', 'OcrHelper.cs')) {
    Copy-Item -LiteralPath (Join-Path $src ('Core\' + $f)) -Destination (Join-Path $work 'Core') -Force
}
foreach ($f in @('ShellThumbnail.cs', 'RecycleBin.cs', 'Hotkey.cs')) {
    Copy-Item -LiteralPath (Join-Path $src ('Core\Native\' + $f)) -Destination (Join-Path $work 'Core\Native') -Force
}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'Harness.cs') -Destination $work -Force

$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$fw  = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$wpf = Join-Path $fw 'WPF'

& $csc /nologo /target:library /langversion:5 /codepage:65001 "/out:$tmp\lib.dll" `
    "/reference:$fw\System.dll" "/reference:$fw\System.Core.dll" "/reference:$fw\System.Xml.dll" `
    "/reference:$fw\System.Drawing.dll" "/reference:$fw\System.Windows.Forms.dll" `
    "/reference:$fw\System.Runtime.Serialization.dll" "/reference:$fw\System.IO.Compression.dll" `
    "/reference:$fw\Microsoft.VisualBasic.dll" "/reference:$fw\System.Xaml.dll" `
    "/reference:$wpf\WindowsBase.dll" "/reference:$wpf\PresentationCore.dll" "/reference:$wpf\PresentationFramework.dll" `
    "$work\Bridge.cs" "$work\Core\Models.cs" "$work\Core\Store.cs" "$work\Core\WeChatRecord.cs" `
    "$work\Core\LinkResolver.cs" "$work\Core\OcrHelper.cs" `
    "$work\Core\Native\ShellThumbnail.cs" "$work\Core\Native\RecycleBin.cs" "$work\Core\Native\Hotkey.cs"
if ($LASTEXITCODE -ne 0) { throw "核心子集编译失败（EXIT=$LASTEXITCODE）" }

& $csc /nologo /target:exe /langversion:5 /codepage:65001 "/out:$tmp\Harness.exe" `
    "/reference:$tmp\lib.dll" "/reference:$fw\System.dll" "/reference:$fw\System.Core.dll" `
    "/reference:$fw\System.Xml.dll" "/reference:$fw\System.Drawing.dll" `
    "/reference:$fw\System.Windows.Forms.dll" "/reference:$fw\System.Runtime.Serialization.dll" `
    "/reference:$fw\System.IO.Compression.dll" "/reference:$fw\Microsoft.VisualBasic.dll" `
    "/reference:$fw\System.Xaml.dll" "/reference:$wpf\WindowsBase.dll" `
    "/reference:$wpf\PresentationCore.dll" "/reference:$wpf\PresentationFramework.dll" `
    "$work\Harness.cs"
if ($LASTEXITCODE -ne 0) { throw "测试程序编译失败（EXIT=$LASTEXITCODE）" }

Push-Location $tmp
try { & "$tmp\Harness.exe" } finally { Pop-Location }
$code = $LASTEXITCODE
Write-Host ("退出码=" + $code + "  产物=" + $tmp)
exit $code
