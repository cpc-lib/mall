# 启动全部可运行后端服务（java -jar，脱离当前会话常驻）
# 用法：powershell -ExecutionPolicy Bypass -File backend/scripts/start-services.ps1
# 可选：-Java <JDK 中 java.exe 路径>
param(
    [string]$Java = 'D:\develop\java\jdk21.0.11_10\bin\java.exe'
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $Java)) {
    throw "未找到 Java 可执行文件: $Java"
}

$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Force $logDir | Out-Null

$svcs = @(
    @{ n = 'mall-user-service'; a = '--local-message.relay-enabled=false' },
    @{ n = 'mall-cart-service'; a = '--local-message.relay-enabled=false' },
    @{ n = 'mall-product-service'; a = '--stock.import.storage=local' },
    @{ n = 'mall-order-service'; a = '--seata.registry.type=file --seata.service.grouplist.default=127.0.0.1:8091' },
    @{ n = 'mall-payment-service'; a = '' },
    @{ n = 'mall-refund-service'; a = '' },
    @{ n = 'mall-bill-service'; a = '' },
    @{ n = 'mall-user-bff'; a = '' },
    @{ n = 'mall-admin-bff'; a = '' },
    @{ n = 'mall-gateway'; a = '' }
)

$javaProcs = Get-CimInstance Win32_Process -Filter "Name='java.exe'"

foreach ($s in $svcs) {
    $jar = Join-Path $root ("{0}\target\{0}-0.0.1-SNAPSHOT.jar" -f $s.n)
    if (-not (Test-Path $jar)) {
        Write-Host ("MISSING {0}，请先执行 mvn package" -f $s.n) -ForegroundColor Yellow
        continue
    }

    $running = $javaProcs | Where-Object { $_.CommandLine -and $_.CommandLine -like "*$jar*" }
    if ($running) {
        $pids = ($running | ForEach-Object { $_.ProcessId }) -join ','
        Write-Host ("SKIP {0} 已在运行 pid={1}" -f $s.n, $pids) -ForegroundColor Yellow
        continue
    }

    $out = Join-Path $logDir ("{0}.out.log" -f $s.n)
    $wd = Join-Path $root $s.n
    $argStr = if ($s.a) { " $($s.a)" } else { '' }
    $inner = "& '$Java' -jar '$jar'$argStr *> '$out'"
    $cmdline = "powershell -NoProfile -ExecutionPolicy Bypass -Command `"$inner`""
    $r = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmdline; CurrentDirectory = $wd }
    Write-Host ("STARTED {0} pid={1}" -f $s.n, $r.ProcessId) -ForegroundColor Green
    Start-Sleep -Milliseconds 300
}

Write-Host '启动完成，可用 /actuator/health 检查各服务状态。' -ForegroundColor Green
