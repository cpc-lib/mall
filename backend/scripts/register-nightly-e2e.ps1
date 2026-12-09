# 注册/删除 Windows 计划任务：每日定时执行 e2e-nightly.ps1（严格端到端冒烟）
# 用法：powershell -ExecutionPolicy Bypass -File backend/scripts/register-nightly-e2e.ps1 -AdminPassword "<管理员密码>"
# 说明：管理员密码写入当前用户环境变量 MALL_ADMIN_PASSWORD（HKCU，仅本机当前用户可见），不写入任务参数。
#       任务使用当前用户身份、仅在用户登录时运行；执行前需保证各后端服务已启动。
param(
    [string]$AdminPassword = '',
    [string]$Time = '02:30',
    [string]$TaskName = 'MallE2E-Nightly',
    [string]$BaseUrl = 'http://localhost:8080',
    [string]$ReconcileChannel = 'STRIPE',
    [switch]$Unregister
)

$ErrorActionPreference = 'Stop'

function Assert-Elevated {
    $principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw '创建/删除计划任务需要管理员权限：请以“管理员身份运行”的 PowerShell 执行本脚本。'
    }
}

Assert-Elevated

if ($Unregister) {
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction Stop
    Write-Host "已删除计划任务 $TaskName" -ForegroundColor Green
    exit 0
}

if ($AdminPassword) {
    [Environment]::SetEnvironmentVariable('MALL_ADMIN_PASSWORD', $AdminPassword, 'User')
    Write-Host '已将管理员密码写入当前用户环境变量 MALL_ADMIN_PASSWORD。' -ForegroundColor Yellow
} elseif (-not [Environment]::GetEnvironmentVariable('MALL_ADMIN_PASSWORD', 'User')) {
    if (-not $env:MALL_ADMIN_PASSWORD) {
        throw '未找到 MALL_ADMIN_PASSWORD：请用 -AdminPassword 传入一次，或先设置该用户环境变量。'
    }
    Write-Host '仅检测到进程级 MALL_ADMIN_PASSWORD，计划任务运行时需改用 -AdminPassword 持久化。' -ForegroundColor Yellow
}

$script = Join-Path $PSScriptRoot 'e2e-nightly.ps1'
if (-not (Test-Path $script)) { throw "未找到脚本：$script" }

$action = New-ScheduledTaskAction -Execute 'powershell.exe' `
    -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$script`" -BaseUrl `"$BaseUrl`" -ReconcileChannel $ReconcileChannel"
$trigger = New-ScheduledTaskTrigger -Daily -At $Time
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -ExecutionTimeLimit (New-TimeSpan -Hours 1)

Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings `
    -Description '电商商城平台夜间端到端冒烟（-Strict）' -Force -ErrorAction Stop | Out-Null

Write-Host "已注册计划任务 $TaskName：每日 $Time 执行，日志见 backend/logs/e2e-nightly-*.log" -ForegroundColor Green
