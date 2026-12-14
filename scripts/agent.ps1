param(
    [ValidateSet('start', 'test', 'copy-key')]
    [string]$Action = 'start',
    [switch]$SkipModel
)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)

function Get-PlainSecret([Security.SecureString]$Value) {
    return [Net.NetworkCredential]::new('', $Value).Password
}

function Get-MerchantToken {
    if ($env:AGENT_API_KEY) { return $env:AGENT_API_KEY }
    $dir = Join-Path $env:LOCALAPPDATA 'Group5Shop'
    $file = Join-Path $dir 'iter6-token.dpapi'
    if (-not (Test-Path -LiteralPath $file)) {
        if ($Action -ne 'start') { throw '请先运行 run-agent.bat。' }
        [IO.Directory]::CreateDirectory($dir) | Out-Null
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $secret = ConvertTo-SecureString -String ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
        $encoded = ConvertFrom-SecureString -SecureString $secret
        [IO.File]::WriteAllText($file, $encoded)
    }
    $stored = [IO.File]::ReadAllText($file)
    return Get-PlainSecret (ConvertTo-SecureString -String $stored)
}

$env:AGENT_API_KEY = Get-MerchantToken
if ($Action -eq 'copy-key') {
    Set-Clipboard -Value $env:AGENT_API_KEY
    Write-Host '已复制商城接入密钥。只粘贴到老师确认的商家接入页，用完请清除剪贴板。'
    exit 0
}
if ($Action -eq 'start') {
    if (!$env:DEEPSEEK_API_KEY -and !$SkipModel) {
        $modelKey = Read-Host '输入 DeepSeek API Key（隐藏输入，直接回车只测接入层）' -AsSecureString
        if ($modelKey.Length -gt 0) { $env:DEEPSEEK_API_KEY = Get-PlainSecret $modelKey }
    }
    if (!$env:DEEPSEEK_API_KEY) { Write-Host '未配置模型密钥。问答会返回 503，不生成模拟答复。' }
    Write-Host '商城接入密钥与模型密钥相互独立。启动成功后可另开 test-agent.bat。'
    & .\run.bat @args
    exit $LASTEXITCODE
}

$base = 'http://127.0.0.1:8080'
$headers = @{Authorization = 'Bearer ' + $env:AGENT_API_KEY; 'API-Version' = '2026-11-19'}
$doc = Invoke-RestMethod -Uri "$base/.well-known/acp.json" -Headers $headers -TimeoutSec 10
Write-Host "接入成功，协议版本 $($doc.protocol.supported_versions)，问答地址 $($doc.endpoints.agent)"
if ($SkipModel -or $doc.capabilities.services -notcontains 'agent') {
    Write-Host '本次只验证了接入层，未调用 DeepSeek。'
    exit 0
}
Write-Host '以下问题和本次会话历史将发送给 DeepSeek，实际调用可能产生费用。请勿填写敏感信息。'
$id = Read-Host '输入在售商品编号（如 P-1，回车可只问通用售后）'
$session = [guid]::NewGuid().ToString()
$history = @()
while ($true) {
    $question = Read-Host '提问（直接回车退出）'
    if (!$question) { break }
    $headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
    $data = @{session_id=$session; question=$question; context=@{product_id=$id; history=$history}}
    $json = ConvertTo-Json -InputObject $data -Depth 6 -Compress
    try {
        $result = Invoke-RestMethod -Method Post -Uri "$base/api/agent/chat" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json)) -TimeoutSec 12
        Write-Host "商家答复  $($result.answer)"
        $history += @{role='user';content=$question}
        $answer = [string]$result.answer
        $history += @{role='assistant';content=$answer.Substring(0,[Math]::Min(1000,$answer.Length))}
        $history = @($history | Select-Object -Last 12)
    } catch {
        Write-Host "问答失败 $($_.ErrorDetails.Message) $($_.Exception.Message)"
    }
}
