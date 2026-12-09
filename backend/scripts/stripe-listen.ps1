# Stripe 本地 Webhook 转发
# 用法：在 PowerShell 中执行本脚本，保持窗口打开；关闭窗口后本地回调转发失效。
# 说明：API Key 已保存在 Stripe CLI 配置中，无需再次传入；同一台机器重启后 whsec 不变。

$exe = Join-Path $env:LOCALAPPDATA 'stripe-cli\stripe.exe'
if (-not (Test-Path $exe)) {
    Write-Host "Stripe CLI 未找到: $exe" -ForegroundColor Red
    Write-Host "请先安装：winget install Stripe.StripeCLI，或从 https://github.com/stripe/stripe-cli/releases 下载 stripe_*_windows_x86_64.zip"
    exit 1
}

& $exe listen `
    --forward-to "http://127.0.0.1:8080/api/stripe-pay/webhook" `
    --events "checkout.session.completed,checkout.session.async_payment_succeeded,refund.created,refund.updated,charge.refund.updated"
