# 停止由 start-services.ps1 启动的后端服务
# 仅匹配 java -jar 且路径位于 backend/mall-*/target 下的进程，避免误杀 IDE、Maven 等 Java 进程。
# 用法：powershell -ExecutionPolicy Bypass -File backend/scripts/stop-services.ps1

$ErrorActionPreference = 'Stop'

$pattern = '\\backend\\mall-[a-z-]+\\target\\mall-[a-z-]+-0\.0\.1-SNAPSHOT\.jar'
$procs = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
    $_.CommandLine -and $_.CommandLine -match '-jar' -and $_.CommandLine -match $pattern
}

if (-not $procs) {
    Write-Host '没有运行中的后端服务。' -ForegroundColor Yellow
    exit 0
}

foreach ($p in $procs) {
    $jar = [regex]::Match($p.CommandLine, 'mall-[a-z-]+-0\.0\.1-SNAPSHOT\.jar').Value
    Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
    Write-Host ("STOPPED {0} pid={1}" -f $jar, $p.ProcessId)
}

Start-Sleep -Seconds 3

$left = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
    $_.CommandLine -and $_.CommandLine -match '-jar' -and $_.CommandLine -match $pattern
}
if ($left) {
    Write-Host ("仍有 {0} 个进程未退出：" -f $left.Count) -ForegroundColor Red
    $left | ForEach-Object { Write-Host ("  pid={0}" -f $_.ProcessId) }
    exit 1
}

Write-Host '后端服务已全部停止。' -ForegroundColor Green
