# 秒杀异步链路端到端验证：Redis 预扣 → MQ 投递 → 异步建单 → 结果轮询 + 业务失败回补。
# 覆盖 ISSUE「秒杀异步链路端到端验证」：成功路径 10 项断言 + 失败回补 8 项断言。
# 运行前提：10 个后端服务已启动，DM8/Redis/RabbitMQ 容器运行中。
# 用法：
#   $env:DM_SYSDBA_PWD='<sysdba密码>'
#   powershell -ExecutionPolicy Bypass -File backend/scripts/seckill-async-verify.ps1
param(
    [string]$BaseUrl = 'http://localhost:8080',
    [string]$AdminUser = 'admin',
    [string]$AdminPassword = 'Admin@123456',
    [string]$SysdbaPassword = $env:DM_SYSDBA_PWD,
    [string]$RedisPassword = 'cpc!23#@',
    [string]$RabbitUser = 'mall',
    [string]$RabbitPassword = 'Cpc2026#@Mq',
    [string]$DmContainer = 'payment-demo-dm8',
    [string]$RedisContainer = 'payment-demo-redis'
)
$ErrorActionPreference = 'Stop'
$script:failures = @()

if (-not $SysdbaPassword) {
    throw '请设置环境变量 DM_SYSDBA_PWD，或传入 -SysdbaPassword（用于校验 MALL_ORDER 落库结果）'
}

function Check($name, [bool]$cond, $detail = '') {
    if ($cond) { Write-Host "PASS $name $detail" -ForegroundColor Green }
    else { Write-Host "FAIL $name $detail" -ForegroundColor Red; $script:failures += $name }
}

function Login($u, $p) {
    $body = @{ username = $u; password = $p } | ConvertTo-Json
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 15
    if ($r.code -ne 0) { throw "登录失败 $u : $($r.message)" }
    return $r.data.accessToken
}

function DmQuery($name, $sql) {
    $tmp = Join-Path $env:TEMP ("dmq-" + [guid]::NewGuid() + '.sql')
    $sh = Join-Path $env:TEMP ("dmq-" + [guid]::NewGuid() + '.sh')
    try {
        [IO.File]::WriteAllText($tmp, "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n$sql`n", (New-Object Text.UTF8Encoding($false)))
        $body = @'
cd /home/dmdba/dmdbms/bin || exit 1
./disql -S "SYSDBA/\"__PWD__\"@127.0.0.1:5236" "\`/tmp/__NAME__.sql"
'@.Replace('__PWD__', $SysdbaPassword).Replace('__NAME__', $name)
        [IO.File]::WriteAllText($sh, ($body -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
        docker cp $tmp "${DmContainer}:/tmp/$name.sql" | Out-Null
        docker cp $sh "${DmContainer}:/tmp/$name.sh" | Out-Null
        $out = docker exec $DmContainer sh "/tmp/$name.sh" 2>&1 | Out-String
        $lines = $out -split "`r?`n" | ForEach-Object { if ($_ -match '^\s*\d+\s+(.*\S)\s*$') { $Matches[1] } }
        return @{ text = $out; values = @($lines) }
    }
    finally {
        docker exec $DmContainer rm -f "/tmp/$name.sql" "/tmp/$name.sh" | Out-Null
        Remove-Item $tmp, $sh -Force -ErrorAction SilentlyContinue
    }
}

function DmScalar($name, $sql) {
    $r = DmQuery $name $sql
    if ($r.values.Count -eq 0) { throw "DM 查询无结果：$sql`n$($r.text)" }
    return $r.values[0]
}

function RedisGet($key) {
    $out = docker exec $RedisContainer redis-cli -a $RedisPassword --no-auth-warning GET $key 2>$null
    return ($out | Out-String).Trim()
}

function RabbitQueueMessages($queue) {
    $pair = "${RabbitUser}:$RabbitPassword"
    $auth = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes($pair))
    $r = Invoke-RestMethod -Uri "http://localhost:15672/api/queues/%2F/$queue" -Headers @{ Authorization = "Basic $auth" } -TimeoutSec 10
    return $r.messages
}

function Wait-Result($headers, $requestId, $timeoutSec = 40) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 800
        try {
            $r = Invoke-RestMethod -Uri "$BaseUrl/api/seckill/order-result/$requestId" -Headers $headers -TimeoutSec 10
            if ($r.code -eq 0 -and $r.data.status -in @('SUCCESS', 'FAILED')) { return $r.data }
        } catch { }
    }
    throw "轮询秒杀结果超时：$requestId"
}

$admin = Login $AdminUser $AdminPassword
$adminH = @{ Authorization = "Bearer $admin" }

$page = Invoke-RestMethod -Uri "$BaseUrl/api/product/page?page=1&size=50" -TimeoutSec 15
$prod = @($page.data.records | Where-Object { $_.stock -gt 0 -and $_.productStatus -eq 'ENABLED' } | Sort-Object price | Select-Object -First 1)
if (-not $prod) { throw '无可售商品' }
Write-Host "商品：id=$($prod.id) price=$($prod.price) stock=$($prod.stock)"

$start = (Get-Date).AddHours(-1).ToString('yyyy-MM-dd HH:mm:ss')
$end = (Get-Date).AddDays(2).ToString('yyyy-MM-dd HH:mm:ss')
$stamp = Get-Date -Format 'HHmmss'

function New-Activity($title, $stock, $limit) {
    $body = @{ title = $title; productId = [long]$prod.id; seckillPrice = 1; seckillStock = $stock; perUserLimit = $limit; startTime = $start; endTime = $end } | ConvertTo-Json
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/admin/seckill" -Method Post -Headers $adminH -ContentType 'application/json' -Body $body -TimeoutSec 20
    if ($r.code -ne 0) { throw "创建秒杀活动失败：$($r.message)" }
    return [long]$r.data.id
}

function Register-User($name) {
    try {
        $reg = @{ username = $name; password = 'Seckill@123' } | ConvertTo-Json
        Invoke-RestMethod -Uri "$BaseUrl/api/auth/register" -Method Post -ContentType 'application/json' -Body $reg -TimeoutSec 15 | Out-Null
    } catch { }
    return Login $name 'Seckill@123'
}

function Place-Seckill($headers, $activityId) {
    $body = @{ quantity = 1; paymentType = 'STRIPE'; receiverName = '异步验证'; receiverPhone = '13800000000'; receiverAddress = '模拟地址-异步秒杀' } | ConvertTo-Json
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/seckill/$activityId/order" -Method Post -Headers $headers -ContentType 'application/json' -Body $body -TimeoutSec 30
    if ($r.code -ne 0) { throw "秒杀下单失败：$($r.message)" }
    return $r.data
}

# ============ 场景 A：异步成功链路 ============
Write-Host "`n== 场景 A：预扣 → 投递 → 异步建单 → 轮询 ==" -ForegroundColor Cyan
$actA = New-Activity "异步秒杀验证A-$stamp" 2 2
$u1 = Register-User "seckill_async_a_$stamp"
$u1H = @{ Authorization = "Bearer $u1" }
$accepted = Place-Seckill $u1H $actA
Check 'A1 异步受理返回 QUEUED' ($accepted.status -eq 'QUEUED') "status=$($accepted.status) requestId=$($accepted.requestId)"
$reqA = $accepted.requestId
$resA = Wait-Result $u1H $reqA
Check 'A2 轮询终态 SUCCESS' ($resA.status -eq 'SUCCESS') "orderNo=$($resA.orderNo) reason=$($resA.reason)"
$orderNo = $resA.orderNo

Check 'A3 订单已落库' ((DmScalar 'a3' "SELECT COUNT(*) FROM MALL_ORDER.T_ORDER_INFO WHERE ORDER_NO='$orderNo';") -eq '1')
Check 'A4 秒杀限购记录 CREATED' ((DmScalar 'a4' "SELECT STATUS FROM MALL_ORDER.T_SECKILL_ORDER WHERE ORDER_NO='$orderNo';") -eq 'CREATED')
Check 'A5 DB 活动配额扣减为 1' ((DmScalar 'a5' "SELECT AVAILABLE_STOCK FROM MALL_ORDER.T_SECKILL_ACTIVITY WHERE ID=$actA;") -eq '1')
Check 'A6 Redis 配额扣减为 1' ((RedisGet "seckill:stock:$actA") -eq '1') "stock=$(RedisGet "seckill:stock:$actA")"
Check 'A7 Redis 结果已回写' ((RedisGet "seckill:order:result:$reqA") -match 'SUCCESS')
Check 'A8 消费者去重已记录 requestId' ((DmScalar 'a8' "SELECT COUNT(*) FROM MALL_ORDER.T_CONSUMER_DEDUPE WHERE CONSUMER='order.seckill-order-create' AND EVENT_ID='$reqA';") -eq '1')
Check 'A9 建单队列已消费为空' ((RabbitQueueMessages 'seckill.order.create.queue') -eq 0)
Check 'A10 失败队列为空' ((RabbitQueueMessages 'seckill.order.create.failure.queue') -eq 0)

# ============ 场景 B：异步建单业务失败回补 ============
Write-Host "`n== 场景 B：DB 配额耗尽导致建单失败 → FAILED + Redis 回补 ==" -ForegroundColor Cyan
$actB = New-Activity "异步秒杀验证B-$stamp" 1 1
# 制造 DB 与 Redis 不一致：Redis 已预热 1，DB 可用配额置 0，消费者将在 DB 校验处业务拒绝。
DmQuery 'b0' "UPDATE MALL_ORDER.T_SECKILL_ACTIVITY SET AVAILABLE_STOCK=0 WHERE ID=$actB;`nCOMMIT;" | Out-Null
$u2 = Register-User "seckill_async_b_$stamp"
$u2H = @{ Authorization = "Bearer $u2" }
$acceptedB = Place-Seckill $u2H $actB
Check 'B1 Redis 预扣成功仍受理 QUEUED' ($acceptedB.status -eq 'QUEUED') "requestId=$($acceptedB.requestId)"
$reqB = $acceptedB.requestId
$resB = Wait-Result $u2H $reqB
Check 'B2 轮询终态 FAILED' ($resB.status -eq 'FAILED') "reason=$($resB.reason)"
$reasonText = if ($resB.reason) { [Text.Encoding]::UTF8.GetString([Text.Encoding]::GetEncoding(28591).GetBytes($resB.reason)) } else { '' }
Check 'B3 失败原因包含库存不足' ($reasonText -match '库存不足') "reason=$reasonText"
Check 'B4 Redis 配额已回补为 1' ((RedisGet "seckill:stock:$actB") -eq '1') "stock=$(RedisGet "seckill:stock:$actB")"
Check 'B5 未生成秒杀订单记录' ((DmScalar 'b5' "SELECT COUNT(*) FROM MALL_ORDER.T_SECKILL_ORDER WHERE ACTIVITY_ID=$actB;") -eq '0')
Check 'B6 DB 活动配额仍为 0（未二次回补）' ((DmScalar 'b6' "SELECT AVAILABLE_STOCK FROM MALL_ORDER.T_SECKILL_ACTIVITY WHERE ID=$actB;") -eq '0')
Check 'B7 业务失败也记录去重（防重复回补）' ((DmScalar 'b7' "SELECT COUNT(*) FROM MALL_ORDER.T_CONSUMER_DEDUPE WHERE CONSUMER='order.seckill-order-create' AND EVENT_ID='$reqB';") -eq '1')
Check 'B8 失败队列仍为空（业务拒绝非系统异常）' ((RabbitQueueMessages 'seckill.order.create.failure.queue') -eq 0)

# 清理：停用验证活动，避免后续用户误拍。
Invoke-RestMethod -Uri "$BaseUrl/api/admin/seckill/$actA/status?status=DISABLED" -Method Put -Headers $adminH -TimeoutSec 10 | Out-Null
Invoke-RestMethod -Uri "$BaseUrl/api/admin/seckill/$actB/status?status=DISABLED" -Method Put -Headers $adminH -TimeoutSec 10 | Out-Null

Write-Host "`n== 汇总 ==" -ForegroundColor Cyan
if ($script:failures.Count -eq 0) { Write-Host '全部通过' -ForegroundColor Green; exit 0 }
Write-Host "失败项：$($script:failures -join ', ')" -ForegroundColor Red
exit 1
