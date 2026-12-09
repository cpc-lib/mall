# 初始化数据库集成测试专用 schema（默认 MALL_IT）并执行 schema.sql。
# 仅作用于独立 schema，拒绝 SYSDBA；可重复执行（schema.sql 本身为破坏性重建）。
# 用法：powershell -ExecutionPolicy Bypass -File backend/scripts/init-it-db.ps1
param(
    [string]$Container = 'payment-demo-dm8',
    [string]$Schema = 'MALL_IT',
    [string]$SysdbaUser = 'SYSDBA',
    [string]$SysdbaPassword = $env:DM_SYSDBA_PWD,
    [string]$Server = '127.0.0.1:5236'
)

$ErrorActionPreference = 'Stop'

if ($Schema -notmatch '^[A-Za-z][A-Za-z0-9_]{0,29}$') {
    throw "schema 名称非法：$Schema"
}
if ($Schema.ToUpperInvariant() -eq 'SYSDBA') {
    throw '拒绝在 SYSDBA schema 上执行破坏性初始化'
}
if (-not $SysdbaPassword) {
    throw '请设置环境变量 DM_SYSDBA_PWD，或传入 -SysdbaPassword'
}

$running = & docker inspect -f '{{.State.Running}}' $Container 2>$null
if ($running -ne 'true') {
    throw "DM8 容器未运行：$Container"
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) ('dm8-it-init-' + [guid]::NewGuid() + '.sh')
$content = @'
#!/bin/sh
set -e
cd /home/dmdba/dmdbms/bin || exit 1
LOGON="${DM_USER}/\"${DM_PWD}\"@${DM_SERVER}"

# 创建 schema（已存在时忽略错误），随后用 SET SCHEMA 验证目标 schema 真实可用，
# 避免 schema 创建失败时后续 DROP/CREATE 误落到默认 SYSDBA schema。
./disql -S "$LOGON" -e "CREATE SCHEMA ${DM_SCHEMA} AUTHORIZATION ${DM_USER};" >/dev/null 2>&1 || true
check=$(./disql -S "$LOGON" -e "SET SCHEMA ${DM_SCHEMA};" 2>&1) || true
if printf '%s' "$check" | grep -qE 'has error|\[-[0-9]+\]'; then
  echo "schema ${DM_SCHEMA} 不可用，终止初始化" >&2
  printf '%s\n' "$check" >&2
  exit 1
fi

# schema.sql 带 UTF-8 BOM，拼接到非首行后会让 disql 把 BOM 当作语句内容，先去掉 3 字节 BOM。
# `-- @@schema` / `-- @@seed` 标记同样是整行注释，会被下面的 grep 过滤；因此所有对象落到 MALL_IT 单 schema。
tail -c +4 /dm8-init/schema.sql > /tmp/it-schema-nobom.sql
{
  echo "SET DEFINE OFF"
  echo "SET SCHEMA ${DM_SCHEMA};"
  grep -v -e '^[[:space:]]*--' -e '^[[:space:]]*@@' -e '^[[:space:]]*$' /tmp/it-schema-nobom.sql
} > /tmp/it-schema.sql
rm -f /tmp/it-schema-nobom.sql

out=$(./disql -S "$LOGON" "\`/tmp/it-schema.sql" 2>&1)
rc=$?
printf '%s\n' "$out"
rm -f /tmp/it-schema.sql
if [ "$rc" -ne 0 ] || printf '%s' "$out" | grep -qE 'has error|\[-[0-9]+\]'; then
  exit 1
fi
'@
[IO.File]::WriteAllText($tmp, ($content -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))

try {
    & docker cp $tmp "${Container}:/tmp/dm8-it-init.sh"
    if ($LASTEXITCODE -ne 0) {
        throw '复制初始化脚本到容器失败'
    }

    $execArgs = @(
        'exec',
        '-e', 'LANG=en_US.utf8',
        '-e', 'LC_ALL=en_US.utf8',
        '-e', "DM_USER=$SysdbaUser",
        '-e', "DM_PWD=$SysdbaPassword",
        '-e', "DM_SCHEMA=$Schema",
        '-e', "DM_SERVER=$Server",
        $Container,
        'sh', '/tmp/dm8-it-init.sh'
    )
    & docker @execArgs
    if ($LASTEXITCODE -ne 0) {
        throw 'schema 初始化失败，请检查上方 disql 输出'
    }
}
finally {
    & docker exec $Container rm -f /tmp/dm8-it-init.sh | Out-Null
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
}

Write-Host "schema $Schema 初始化完成。" -ForegroundColor Green
