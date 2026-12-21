# 把口令与别名填进仓库根目录的 keystore.properties（只在本人机器上跑一次）。
#
# 为什么要脚本而不是手工编辑：
#   1. 口令在终端里手打会进 PowerShell 历史（PSReadLine 的 ConsoleHost_history.txt），
#      这个脚本用 Read-Host -AsSecureString，输入不回显、不落历史；
#   2. 别名不用自己记——用刚输入的口令 `keytool -list` 读出来，顺便验证口令对不对；
#   3. PKCS12 里密钥口令和库口令是同一个（keytool 拒绝分开改），所以 keyPassword = storePassword。
#
# 写出的文件必须是 **UTF-8 无 BOM**：Gradle 侧用 reader(Charsets.UTF_8) 读，
# BOM 会粘在第一个键名上（"storeFile" 变成 "﻿storeFile"），表现为「配置没填全 → 出 unsigned 包」。

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$propsPath = Join-Path $repoRoot "keystore.properties"
if (-not (Test-Path -LiteralPath $propsPath)) {
    throw "找不到 $propsPath —— 先在仓库根目录建好这个文件（格式见 docs/RELEASING.md 第 0 节）"
}

# storeFile 已经在文件里了，沿用，不重新问
$storeFileLine = Get-Content -LiteralPath $propsPath -Encoding UTF8 |
    Where-Object { $_ -match '^\s*storeFile\s*=' } | Select-Object -First 1
if (-not $storeFileLine) { throw "keystore.properties 里没有 storeFile 行" }
$storeFile = ($storeFileLine -replace '^\s*storeFile\s*=', '').Trim()
if (-not (Test-Path -LiteralPath $storeFile)) { throw "密钥文件不存在：$storeFile" }

Write-Host "密钥库：$storeFile" -ForegroundColor Cyan

$secure = Read-Host -AsSecureString "请输入密钥库口令（输入时不显示）"
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try {
    $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}
if ([string]::IsNullOrEmpty($password)) { throw "口令为空，已中止" }

# 用这个口令列一次条目：能列出来 = 口令正确；顺便把别名读出来。
# 不加 -J-Duser.language=en：PowerShell 传参时 keytool 会把它拆成非法选项（实测），
# 而条目行里的 "PrivateKeyEntry" 与逗号分隔是 locale 无关的，中文环境下同样能切出别名。
$out = & keytool -list -keystore $storeFile -storepass $password 2>&1
if ($LASTEXITCODE -ne 0) {
    $err = ($out | ForEach-Object { "$_" }) -join ' '
    throw "口令不对（keytool 报错：$err）。文件没有改动。"
}

$entryLine = $out | Where-Object { $_ -match 'PrivateKeyEntry' } | Select-Object -First 1
if (-not $entryLine) { throw "这个密钥库里没有私钥条目（只有证书？），别名无从读取。文件没有改动。" }
$alias = ($entryLine -split ',')[0].Trim()

# Properties 的转义规则：反斜杠要写两遍
$escaped = $password -replace '\\', '\\'

$content = @"
storeFile=$storeFile
storePassword=$escaped
keyAlias=$alias
keyPassword=$escaped
"@ -replace "`r`n", "`n"

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($propsPath, $content + "`n", $utf8NoBom)

Write-Host ""
Write-Host "已写入 $propsPath" -ForegroundColor Green
Write-Host "  别名：$alias" -ForegroundColor Green
Write-Host "  口令：已填入（两个字段相同）" -ForegroundColor Green
Write-Host ""
Write-Host "下一步：在仓库根目录跑 ./gradlew :app:stageReleaseApk" -ForegroundColor Cyan
Write-Host "另：这份 keystore.properties 要跟密钥一起备份到网盘/移动硬盘，它不进 Git。" -ForegroundColor Yellow
