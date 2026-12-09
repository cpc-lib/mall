# DM8 同实例多 schema 迁移与演练脚本（SYSDBA → MALL_USER/CART/PRODUCT/ORDER/PAYMENT/REFUND/BILL）。
# 可重复执行：结构按 schema.sql 重建目标 schema 对象（破坏目标 schema），数据按表全量复制。
# 前提：已停止后端领域服务；已备份或接受目标 schema 重建风险。
# 用法：
#   $env:DM_SYSDBA_PWD='<sysdba密码>'; $env:DM_APP_PASSWORD='<应用账号密码>'
#   powershell -ExecutionPolicy Bypass -File backend/scripts/migrate-dm8-multischema.ps1
param(
    [string]$Container = 'payment-demo-dm8',
    [string]$SysdbaUser = 'SYSDBA',
    [string]$SysdbaPassword = $env:DM_SYSDBA_PWD,
    [string]$Server = '127.0.0.1:5236',
    [string]$AppPassword = $env:DM_APP_PASSWORD,
    [switch]$SkipBackup,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

if (-not $SysdbaPassword) {
    throw '请设置环境变量 DM_SYSDBA_PWD，或传入 -SysdbaPassword'
}
if (-not $AppPassword) {
    throw '请设置环境变量 DM_APP_PASSWORD，或传入 -AppPassword'
}

$running = & docker inspect -f '{{.State.Running}}' $Container 2>$null
if ($running -ne 'true') {
    throw "DM8 容器未运行：$Container"
}

# 停服检查：领域服务持有数据源，迁移期间必须断开，否则复制结果与运行期写入不一致。
if (-not $Force) {
    $live = Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
        Where-Object { $_.CommandLine -and $_.CommandLine -match 'mall-[a-z]+-service\\target\\mall-[a-z]+-service-.*\.jar' }
    if ($live) {
        throw "仍有领域服务运行（pid=$($live.ProcessId -join ',')），请先执行 backend/scripts/stop-services.ps1"
    }
}

$logDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'logs'
New-Item -ItemType Directory -Force $logDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$reportPath = Join-Path $logDir "dm8-multischema-migration-$stamp.log"
$report = New-Object System.Collections.Generic.List[string]

function Log([string]$msg) {
    Write-Host $msg
    $report.Add($msg)
}

# 容器内执行一段 sh 脚本。
function Invoke-ContainerShell([string]$name, [string]$body) {
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("dm8-mig-" + [guid]::NewGuid() + ".sh")
    [IO.File]::WriteAllText($tmp, ($body -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
    $remote = "/tmp/$name.sh"
    try {
        & docker cp $tmp "${Container}:$remote" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "复制 $name 脚本到容器失败" }
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            $out = & docker exec -e 'LANG=en_US.utf8' -e 'LC_ALL=en_US.utf8' `
                -e "DM_USER=$SysdbaUser" -e "DM_PWD=$SysdbaPassword" -e "DM_SERVER=$Server" `
                $Container sh $remote 2>&1
            $code = $LASTEXITCODE
        }
        finally {
            $ErrorActionPreference = $prevEap
        }
        $text = ($out | Out-String)
        if ($code -ne 0 -or $text -match 'has error|\[-[0-9]+\]') {
            Write-Host $text -ForegroundColor Red
            throw "$name 执行失败"
        }
        return $text
    }
    finally {
        & docker exec $Container rm -f $remote | Out-Null
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    }
}

# 执行容器内 SQL 文件（生成 SQL 文本 → docker cp → disql）。
function Invoke-SqlFile([string]$name, [string]$sql) {
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("dm8-$name-" + [guid]::NewGuid() + ".sql")
    [IO.File]::WriteAllText($tmp, ($sql -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
    $remote = "/tmp/$name.sql"
    try {
        & docker cp $tmp "${Container}:$remote" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "复制 $name SQL 到容器失败" }
        $body = @'
cd /home/dmdba/dmdbms/bin || exit 1
LOGON="${DM_USER}/\"${DM_PWD}\"@${DM_SERVER}"
./disql -S "$LOGON" "\`/tmp/__NAME__.sql"
'@.Replace('__NAME__', $name)
        return (Invoke-ContainerShell $name $body)
    }
    finally {
        & docker exec $Container rm -f $remote | Out-Null
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    }
}

# 从 disql 输出中剥离行号，返回有效行。
function Get-ResultLines([string]$text) {
    $text -split "`r?`n" |
        ForEach-Object { if ($_ -match '^\s*\d+\s+(.*\S)\s*$') { $Matches[1] } } |
        Where-Object { $_ -and $_ -notmatch '^(used time|Execute id)' }
}

$tableMap = [ordered]@{
    'MALL_USER'    = @('t_user', 't_password_reset_request', 't_region', 't_shipping_address')
    'MALL_CART'    = @('t_cart_item')
    'MALL_PRODUCT' = @('t_product_spu', 't_product_spu_attr', 't_product_spec_group', 't_product_spec_value',
        't_product', 't_inventory_reservation', 't_inventory_transaction', 't_stock_import')
    'MALL_ORDER'   = @('t_order_info', 't_order_item', 't_order_shipment', 't_order_request',
        't_coupon_template', 't_user_coupon', 't_coupon_notification', 't_seckill_activity',
        't_seckill_order', 't_sales_daily_stat', 't_product_sales_daily_stat', 'seata_state_machine_def')
    'MALL_PAYMENT' = @('t_payment_channel', 't_payment_app', 't_payment_info', 't_payment_order', 't_payment_deal')
    'MALL_REFUND'  = @('t_refund_info', 't_refund_order', 't_refund_item')
    'MALL_BILL'    = @('t_bill_import', 't_bill_record', 't_bill_reconcile_discrepancy', 't_payout', 't_payout_reconcile_discrepancy')
}

Log "== DM8 多 schema 迁移开始 $stamp =="
Log "容器：$Container  实例：$Server"

# 源库实际存在的表：缺失表跳过复制（目标 schema 由 schema.sql 建成空表并记录）。
$definedTables = @()
foreach ($schema in $tableMap.Keys) {
    foreach ($table in $tableMap[$schema]) { $definedTables += $table.ToUpperInvariant() }
}
$existsSql = "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n"
$existsSql += "SELECT TABLE_NAME FROM ALL_TABLES WHERE OWNER='SYSDBA' AND TABLE_NAME IN ($(($definedTables | ForEach-Object { "'$_'" }) -join ','));`n"
$existsOut = Invoke-SqlFile 'dm8-mig-exists' $existsSql
$existsSet = @{}
foreach ($line in (Get-ResultLines $existsOut)) { $existsSet[$line.Trim().ToUpperInvariant()] = $true }
$missing = @()
foreach ($schema in @($tableMap.Keys)) {
    $kept = @()
    foreach ($table in $tableMap[$schema]) {
        if ($existsSet.ContainsKey($table.ToUpperInvariant())) { $kept += $table }
        else { $missing += "$schema.$($table.ToUpperInvariant())" }
    }
    $tableMap[$schema] = $kept
}
if ($missing.Count -gt 0) {
    Log "源库缺失表（跳过复制，目标 schema 留空）：$($missing -join ', ')"
}

# 0. 备份（dexp 逻辑导出，落在容器 /tmp 后复制到 backend/logs）。
if (-not $SkipBackup) {
    Log '-- 备份 SYSDBA（dexp FULL=Y）'
    $backupName = "dm8-sysdba-$stamp.dmp"
    $body = @'
cd /home/dmdba/dmdbms/bin || exit 1
LOGON="${DM_USER}/\"${DM_PWD}\"@${DM_SERVER}"
./dexp USERID="$LOGON" FILE=/tmp/__DMP__ LOG=/tmp/__DMP__.log FULL=Y
'@.Replace('__DMP__', $backupName)
    Invoke-ContainerShell 'dm8-backup' $body | Out-Null
    & docker cp "${Container}:/tmp/$backupName" (Join-Path $logDir $backupName) | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '备份文件复制失败' }
    & docker exec $Container rm -f "/tmp/$backupName" "/tmp/$backupName.log" | Out-Null
    Log "备份已保存：$(Join-Path $logDir $backupName)"
}
else {
    Log '-- 跳过备份（-SkipBackup）'
}

# 1. 预检：源表行数。
Log '-- 预检：SYSDBA 源表行数'
$preSql = "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n"
foreach ($schema in $tableMap.Keys) {
    foreach ($table in $tableMap[$schema]) {
        $t = $table.ToUpperInvariant()
        $preSql += "SELECT '$t|' || COUNT(*) FROM SYSDBA.$t;`n"
    }
}
$preOut = Invoke-SqlFile 'dm8-mig-precheck' $preSql
$preCounts = @{}
foreach ($line in (Get-ResultLines $preOut)) {
    $parts = $line.Split('|')
    if ($parts.Count -eq 2) { $preCounts[$parts[0]] = [long]$parts[1] }
}
Log "源表：$($preCounts.Count) 张，合计 $((($preCounts.Values | Measure-Object -Sum).Sum)) 行"

# 2. 创建应用用户（schema）。
Log '-- 创建应用账号/schema'
& (Join-Path $PSScriptRoot 'init-dm8-users.ps1') -Container $Container -SysdbaUser $SysdbaUser `
    -SysdbaPassword $SysdbaPassword -Server $Server -Password $AppPassword

# 3. 结构：执行 schema.sql，跳过 @@seed 区间，按 @@schema 切换 SET SCHEMA。
Log '-- 建立目标 schema 结构（跳过种子数据）'
$structBody = @'
cd /home/dmdba/dmdbms/bin || exit 1
LOGON="${DM_USER}/\"${DM_PWD}\"@${DM_SERVER}"
tail -c +4 /dm8-init/schema.sql > /tmp/mig-schema-nobom.sql
{
  echo "SET DEFINE OFF"
  # 跳过 @@seed 区间；跳过 SYSDBA 分组（Seata TC 三表 + 遗留清理不得在迁移中 DROP）。
  awk '
    /^[[:space:]]*--[[:space:]]*@@seed[[:space:]]+start/ {seed=1; next}
    /^[[:space:]]*--[[:space:]]*@@seed[[:space:]]+end/ {seed=0; next}
    /^[[:space:]]*--[[:space:]]*@@schema[[:space:]]+/ {
      name=$0; sub(/^[[:space:]]*--[[:space:]]*@@schema[[:space:]]+/, "", name); sub(/[[:space:]].*$/, "", name)
      if (name == "SYSDBA") { sy=1 } else { sy=0; print "SET SCHEMA " name ";" }
      next
    }
    !seed && !sy { print }
  ' /tmp/mig-schema-nobom.sql | grep -v -e '^[[:space:]]*--' -e '^[[:space:]]*$'
} > /tmp/mig-schema.sql
rm -f /tmp/mig-schema-nobom.sql
./disql -S "$LOGON" "\`/tmp/mig-schema.sql"
rc=$?
rm -f /tmp/mig-schema.sql
exit $rc
'@
Invoke-ContainerShell 'dm8-mig-structure' $structBody | Out-Null
Log '目标 schema 结构已重建'

# 4. 元数据：读取源表列名（用于保留 IDENTITY 主键的全量复制）。
Log '-- 读取列元数据'
$allTables = @()
foreach ($schema in $tableMap.Keys) {
    foreach ($table in $tableMap[$schema]) { $allTables += $table.ToUpperInvariant() }
}
$inList = ($allTables | ForEach-Object { "'$_'" }) -join ','
$metaSql = "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n"
$metaSql += "SELECT TABLE_NAME || '|' || COLUMN_NAME FROM ALL_TAB_COLUMNS WHERE OWNER='SYSDBA' AND TABLE_NAME IN ($inList) ORDER BY TABLE_NAME, COLUMN_ID;`n"
$metaOut = Invoke-SqlFile 'dm8-mig-meta' $metaSql
$columns = @{}
foreach ($line in (Get-ResultLines $metaOut)) {
    $idx = $line.IndexOf('|')
    if ($idx -le 0) { continue }
    $t = $line.Substring(0, $idx)
    $c = $line.Substring($idx + 1)
    if (-not $columns.ContainsKey($t)) { $columns[$t] = New-Object System.Collections.Generic.List[string] }
    $columns[$t].Add($c)
}

# 5. 数据复制：IDENTITY 表显式插入主键；seata_state_machine_def 无 IDENTITY。
Log '-- 复制业务数据'
$copySql = "SET DEFINE OFF`n"
foreach ($schema in $tableMap.Keys) {
    foreach ($table in $tableMap[$schema]) {
        $t = $table.ToUpperInvariant()
        if (-not $columns.ContainsKey($t)) { throw "缺少列元数据：$t" }
        $cols = ($columns[$t] -join ', ')
        $target = "$schema.$t"
        if ($t -ne 'SEATA_STATE_MACHINE_DEF') {
            $copySql += "SET IDENTITY_INSERT $target ON;`n"
        }
        $copySql += "INSERT INTO $target ($cols) SELECT $cols FROM SYSDBA.$t;`n"
        if ($t -ne 'SEATA_STATE_MACHINE_DEF') {
            $copySql += "SET IDENTITY_INSERT $target OFF;`n"
        }
    }
}
$copySql += "COMMIT;`n"
Invoke-SqlFile 'dm8-mig-copy' $copySql | Out-Null
Log '业务数据复制完成'

# 6. 校验：行数、库存四桶、支付成交唯一、退款不超付、IDENTITY 自增。
Log '-- 校验'
$verifySql = "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n"
foreach ($schema in $tableMap.Keys) {
    foreach ($table in $tableMap[$schema]) {
        $t = $table.ToUpperInvariant()
        $verifySql += "SELECT 'ROW|$t|' || (SELECT COUNT(*) FROM SYSDBA.$t) || '|' || (SELECT COUNT(*) FROM $schema.$t) FROM DUAL;`n"
    }
}
$verifySql += "SELECT 'INV|' || (SELECT NVL(SUM(available_stock+locked_stock+sold_stock+lost_stock),0) FROM SYSDBA.T_PRODUCT) || '|' || (SELECT NVL(SUM(available_stock+locked_stock+sold_stock+lost_stock),0) FROM MALL_PRODUCT.T_PRODUCT) FROM DUAL;`n"
$verifySql += "SELECT 'DEAL_PAYMENT_NO_DUP|' || COUNT(*) FROM (SELECT payment_no FROM MALL_PAYMENT.T_PAYMENT_DEAL GROUP BY payment_no HAVING COUNT(*) > 1) t;`n"
$verifySql += "SELECT 'DEAL_ORDER_NO_DUP|' || COUNT(*) FROM (SELECT order_no FROM MALL_PAYMENT.T_PAYMENT_DEAL GROUP BY order_no HAVING COUNT(*) > 1) t;`n"
$verifySql += "SELECT 'REFUND_OVER_PAID|' || COUNT(*) FROM (SELECT o.order_no FROM MALL_ORDER.T_ORDER_INFO o JOIN MALL_REFUND.T_REFUND_ORDER r ON r.order_no = o.order_no WHERE r.status = 'SUCCESS' GROUP BY o.order_no, o.paid_amount HAVING SUM(r.refund_amount) > o.paid_amount) t;`n"
$verifyOut = Invoke-SqlFile 'dm8-mig-verify' $verifySql

$failures = New-Object System.Collections.Generic.List[string]
foreach ($line in (Get-ResultLines $verifyOut)) {
    $p = $line.Split('|')
    switch ($p[0]) {
        'ROW' {
            if ($p[2] -ne $p[3]) { $failures.Add("行数不一致 $($p[1])：源 $($p[2]) / 目标 $($p[3])") }
        }
        'INV' {
            if ($p[1] -ne $p[2]) { $failures.Add("库存四桶总和不一致：源 $($p[1]) / 目标 $($p[2])") }
            else { Log "库存四桶总和一致：$($p[1])" }
        }
        'DEAL_PAYMENT_NO_DUP' { if ($p[1] -ne '0') { $failures.Add("t_payment_deal.payment_no 重复 $($p[1]) 组") } }
        'DEAL_ORDER_NO_DUP' { if ($p[1] -ne '0') { $failures.Add("t_payment_deal.order_no 重复 $($p[1]) 组") } }
        'REFUND_OVER_PAID' { if ($p[1] -ne '0') { $failures.Add("存在退款金额超过订单已付金额 $($p[1]) 单") } }
    }
}

# IDENTITY 抽查：t_product 克隆一行后删除，确认新主键接续。
$productCount = 0
if ($preCounts.ContainsKey('T_PRODUCT')) { $productCount = $preCounts['T_PRODUCT'] }
if ($productCount -gt 0) {
    $smokeSql = "SET DEFINE OFF`nSET HEADING OFF`nSET PAGESIZE 0`nSET FEEDBACK OFF`n"
    $smokeSql += "SELECT 'BEFORE|' || NVL(MAX(id),0) FROM MALL_PRODUCT.T_PRODUCT;`n"
    $before = (Get-ResultLines (Invoke-SqlFile 'dm8-mig-smoke-before' $smokeSql) | Where-Object { $_ -like 'BEFORE|*' })
    $maxBefore = [long]($before -split '\|')[1]
    $insertSql = @"
SET DEFINE OFF
INSERT INTO MALL_PRODUCT.T_PRODUCT (spu_id, sku_code, title, spec_key, is_default, price, available_stock, locked_stock, product_status)
SELECT spu_id, 'MIG-SMOKE-$stamp', title, 'MIG-SMOKE-$stamp', '0', price, 0, 0, 'DISABLED' FROM MALL_PRODUCT.T_PRODUCT WHERE id = (SELECT MIN(id) FROM MALL_PRODUCT.T_PRODUCT);
SELECT 'NEWID|' || MAX(id) FROM MALL_PRODUCT.T_PRODUCT WHERE sku_code = 'MIG-SMOKE-$stamp';
DELETE FROM MALL_PRODUCT.T_PRODUCT WHERE sku_code = 'MIG-SMOKE-$stamp';
COMMIT;
"@
    $smokeOut = Invoke-SqlFile 'dm8-mig-smoke' $insertSql
    $newLine = Get-ResultLines $smokeOut | Where-Object { $_ -like 'NEWID|*' }
    $newId = [long](($newLine -split '\|')[1])
    if ($newId -le $maxBefore) { $failures.Add("IDENTITY 未接续：t_product 原 max=$maxBefore，新 id=$newId") }
    else { Log "IDENTITY 接续正常：t_product 原 max=$maxBefore，新 id=$newId" }
}

# 7. 报告。
$summary = "迁移表 $($allTables.Count) 张，源数据 $((($preCounts.Values | Measure-Object -Sum).Sum)) 行；校验失败 $($failures.Count) 项"
Log $summary
if ($failures.Count -gt 0) {
    foreach ($f in $failures) { Log "FAIL $f" }
    $report | Out-File -FilePath $reportPath -Encoding UTF8
    throw "迁移校验未通过，详见 $reportPath"
}

$report | Out-File -FilePath $reportPath -Encoding UTF8
Write-Host "迁移完成，报告：$reportPath" -ForegroundColor Green
Write-Host '后续：发布 7 份 Nacos 配置（或使用本地 application.yml 默认值），再执行 backend/scripts/start-services.ps1' -ForegroundColor Green
