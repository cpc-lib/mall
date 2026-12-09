# 创建 DM8 多 schema 应用账号（每个限界上下文一个用户，schema 名与用户名一致）。
# 仅创建用户并授予 RESOURCE；建表/数据由 init-dm8-sql.sh 或迁移脚本完成。
# 可重复执行：用户已存在时只补授权，不修改密码。
# 用法：
#   $env:DM_SYSDBA_PWD='<sysdba密码>'; $env:DM_APP_PASSWORD='<应用账号密码>'
#   powershell -ExecutionPolicy Bypass -File backend/scripts/init-dm8-users.ps1
param(
    [string]$Container = 'payment-demo-dm8',
    [string]$SysdbaUser = 'SYSDBA',
    [string]$SysdbaPassword = $env:DM_SYSDBA_PWD,
    [string]$Server = '127.0.0.1:5236',
    [string]$Password = $env:DM_APP_PASSWORD,
    [string[]]$Schemas = @('MALL_USER', 'MALL_CART', 'MALL_PRODUCT', 'MALL_ORDER', 'MALL_PAYMENT', 'MALL_REFUND', 'MALL_BILL')
)

$ErrorActionPreference = 'Stop'

if (-not $SysdbaPassword) {
    throw '请设置环境变量 DM_SYSDBA_PWD，或传入 -SysdbaPassword'
}
if (-not $Password) {
    throw '请设置环境变量 DM_APP_PASSWORD，或传入 -Password（不写入仓库）'
}
foreach ($schema in $Schemas) {
    if ($schema -notmatch '^[A-Za-z][A-Za-z0-9_]{0,29}$') {
        throw "schema 名称非法：$schema"
    }
    if ($schema.ToUpperInvariant() -eq 'SYSDBA') {
        throw '应用账号不允许使用 SYSDBA'
    }
}

$running = & docker inspect -f '{{.State.Running}}' $Container 2>$null
if ($running -ne 'true') {
    throw "DM8 容器未运行：$Container"
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) ('dm8-users-' + [guid]::NewGuid() + '.sh')
$content = @'
#!/bin/sh
set -e
cd /home/dmdba/dmdbms/bin || exit 1
LOGON="${DM_USER}/\"${DM_PWD}\"@${DM_SERVER}"

user_exists() {
  ./disql -S "$LOGON" -e "SELECT COUNT(*) AS CNT FROM DBA_USERS WHERE USERNAME='$1';" 2>/dev/null \
    | tr -d '\r' \
    | grep -E '^[[:space:]]*[0-9]+[[:space:]]*$' \
    | head -1 \
    | tr -d ' '
}

for schema in $DM_SCHEMAS; do
  cnt=$(user_exists "$schema")
  if [ "${cnt:-0}" = "0" ]; then
    echo "[init-dm8-users] 创建用户 $schema"
    ./disql -S "$LOGON" -e "CREATE USER ${schema} IDENTIFIED BY \"${DM_APP_PWD}\";"
  else
    echo "[init-dm8-users] 用户已存在：$schema"
  fi
  ./disql -S "$LOGON" -e "GRANT RESOURCE TO ${schema};" >/dev/null

  check=$(./disql -S "$LOGON" -e "SELECT COUNT(*) AS CNT FROM DBA_USERS WHERE USERNAME='${schema}';" 2>&1)
  if ! printf '%s' "$check" | tr -d '\r' | grep -qE '^[[:space:]]*1[[:space:]]*$'; then
    echo "[init-dm8-users] 校验失败：用户 $schema 不存在" >&2
    printf '%s\n' "$check" >&2
    exit 1
  fi
done
'@
[IO.File]::WriteAllText($tmp, ($content -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))

try {
    & docker cp $tmp "${Container}:/tmp/dm8-users.sh"
    if ($LASTEXITCODE -ne 0) {
        throw '复制建号脚本到容器失败'
    }

    $execArgs = @(
        'exec',
        '-e', 'LANG=en_US.utf8',
        '-e', 'LC_ALL=en_US.utf8',
        '-e', "DM_USER=$SysdbaUser",
        '-e', "DM_PWD=$SysdbaPassword",
        '-e', "DM_SERVER=$Server",
        '-e', "DM_APP_PWD=$Password",
        '-e', "DM_SCHEMAS=$($Schemas -join ' ')",
        $Container,
        'sh', '/tmp/dm8-users.sh'
    )
    & docker @execArgs
    if ($LASTEXITCODE -ne 0) {
        throw 'DM8 应用账号创建失败，请检查上方 disql 输出'
    }
}
finally {
    & docker exec $Container rm -f /tmp/dm8-users.sh | Out-Null
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
}

Write-Host "DM8 应用账号就绪：$($Schemas -join ', ')" -ForegroundColor Green
