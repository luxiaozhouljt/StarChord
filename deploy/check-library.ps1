# Windows PowerShell 5.1+. Read-only. Report classifications, never paths, IPs, bodies or log lines.
[CmdletBinding()]
param([string]$InstallDir, [string]$Domain, [switch]$LibraryOnly)

$ErrorActionPreference = 'Stop'
function Get-LibraryProbe($Client, $Url) {
    try {
        $response = $Client.GetAsync($Url).GetAwaiter().GetResult()
        try {
            $status = [int]$response.StatusCode
            if ($status -ne 200) { return "HTTP_$status" }
            $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if ($Url.EndsWith('/app/')) {
                $body = $body.Replace('\"', '"')
                if ($body -match '"firstTime"\s*:\s*true\b') { return 'SETUP_REQUIRED' }
                if ($body -match '"firstTime"\s*:\s*false\b') { return 'READY' }
            } else {
                $data = $body | ConvertFrom-Json
                if ($Url.EndsWith('/api/client-config')) {
                    if ($data.ok -eq $true -and $data.libraryBaseUrl -eq "https://$Domain") { return 'OK' }
                    return 'CHECK_LIBRARY_URL'
                }
                $reply = $data.'subsonic-response'
                if ($reply.status -eq 'failed' -and $null -ne $reply.error.code) { return 'REACHABLE' }
                if ($reply.status -eq 'ok') { return 'REACHABLE' }
            }
            return 'UNEXPECTED_REPLY'
        } finally { $response.Dispose() }
    } catch { return 'NO_VALID_RESPONSE' }
}

function Get-RelayHint($Root) {
    $hints = foreach ($file in 'frpc.log','frpc.err.log') {
        $item = Get-Item -LiteralPath (Join-Path $Root "logs\$file") -ErrorAction SilentlyContinue
        if ($item -and !$item.PSIsContainer) { $item }
    }
    foreach ($file in ($hints | Sort-Object LastWriteTime -Descending)) {
        $lines = @(Get-Content -LiteralPath $file.FullName -Tail 80 -ErrorAction SilentlyContinue)
        [array]::Reverse($lines)
        foreach ($line in $lines) {
            switch -Regex ($line) {
                'token.*(match|invalid)|authentication failed' { return 'CHECK_TOKEN' }
                'port.*(not allowed|already used|already in use)|proxy.*already exists' { return 'CHECK_MAPPING' }
                'connect to local service.*error|connect to local service.*fail' { return 'LOCAL_REFUSED' }
                'login to server failed|connect to server error|i/o timeout|actively refused' { return 'CHECK_SERVER_OR_FIREWALL' }
                'start proxy success' { return 'PROXY_STARTED' }
            }
        }
    }
    return 'UNKNOWN'
}

function Get-LibraryReport($Root, $Client) {
    $check = [ordered]@{}
    if (!$Root) {
        $locations = @($PSScriptRoot, 'D:\StarChord-Server', 'D:\XingXian-Server',
            (Join-Path $env:LOCALAPPDATA 'StarChord-Server'), (Join-Path $env:LOCALAPPDATA 'XingXian-Server'))
        $locations += Get-Process -Name frpc,navidrome -ErrorAction SilentlyContinue |
            Where-Object Path | ForEach-Object { Split-Path -Parent $_.Path }
        $dirs = @($locations | Sort-Object -Unique | Where-Object {
            [IO.File]::Exists([IO.Path]::Combine($_, 'frpc.toml'))
        })
        if ($dirs.Count -eq 1) { $Root = $dirs[0] }
        elseif ($dirs.Count -gt 1) { $check.Install = 'MULTIPLE' }
    }
    $port = 4533
    if ($Root -and (Test-Path -LiteralPath (Join-Path $Root 'frpc.toml') -PathType Leaf)) {
        $check.Install = 'FOUND'
        foreach ($name in 'navidrome','frpc') {
            $exe = [IO.Path]::GetFullPath((Join-Path $Root "$name.exe"))
            $running = Get-Process -Name $name -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $exe }
            $check[$name] = if ($running) { 'RUNNING' } elseif (Test-Path -LiteralPath $exe) { 'STOPPED' } else { 'MISSING' }
        }
        $config = Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $Root 'frpc.toml')
        $check.Mapping = 'CUSTOM_OR_INVALID'
        if ([regex]::Matches($config, '(?m)^\s*\[\[proxies\]\]').Count -eq 1 -and
            $config -match '(?m)^\s*localPort\s*=\s*(\d{1,5})\s*(?:#.*)?$' -and [int]$Matches[1] -in 1..65535) {
            $port = [int]$Matches[1]
            if ($config -match '(?m)^\s*localIP\s*=\s*["'']127\.0\.0\.1["'']\s*(?:#.*)?$' -and
                $config -match '(?m)^\s*remotePort\s*=\s*4533\s*(?:#.*)?$' -and
                $config -match '(?m)^\s*serverPort\s*=\s*7000\s*(?:#.*)?$') { $check.Mapping = 'STANDARD' }
        }
        $check.Target = 'UNKNOWN'
        if ($config -match '(?m)^\s*serverAddr\s*=\s*["'']([^"'']+)["'']') {
            $target = $Matches[1]
            try {
                $hostName = $Domain.Split(':')[0]
                $addresses = [Net.Dns]::GetHostAddresses($hostName).IPAddressToString
                $check.Target = if ($target -eq $hostName -or $target -in $addresses) { 'MATCH' } else { 'CHECK_VPS_ADDRESS' }
            } catch { $check.Target = 'DNS_FAILED' }
        }
        $check.LastLogHint = Get-RelayHint $Root
    } elseif (!$check.Install) { $check.Install = 'NOT_FOUND' }
    $check.Local = Get-LibraryProbe $Client "http://127.0.0.1:$port/app/"
    $check.Portal = if ($LibraryOnly) { 'SKIPPED' } else { Get-LibraryProbe $Client "https://$Domain/api/client-config" }
    $check.Public = Get-LibraryProbe $Client "https://$Domain/app/"
    $check.Ping = Get-LibraryProbe $Client "https://$Domain/rest/ping.view?v=1.16.1&c=StarChord&f=json"
    $check.Result = if ($check.Public -eq 'SETUP_REQUIRED') { 'STOP_PUBLIC_SETUP' }
        elseif ($check.Ping -eq 'REACHABLE' -and $check.Public -eq 'READY' -and ($LibraryOnly -or $check.Portal -eq 'OK')) { 'ROUTE_OK' }
        elseif ($check.Local -eq 'SETUP_REQUIRED') { 'KEEP_TUNNEL_OFF' }
        elseif ($check.Install -ne 'FOUND') { 'SELECT_INSTALL_DIR' }
        elseif ($check.Local -ne 'READY') { 'CHECK_LOCAL_LIBRARY' }
        elseif ($check.frpc -ne 'RUNNING') { 'CHECK_FRPC_STARTUP' }
        elseif ($check.Ping -ne 'REACHABLE') { 'CHECK_FRP_AND_CADDY' }
        else { 'CHECK_HTTPS_ROUTES' }
    return [pscustomobject]$check
}

if ($MyInvocation.InvocationName -ne '.') {
    try {
        if ($Domain -notmatch '^[a-z0-9-]+(\.[a-z0-9-]+)+(:[1-9][0-9]{0,4})?\z' -or
            ![uri]::IsWellFormedUriString("https://$Domain/", [UriKind]::Absolute)) {
            Write-Output '{"Result":"SPECIFY_DOMAIN_OR_IP_AND_OPTIONAL_PORT"}'
            exit 2
        }
        Add-Type -AssemblyName System.Net.Http
        $handler = [Net.Http.HttpClientHandler]::new()
        $handler.AllowAutoRedirect = $handler.UseProxy = $false
        $client = [Net.Http.HttpClient]::new($handler)
        $client.Timeout = [TimeSpan]::FromSeconds(8)
        $client.MaxResponseContentBufferSize = 512KB
        try { $report = Get-LibraryReport $InstallDir $client } finally { $client.Dispose() }
        $report | ConvertTo-Json -Compress
        if ($report.Result -ne 'ROUTE_OK') { exit 1 }
    } catch { Write-Output '{"Result":"CHECK_INSTALL_DIR_OR_PERMISSIONS"}'; exit 2 }
}
