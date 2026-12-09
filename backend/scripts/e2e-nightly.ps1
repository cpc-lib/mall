# 夜间端到端冒烟：以 -Strict 运行 e2e-smoke.ps1，结果写入 backend/logs/e2e-nightly-*.log
# 用法：powershell -ExecutionPolicy Bypass -File backend/scripts/e2e-nightly.ps1
# 前提：mall-gateway 与各领域服务已启动；管理员密码取自 -AdminPassword 或环境变量 MALL_ADMIN_PASSWORD。
param(
    [string]$BaseUrl = 'http://localhost:8080',
    [string]$AdminPassword = $env:MALL_ADMIN_PASSWORD,
    [string]$ReconcileChannel = 'STRIPE',
    [string]$ReconcileDate = (Get-Date).AddDays(-1).ToString('yyyy-MM-dd'),
    [string]$LogDir = (Join-Path (Split-Path -Parent $PSScriptRoot) 'logs')
)

$ErrorActionPreference = 'Stop'

New-Item -ItemType Directory -Force $LogDir | Out-Null
$log = Join-Path $LogDir ("e2e-nightly-{0}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
$stamp = { Get-Date -Format 'yyyy-MM-dd HH:mm:ss' }

if (-not $AdminPassword) {
    "[$(& $stamp)] FAIL 未提供管理员密码（-AdminPassword 或 MALL_ADMIN_PASSWORD）" | Tee-Object -FilePath $log
    exit 2
}

try {
    $health = Invoke-RestMethod -Uri "$BaseUrl/actuator/health" -Method Get -TimeoutSec 10
    if ($health.status -ne 'UP') { throw "网关健康状态=$($health.status)" }
} catch {
    "[$(& $stamp)] FAIL 网关不可用（$BaseUrl）：$($_.Exception.Message)" | Tee-Object -FilePath $log
    exit 2
}

try {
    & (Join-Path $PSScriptRoot 'e2e-smoke.ps1') -BaseUrl $BaseUrl -AdminPassword $AdminPassword `
        -ReconcileChannel $ReconcileChannel -ReconcileDate $ReconcileDate -Strict *>&1 |
        Tee-Object -FilePath $log
    "[$(& $stamp)] PASS 严格冒烟通过（日志：$log）" | Tee-Object -FilePath $log -Append
    exit 0
} catch {
    "[$(& $stamp)] FAIL 严格冒烟失败：$($_.Exception.Message)（日志：$log）" | Tee-Object -FilePath $log -Append
    exit 1
}
