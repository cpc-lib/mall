<#
.SYNOPSIS
    电商商城平台端到端冒烟回归脚本（PowerShell 5.1+）。
.DESCRIPTION
    基础链路：网关健康检查 → 管理员登录 → 优惠券/秒杀查询 → 销售统计总览与 CQRS 日宽表刷新 →
    多渠道对账支持渠道与自动对账触发。
    传入 -UserToken/-ProductId 后追加交易闭环：领取优惠券 → 加入购物车 → 创建订单 →
    管理员标记支付成功（模拟支付回调，Stripe/PayPal Webhook 需真实渠道签名，默认 SKIP）→
    模拟发货 → 提交退款申请 → 管理员受理退款 → 可选多渠道拉单对账 → 交易后刷新销售统计。
    缺少必要参数时对应步骤打印 [SKIP] 并说明所需参数，不中断脚本。
    运行前请先启动 mall-gateway(8080) 及各领域服务。
.EXAMPLE
    .\e2e-smoke.ps1 -BaseUrl "http://localhost:8080" -AdminUser "admin" -AdminPassword "YourPassword"
.EXAMPLE
    .\e2e-smoke.ps1 -AdminPassword "YourPassword" -UserToken $env:MALL_USER_TOKEN -ProductId 1001 -Quantity 1 -AddressId 1 -CouponTemplateId 1
#>
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$AdminUser = "admin",
    [string]$AdminPassword = $env:MALL_ADMIN_PASSWORD,
    [string]$UserToken = $env:MALL_USER_TOKEN,
    [long]$ProductId = 0,
    [int]$Quantity = 1,
    [long]$AddressId = 0,
    [long]$CouponTemplateId = 0,
    [long]$UserCouponId = 0,
    [string]$PaymentType = "Stripe",
    [string]$ReconcileChannel = "",
    [string]$ReconcileDate = "",
    [switch]$TriggerAutoReconcile
)

$ErrorActionPreference = "Stop"

function Step($name, [scriptblock]$action) {
    Write-Host "[SMOKE] $name ..." -ForegroundColor Cyan
    $res = & $action
    Write-Host "[PASS ] $name" -ForegroundColor Green
    return $res
}

function Skip($name, $reason) {
    Write-Host "[SKIP ] $name - $reason" -ForegroundColor Yellow
}

# 支付成交由订单服务消费 PAYMENT_SUCCEEDED 事件异步推进，发货前轮询订单状态。
function Wait-OrderPaid($orderNo, $headers, $timeoutSec) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/order-info/query-order-status/$orderNo" -Method Get -Headers $headers -TimeoutSec 10
        if ($resp.code -eq 0) { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

Step "1. 网关健康检查" {
    $health = Invoke-RestMethod -Uri "$BaseUrl/actuator/health" -Method Get -TimeoutSec 10
    if ($health.status -ne "UP") { throw "Gateway health status=$($health.status)" }
}

Step "2. 公开商品/领券模板/秒杀活动接口" {
    $null = Invoke-RestMethod -Uri "$BaseUrl/api/coupons/templates" -Method Get -TimeoutSec 10
    $null = Invoke-RestMethod -Uri "$BaseUrl/api/seckill/activities" -Method Get -TimeoutSec 10
}

if (-not $AdminPassword) {
    Write-Host "[SKIP ] 未提供 AdminPassword（可通过 -AdminPassword 或 `$env:MALL_ADMIN_PASSWORD 传入），跳过管理端链路冒烟。" -ForegroundColor Yellow
    exit 0
}

$token = Step "3. 管理员登录获取 Access Token" {
    $body = @{ username = $AdminUser; password = $AdminPassword } | ConvertTo-Json
    $resp = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -ContentType "application/json" -Body $body -TimeoutSec 10
    if ($resp.code -ne 0 -or -not $resp.data.accessToken) {
        throw "登录失败: $($resp | ConvertTo-Json -Compress)"
    }
    return $resp.data.accessToken
}

$headers = @{ Authorization = "Bearer $token" }

Step "4. 销售统计总览（含按渠道×币种构成）" {
    $resp = Invoke-RestMethod -Uri "$BaseUrl/api/admin/order/stats/overview?months=6" -Method Get -Headers $headers -TimeoutSec 15
    if ($resp.code -ne 0) { throw "销售统计总览失败: $($resp.message)" }
}

Step "5. 手动触发 CQRS 销售统计日宽表刷新" {
    $resp = Invoke-RestMethod -Uri "$BaseUrl/api/admin/order/stats/refresh-daily" -Method Post -Headers $headers -TimeoutSec 15
    if ($resp.code -ne 0) { throw "CQRS 日宽表刷新失败: $($resp.message)" }
}

Step "6. 多渠道对账支持渠道查询" {
    $resp = Invoke-RestMethod -Uri "$BaseUrl/api/reconciliation/channels" -Method Get -Headers $headers -TimeoutSec 10
    if ($resp.code -ne 0 -or $resp.data.Count -lt 4) { throw "渠道清单异常" }
}

if ($TriggerAutoReconcile) {
    Step "7. 触发多渠道昨日自动拉单对账" {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/reconciliation/bill/auto-run" -Method Post -Headers $headers -TimeoutSec 60
        if ($resp.code -ne 0) { throw "自动对账失败: $($resp.message)" }
    }
}

$orderNo = $null
$refundNo = $null
$userHeaders = @{ Authorization = "Bearer $UserToken" }

if (-not $UserToken) {
    Skip "8. 领取优惠券" "需要 -UserToken（用户登录后的 Access Token）"
} elseif ($CouponTemplateId -le 0) {
    Skip "8. 领取优惠券" "需要 -CouponTemplateId（可领取券模板 ID）"
} else {
    Step "8. 领取优惠券" {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/coupons/$CouponTemplateId/claim" -Method Post -Headers $userHeaders -TimeoutSec 10
        if ($resp.code -ne 0) { throw "领券失败: $($resp.message)" }
    }
}

if (-not $UserToken -or $ProductId -le 0) {
    Skip "9. 加入购物车" "需要 -UserToken 与 -ProductId（-Quantity 默认 1）"
} else {
    Step "9. 加入购物车" {
        $body = @{ productId = $ProductId; quantity = $Quantity; selected = $true } | ConvertTo-Json
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/cart/item" -Method Post -Headers $userHeaders -ContentType "application/json" -Body $body -TimeoutSec 15
        if ($resp.code -ne 0) { throw "加入购物车失败: $($resp.message)" }
    }
}

if (-not $UserToken -or $ProductId -le 0) {
    Skip "10. 创建订单" "需要 -UserToken 与 -ProductId（下单以购物车已选商品为准）"
} else {
    $orderNo = Step "10. 创建订单（购物车已选商品）" {
        $checkout = @{ paymentType = $PaymentType }
        if ($AddressId -gt 0) { $checkout.addressId = $AddressId }
        if ($UserCouponId -gt 0) { $checkout.userCouponId = $UserCouponId }
        $body = $checkout | ConvertTo-Json
        $clientHeaders = @{ Authorization = "Bearer $UserToken"; "Idempotency-Key" = [guid]::NewGuid().ToString() }
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/checkout/orders" -Method Post -Headers $clientHeaders -ContentType "application/json" -Body $body -TimeoutSec 30
        if ($resp.code -ne 0 -or -not $resp.data.order.orderNo) { throw "下单失败: $($resp | ConvertTo-Json -Compress)" }
        return $resp.data.order.orderNo
    }
}

if (-not $orderNo) {
    Skip "11. 模拟支付回调" "需要步骤 10 成功生成订单号"
} else {
    Write-Host "[NOTE ] Stripe/PayPal Webhook 需真实渠道签名，默认改用管理员线下标记 /api/admin/order/{orderNo}/mark-paid 模拟支付成交。" -ForegroundColor DarkGray
    Step "11. 模拟支付回调（管理员线下标记支付成功）" {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/admin/order/$orderNo/mark-paid" -Method Post -Headers $headers -TimeoutSec 30
        if ($resp.code -ne 0) { throw "标记支付成功失败: $($resp.message)" }
        if (-not (Wait-OrderPaid $orderNo $headers 20)) { throw "订单未在 20s 内推进为已支付：$orderNo" }
    }
}

if (-not $orderNo) {
    Skip "12. 模拟发货" "需要步骤 10 成功生成订单号"
} else {
    Step "12. 模拟发货" {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/admin/order/$orderNo/ship" -Method Post -Headers $headers -TimeoutSec 30
        if ($resp.code -ne 0) { throw "发货失败: $($resp.message)" }
    }
}

if (-not $orderNo) {
    Skip "13. 提交退款申请" "需要步骤 10 成功生成订单号"
} else {
    $refundNo = Step "13. 提交退款申请" {
        $body = @{ orderNo = $orderNo; reason = "端到端冒烟：发货后退款"; refundType = "REFUND_ONLY" } | ConvertTo-Json
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/refund-applies" -Method Post -Headers $userHeaders -ContentType "application/json" -Body $body -TimeoutSec 30
        if ($resp.code -ne 0) { throw "退款申请失败: $($resp.message)" }
        return $resp.data.apply.refundNo
    }
}

if (-not $refundNo) {
    Skip "14. 管理员受理退款" "需要步骤 13 成功生成退款单号"
} else {
    Step "14. 管理员受理退款" {
        $body = @{ remark = "端到端冒烟自动受理"; goodsDisposition = "RECOVERED" } | ConvertTo-Json
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/refund-applies/$refundNo/accept" -Method Post -Headers $headers -ContentType "application/json" -Body $body -TimeoutSec 30
        if ($resp.code -ne 0) { throw "退款受理失败: $($resp.message)" }
    }
}

if (-not $ReconcileChannel -or -not $ReconcileDate) {
    Skip "15. 多渠道拉单对账" "需要 -ReconcileChannel（如 STRIPE/PAYPAL）与 -ReconcileDate（yyyy-MM-dd）；渠道拉单依赖真实凭据与网络"
} else {
    Step "15. 多渠道拉单对账" {
        $body = @{ channelCode = $ReconcileChannel; billDate = $ReconcileDate } | ConvertTo-Json
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/reconciliation/bill/pull" -Method Post -Headers $headers -ContentType "application/json" -Body $body -TimeoutSec 60
        if ($resp.code -ne 0) { throw "渠道拉单对账失败: $($resp.message)" }
    }
}

if (-not $orderNo) {
    Skip "16. 交易后刷新销售统计" "需要交易闭环产生订单"
} else {
    Step "16. 交易后刷新销售统计日宽表" {
        $resp = Invoke-RestMethod -Uri "$BaseUrl/api/admin/order/stats/refresh-daily" -Method Post -Headers $headers -TimeoutSec 15
        if ($resp.code -ne 0) { throw "销售统计刷新失败: $($resp.message)" }
    }
}

Write-Host "`n全部端到端冒烟检查通过！" -ForegroundColor Green
