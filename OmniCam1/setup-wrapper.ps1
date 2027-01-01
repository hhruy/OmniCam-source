# 生成/补齐 Gradle Wrapper：
# 如果工程里缺少 gradle\wrapper\gradle-wrapper.jar，运行本脚本从 GitHub 下载官方 8.7 版 wrapper jar。
# 用法（在工程根目录）：powershell -ExecutionPolicy Bypass -File .\setup-wrapper.ps1

$ErrorActionPreference = "Stop"

$root = $PSScriptRoot
$jar = Join-Path $root "gradle\wrapper\gradle-wrapper.jar"

if (Test-Path $jar) {
    Write-Host "gradle-wrapper.jar 已存在，无需下载。"
    exit 0
}

New-Item -ItemType Directory -Force -Path (Split-Path -Parent $jar) | Out-Null

$url = "https://raw.githubusercontent.com/gradle/gradle/v8.7.0/gradle/wrapper/gradle-wrapper.jar"
Write-Host "正在下载 Gradle Wrapper: $url"
Invoke-WebRequest -Uri $url -OutFile $jar -UseBasicParsing
Write-Host "已保存到: $jar"
Write-Host "现在可以运行 .\gradlew.bat assembleDebug 了。"
