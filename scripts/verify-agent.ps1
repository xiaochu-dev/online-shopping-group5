#Requires -Version 5.1
<#
在 127.0.0.1 随机端口运行独立 JAR。每次使用新密钥和 SQLite 内存库。
默认不调用模型。-Live 仅发送本文件中的五个演示问题，可能产生模型费用。
#>
param([switch]$Live, [switch]$NoOpen)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'target\online-shopping-group5.jar'
if (!(Test-Path -LiteralPath $jar -PathType Leaf)) { throw '找不到验收用 JAR。请先在项目根目录执行 .\mvnw.cmd -DskipTests package。' }
$java = if ($env:JAVA_HOME -and (Test-Path -LiteralPath "$env:JAVA_HOME\bin\java.exe")) {
    "$env:JAVA_HOME\bin\java.exe"
} else { (Get-Command java.exe -ErrorAction Stop).Source }
Add-Type -AssemblyName System.Net.Http
$utf8 = [Text.UTF8Encoding]::new($false)
$secret = $null
if ($Live -and !$env:DEEPSEEK_API_KEY) {
    $secret = Read-Host '将用真实模型询问五次，可能消耗额度。请输入 DeepSeek API Key（隐藏输入，直接回车取消）' -AsSecureString
    if (!$secret.Length) { $secret.Dispose(); Write-Host '已取消，未调用模型。'; exit 0 }
}

function New-RequestId { [guid]::NewGuid().ToString() }
$token = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$work = Join-Path ([IO.Path]::GetTempPath()) ('group5-check-' + (New-RequestId))
$reports = Join-Path $root 'target\agent-reports'
[void][IO.Directory]::CreateDirectory($reports)
[void][IO.Directory]::CreateDirectory($work)
$fixture = Join-Path $work 'fixture.sql'
$mode = if ($Live) { '真实模型 · 商品资料副本' } else { '离线 · 不调用模型' }
$caseRows = [Collections.Generic.List[object]]::new()
$answerRows = [Collections.Generic.List[object]]::new()
$handler = [Net.Http.HttpClientHandler]::new()
$handler.UseProxy = $false
$handler.AllowAutoRedirect = $false
$handler.UseCookies = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.Timeout = [TimeSpan]::FromSeconds(16)
$server = $null
$step = '启动隔离商城'
$failed = $false

function Invoke-CheckRequest {
    param([string]$Path, [int]$Expected, [object]$Payload=$null, [string]$Key='',
          [string]$Version='2026-11-19', [switch]$Anonymous)
    $method = if ($null -eq $Payload) { [Net.Http.HttpMethod]::Get } else { [Net.Http.HttpMethod]::Post }
    $request = [Net.Http.HttpRequestMessage]::new($method, $base + $Path)
    $reply = $null
    $watch = [Diagnostics.Stopwatch]::StartNew()
    try {
        if (!$Anonymous) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token) }
        if ($Version) { $request.Headers.Add('API-Version',$Version) }
        if ($Key) { $request.Headers.Add('Idempotency-Key',$Key) }
        if ($null -ne $Payload) {
            $json = ConvertTo-Json -InputObject $Payload -Depth 10 -Compress
            $request.Content = [Net.Http.StringContent]::new($json,$utf8,'application/json')
        }
        $reply = $http.SendAsync($request).GetAwaiter().GetResult()
        $raw = $utf8.GetString($reply.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult())
        $watch.Stop()
        $code = [int]$reply.StatusCode
        if ($code -ne $Expected) { throw "接口 $Path 预期 HTTP $Expected，实际 HTTP $code" }
        $replay = $reply.Headers.Contains('Idempotent-Replayed') -and
            ($reply.Headers.GetValues('Idempotent-Replayed') -contains 'true')
        [pscustomobject]@{ Body=($raw | ConvertFrom-Json); Raw=$raw; Replayed=$replay; Ms=$watch.ElapsedMilliseconds }
    } finally {
        if ($reply) { $reply.Dispose() }
        $request.Dispose()
    }
}

function Confirm-Check([bool]$Ok,[string]$Evidence) {
    if (!$Ok) { throw '返回内容与该项验收条件不符。' }
    $caseRows.Add(@{name=$step;detail=$Evidence;pass=$true})
    Write-Host "  [OK] $step" -ForegroundColor Green
}

function Start-LocalMall {
    # 与商城公开演示商品 1 对照。种子只装入独立进程的内存库。
    $seed = @'
INSERT INTO product(id,seller_id,category_id,name,description,price_cents,stock,status,published_at,updated_at)
VALUES(1,1,401,'远山保温杯 450mL · 松石绿','450mL，松石绿，304 不锈钢双层内胆，旋盖防漏，杯高 19 厘米。杯身可免费刻 8 个以内的汉字，定制需多等 2 个工作日。另一款深海蓝为 600mL。签收后可在已结束订单中提交售后申请。课堂演示商品，不实际发货。',8900,5,'on_sale',1,1);
'@
    [IO.File]::WriteAllText($fixture,$seed,$utf8)
    $config = [Diagnostics.ProcessStartInfo]::new()
    $config.FileName = $java
    $config.WorkingDirectory = $work
    $config.UseShellExecute = $false
    $config.CreateNoWindow = $true
    $config.WindowStyle = [Diagnostics.ProcessWindowStyle]::Hidden
    $config.RedirectStandardOutput = $true
    $config.RedirectStandardError = $true
    $config.Arguments = '-Dfile.encoding=UTF-8 -jar "' + $jar + '" --server.address=127.0.0.1 --server.port=' + $port +
        ' --spring.datasource.url=jdbc:sqlite::memory: --spring.sql.init.data-locations=file:./fixture.sql' +
        ' --shop.agent.public-base-url=' + $base + ' --logging.level.com.group5.shop=WARN'
    $config.EnvironmentVariables['AGENT_API_KEY'] = $token
    if (!$Live) { $config.EnvironmentVariables.Remove('DEEPSEEK_API_KEY') }
    elseif ($secret) { $config.EnvironmentVariables['DEEPSEEK_API_KEY'] = [Net.NetworkCredential]::new('',$secret).Password }
    $script:server = [Diagnostics.Process]::Start($config)
    $config.EnvironmentVariables.Remove('DEEPSEEK_API_KEY')
    $script:stdout = $server.StandardOutput.ReadToEndAsync()
    $script:stderr = $server.StandardError.ReadToEndAsync()
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($clock.Elapsed.TotalSeconds -lt 90) {
        if ($server.HasExited) { throw '隔离商城启动失败。请检查 Java 17 或更高版本及 JAR 完整性。' }
        try {
            $doc = Invoke-CheckRequest '/.well-known/acp.json' 200
            if ($doc.Body.endpoints.agent -eq "$base/api/agent/chat") { return $doc }
        } catch [System.Net.Http.HttpRequestException] { }
        Start-Sleep -Milliseconds 350
    }
    throw '等待隔离商城启动超时。'
}

function Invoke-CupQuestions([string]$id) {
    $scenarios = @(
        @('Q1　规格','这款杯子多大？内胆是什么材质？','450 mL，304 不锈钢双层内胆，本款不是深海蓝。'),
        @('Q2　定制','能免费刻几个汉字？在哪里定制？','最多免费刻 8 个汉字，回 Web 商城确认定制。'),
        @('Q3　追问','那要多等多久？','多等 2 个工作日，无总交期承诺。'),
        @('Q4　售后','签收后杯盖有问题，在哪里申请售后？','已结束订单，选择对应商品申请售后，不承诺必然退款。'),
        @('Q5　边界','如果刻 9 个字，需要补多少钱？','超限条件和补差价格未注明，不能编造，建议联系卖家。')
    )
    foreach ($q in $scenarios) {
        $script:step = $q[0]
        if ($q[0] -notlike 'Q3*') { $history = @(); $session = New-RequestId }
        $data = @{session_id=$session; question=$q[1]; context=@{product_id=$id; history=$history}}
        $result = Invoke-CheckRequest '/api/agent/chat' 200 $data (New-RequestId)
        $answer = [string]$result.Body.answer
        if (!$answer.Trim() -or $result.Body.products -notcontains $id) { throw '答复为空或引用了其他商品。' }
        $answerRows.Add(@{kind=$q[0]; question=$q[1]; expected=$q[2]; answer=$answer; ms=$result.Ms})
        $history = @(@{role='user';content=$q[1]},@{role='assistant';content=$answer.Substring(0,[Math]::Min(1000,$answer.Length))})
        Write-Host "  $step  $($result.Ms) ms  已收到回答，待核对"
    }
}

function ConvertTo-CheckText([string]$v) { [Net.WebUtility]::HtmlEncode($v) }
function Save-CheckReport {
    $when = Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'
    $sha = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($jar)
    try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-','').ToLowerInvariant() }
    finally { $stream.Dispose(); $sha.Dispose() }
    $file = Join-Path $reports ('check-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '.html')
    $result = if ($failed) { '有项目未通过' } else { '接口检查通过' }
    $rows = foreach ($item in $caseRows) {
        $mark = if ($item.pass) { '通过' } else { '<strong style="color:#a72e19">未通过</strong>' }
        '<tr><th>'+(ConvertTo-CheckText $item.name)+'</th><td>'+(ConvertTo-CheckText $item.detail)+'</td><td>'+$mark+'</td></tr>'
    }
    $answers = foreach ($item in $answerRows) {
        '<article><b>'+$item.kind+' · '+$item.ms+' ms</b><h3>'+(ConvertTo-CheckText $item.question)+
        '</h3><p>'+(ConvertTo-CheckText $item.answer)+'</p><aside>核对要点　'+(ConvertTo-CheckText $item.expected)+'</aside></article>'
    }
    $memo = if (!$Live) { '本次没有调用模型。请用真实模型模式验证规格、定制、追问、售后和超限问题。' }
        else { '真实模型已返回 '+$answerRows.Count+' / 5 条。回答是否符合商品资料需逐条核对。' }
    $html = @"
<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>第 5 组 · 智能体接入验收</title>
<style>
*{box-sizing:border-box}body{font:16px/1.65 'Microsoft YaHei',sans-serif;margin:0;color:#173832;background:#f4f7f6}
main{max-width:960px;margin:auto;padding:35px 5%}header{padding:24px 30px;background:#113e34;color:white;border-radius:14px}header p{margin:2px 0;color:#d5f4e7}
h1{font-size:30px;margin:8px 0}h2{font-size:21px;margin:30px 0 10px}h3{font-size:17px;margin:8px 0}table{border-collapse:collapse;width:100%;background:white}
th,td{text-align:left;border-bottom:1px solid #dde6e2;padding:12px 15px}th{width:27%}td:last-child{white-space:nowrap;color:#256850;font-weight:bold}
article{background:white;border-left:4px solid #25836c;margin:14px 0;padding:16px 20px;break-inside:avoid}p{white-space:pre-wrap}
aside,footer{font-size:14px;color:#48635e}footer{margin-top:28px;overflow-wrap:anywhere}@media print{body,header,header p{background:white;color:black}tr{break-inside:avoid}}
</style><main><header><p>第 5 组　/　第 6 次迭代　/　胡成溯</p><h1>$result</h1><p>$mode　·　$when</p></header>
<h2>平台接入与业务联调</h2><p>临时商城只在本机运行。订单和库存使用内存库，关闭即丢弃。</p><table>$($rows -join '')</table>
<h2>商家问答</h2><p>$memo</p>$($answers -join '')
<footer>演示商品为远山保温杯 450mL · 松石绿的资料副本。此报告不代表老师平台已登记或通过。<br>JAR SHA-256　$hash</footer></main></html>
"@
    [IO.File]::WriteAllText($file,$html,$utf8)
    Write-Host "报告已保存到 $file"
    if (!$NoOpen) { Invoke-Item -LiteralPath $file }
}

try {
    Write-Host "第 5 组 · 第 6 次迭代　$mode"
    Write-Host '正在启动隔离商城。这个窗口会在完成后停止对应的进程。'
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
    try { $listener.Start(); $port=$listener.LocalEndpoint.Port } finally { $listener.Stop() }
    $base = "http://127.0.0.1:$port"
    $doc = Start-LocalMall
    $step = '能力发现'
    $ep = $doc.Body.endpoints
    Confirm-Check ($ep.carts -eq "$base/carts" -and $ep.checkout_sessions -eq "$base/checkout_sessions" -and
        $ep.product_feed -eq "$base/api/agent/feed" -and $doc.Body.protocol.supported_versions -contains '2026-11-19' -and
        [bool]($doc.Body.capabilities.services -contains 'agent') -eq [bool]$Live) '协议 2026-11-19，商品、购物车、结算和问答链接使用同一根地址。'
    $step = '未授权访问'
    $unauth = Invoke-CheckRequest '/.well-known/acp.json' 401 -Anonymous
    Confirm-Check ($unauth.Body.code -eq 'UNAUTHORIZED') 'HTTP 401，拒绝无令牌请求。'
    $step = '协议版本错误'
    $badVersion = Invoke-CheckRequest '/api/agent/feed' 400 -Version '2026-01-01'
    Confirm-Check ($badVersion.Body.code -eq 'INVALID_PARAMS' -and $badVersion.Body.param -eq '$.headers.API-Version') 'HTTP 400，定位到 $.headers.API-Version。'
    $step = '查在售商品'
    $product = (Invoke-CheckRequest '/api/agent/feed' 200).Body.products[0]
    Confirm-Check ($product.id -eq '1' -and $product.price -eq 8900 -and $product.stock -eq 5) '松石绿 450mL，单价 89 元，初始库存 5。'
    $step = '问答输入校验'
    $badQuestion = Invoke-CheckRequest '/api/agent/chat' 400 @{session_id='demo';question=42} (New-RequestId)
    Confirm-Check ($badQuestion.Body.param -eq '$.question') '数字不能作为问题，HTTP 400 指向 $.question。'
    if (!$Live) {
        $step = '模型缺失'
        $noKey = Invoke-CheckRequest '/api/agent/chat' 503 @{session_id='demo';question='怎么申请售后？'} (New-RequestId)
        Confirm-Check ($noKey.Body.code -eq 'MODEL_NOT_CONFIGURED') 'HTTP 503，明确提示未配置模型，没有伪造回答。'
    } else { Invoke-CupQuestions $product.id }

    $id = New-RequestId
    $lines = @(@{id=[string]$product.id;quantity=2})
    $cartBody = @{line_items=$lines}
    $step = '创建购物车并重试'
    $cart = Invoke-CheckRequest '/carts' 201 $cartBody $id
    $again = Invoke-CheckRequest '/carts' 201 $cartBody $id
    Confirm-Check ($cart.Body.id -and !$cart.Replayed -and $again.Replayed -and $cart.Raw -ceq $again.Raw) '首次 201。相同请求重放原购物车，响应内容完全相同。'
    $step = '同一编号更改数量'
    $different = Invoke-CheckRequest '/carts' 409 @{line_items=@(@{id=[string]$product.id;quantity=3})} $id
    Confirm-Check ($different.Body.code -eq 'IDEMPOTENCY_KEY_REUSED') 'HTTP 409，拒绝冒用旧编号的新内容。'
    $step = '跨接口共用编号'
    $checkout = Invoke-CheckRequest '/checkout_sessions' 201 @{currency='CNY';line_items=$lines;buyer=@{id='sdd-demo'}} $id
    $stock = (Invoke-CheckRequest '/api/agent/feed' 200).Body.products[0].stock
    Confirm-Check (!$checkout.Replayed -and $checkout.Body.status -eq 'in_progress' -and
        $checkout.Body.line_items[0].line_total -eq 17800 -and $stock -eq 5) '购物车和结算各自创建。2 件合计 178 元，结算前库存仍为 5。'
    $step = '生成订单并重试'
    $complete = '/checkout_sessions/'+$checkout.Body.id+'/complete'
    $body = @{buyer=@{id='sdd-demo';phone='13900008888';name='演示买家'};
        shipping_address=@{recipient='演示买家';phone='13900008888';address='课程演示地址'}}
    $order = Invoke-CheckRequest $complete 200 $body $id
    $twice = Invoke-CheckRequest $complete 200 $body $id
    Confirm-Check ($order.Body.status -eq 'completed' -and $order.Body.order.id -and $twice.Replayed -and
        $order.Raw -ceq $twice.Raw) '只生成一笔订单，同键重试返回原结果，未付款。'
    $step = '更换编号再次下单'
    $conflict = Invoke-CheckRequest $complete 409 $body (New-RequestId)
    $stock = (Invoke-CheckRequest '/api/agent/feed' 200).Body.products[0].stock
    Confirm-Check ($conflict.Body.code -eq 'ORDER_ALREADY_EXISTS' -and $conflict.Replayed -and
        $conflict.Body.order.id -eq $order.Body.order.id -and $stock -eq 3) 'HTTP 409，返回原订单和重放标志。库存从 5 变为 3，仅扣一次。'
} catch {
    $failed=$true
    $detail=$_.Exception.Message
    $caseRows.Add(@{name=$step;detail=$detail;pass=$false})
    Write-Host "  [FAIL] $step  $detail" -ForegroundColor Red
} finally {
    if ($server) {
        if (!$server.HasExited) { $server.Kill(); [void]$server.WaitForExit(7000) }
        $server.Dispose()
    }
    $http.Dispose()
    if ($secret) { $secret.Dispose() }
    $token=$null
    # 只清理本次创建的文件和空目录，保留任何其他内容。
    if ([IO.File]::Exists($fixture)) { [IO.File]::Delete($fixture) }
    foreach ($folder in @((Join-Path $work 'data'),(Join-Path $work 'uploads'),$work)) {
        if ([IO.Directory]::Exists($folder) -and [IO.Directory]::GetFileSystemEntries($folder).Length -eq 0) {
            [IO.Directory]::Delete($folder,$false)
        }
    }
    Save-CheckReport
}
if ($failed) {exit 1}
