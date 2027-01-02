#Requires -Version 5.1
<#
.SYNOPSIS
    星弦 (StarChord) Windows 音乐库一键安装向导（支持双击运行）
    支持：
      1. 仅本地 / 家庭 Wi-Fi / Tailscale 听歌（Navidrome + FFmpeg）
      2. 配合云服务器公网听歌（Navidrome + FFmpeg + frpc）
    特点：自动创建安装目录、自动检测并复用电脑已安装的 FFmpeg。
#>
param([string]$InstallDir = '')
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$NavidromeVersion = '0.66.0'
$NavidromeZipHash = '22da7e2d9592b0e3133110b481f9906ee0d6284c739cd896e9d70e3d8784d088'
$NavidromeExeHash = 'ff046c56bf9ecdc053e0732de3eb60145fd0186209e5a84629b6adfcf4cd8aff'

$FrpVersion       = '0.72.1'
$FrpZipHash       = 'a84999c49c57a6a984b294b569b4432529a526d3772e213da21eb8a2802f4e25'
$FrpExeHash       = '2963409d1b4cdc60b00b36993fae695b2de2c5bebeafec6fdafc7b2c57094583'

$FfmpegVersion    = '9.1'
$FfmpegZipHash    = 'b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd'
$FfmpegExeHash    = 'ed8f66cb877087a96f5bbb40a2944f0e764f2ad8870d5cb647360d912e62bc07'
$FfprobeExeHash   = 'df0199f606faa88e9ad192732a7c3987acfb647663534c297772e17730611a08'

function Write-Utf8NoBom([string]$Path, [string]$Content) {
    [System.IO.File]::WriteAllText($Path, $Content, [System.Text.UTF8Encoding]::new($false))
}

function Write-Utf8Bom([string]$Path, [string]$Content) {
    [System.IO.File]::WriteAllText($Path, $Content, [System.Text.UTF8Encoding]::new($true))
}

function Write-Title([string]$Text) {
    Write-Host ''
    Write-Host '============================================================' -ForegroundColor Cyan
    Write-Host "  $Text" -ForegroundColor Cyan
    Write-Host '============================================================' -ForegroundColor Cyan
}

function Get-StarChordTaskName([string]$Root) {
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $canonical = $Root.TrimEnd('\').ToUpperInvariant()
        $hash = $sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($canonical))
        return 'StarChordMusicServer-' + [BitConverter]::ToString($hash, 0, 8).Replace('-', '')
    } finally { $sha.Dispose() }
}

function Test-FileSha([string]$Path, [string]$Expected) {
    (Test-Path -LiteralPath $Path -PathType Leaf) -and
    ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -eq $Expected)
}

function Get-SystemHttpProxy {
    try {
        if ($env:HTTPS_PROXY) { return $env:HTTPS_PROXY.Trim() }
        if ($env:ALL_PROXY)   { return $env:ALL_PROXY.Trim() }
        $reg = Get-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction SilentlyContinue
        if ($reg -and $reg.ProxyEnable -eq 1 -and $reg.ProxyServer) {
            $raw = [string]$reg.ProxyServer
            if ($raw -match 'https=([^;]+)') { $raw = $Matches[1] }
            elseif ($raw -match 'http=([^;]+)') { $raw = $Matches[1] }
            elseif ($raw -match 'socks=([^;]+)') { return 'socks5h://' + $Matches[1] }
            $raw = $raw.Trim()
            if ($raw -and $raw -notmatch '^[a-zA-Z]+://') { $raw = 'http://' + $raw }
            return $raw
        }
    } catch {}
    return ''
}

function Download-And-Verify([string]$RelUrl, [string]$OutFile, [string]$ExpectedHash, [string]$Label, [string[]]$MirrorList, [switch]$UseSystemProxy) {
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    $proxy = if ($UseSystemProxy) { Get-SystemHttpProxy } else { '' }
    $targets = @()
    foreach ($m in $MirrorList) {
        if ($m -eq '__DIRECT__') {
            $targets += [pscustomobject]@{ Name = if ($proxy) { "VPN/代理 ($proxy)" } else { 'GitHub 直连' }; Url = $RelUrl; UseProxy = $true }
        } else {
            $prefix = $m.TrimEnd('/') + '/'
            $targets += [pscustomobject]@{ Name = "加速源 $prefix"; Url = $prefix + $RelUrl; UseProxy = $false }
        }
    }

    foreach ($t in $targets) {
        Write-Host "  正在下载 $Label [$($t.Name)] ..." -ForegroundColor Yellow
        if (Test-Path -LiteralPath $OutFile) { Remove-Item -LiteralPath $OutFile -Force -ErrorAction SilentlyContinue }
        $ok = $false
        if ($curl) {
            # 若连接超过 12 秒，或连续 10 秒速度低于 50 KB/s，则自动切换下一个源
            $curlArgs = @('-fL', '--progress-bar', '--connect-timeout', '12', '--speed-limit', '51200', '--speed-time', '10', '-o', $OutFile)
            if ($t.UseProxy -and $proxy) {
                $curlArgs += @('--proxy', $proxy)
            } elseif (-not $t.UseProxy) {
                $curlArgs += @('--noproxy', '*')
            }
            $curlArgs += $t.Url
            & $curl.Source @curlArgs
            $ok = ($LASTEXITCODE -eq 0 -and (Test-Path -LiteralPath $OutFile))
        } else {
            $oldProgress = $ProgressPreference
            $ProgressPreference = 'SilentlyContinue'
            try {
                Invoke-WebRequest -Uri $t.Url -OutFile $OutFile -UseBasicParsing -TimeoutSec 90
                $ok = (Test-Path -LiteralPath $OutFile)
            } catch {
                $ok = $false
            } finally {
                $ProgressPreference = $oldProgress
            }
        }
        if ($ok) {
            $actual = (Get-FileHash -LiteralPath $OutFile -Algorithm SHA256).Hash
            if ($actual -eq $ExpectedHash) {
                Write-Host "  $Label 下载并校验通过！" -ForegroundColor Green
                return
            }
            Write-Host "  [跳过] 该源校验不匹配，自动尝试下一个源..." -ForegroundColor DarkYellow
        } else {
            Write-Host "  [跳过] 该源连接失败或速度过慢，自动切换下一个源..." -ForegroundColor DarkYellow
        }
    }
    throw "$Label 所有下载源均失败。请检查网络，或手动切换 VPN 为全局模式后重试。"
}

function Get-LanIpv4List {
    try {
        Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
            Where-Object {
                $_.IPAddress -notlike '127.*' -and
                $_.IPAddress -notlike '169.254.*' -and
                $_.InterfaceAlias -notlike '*Loopback*'
            } |
            Select-Object -ExpandProperty IPAddress -Unique
    } catch { @() }
}

function Try-AddFirewallRule([int]$Port) {
    try {
        $ruleName = "StarChord-Navidrome-$Port"
        $existing = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue
        if (-not $existing) {
            New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Action Allow `
                -Protocol TCP -LocalPort $Port -Profile Private | Out-Null
            Write-Host "  已添加 Windows 专用网络防火墙规则（放行 TCP $Port）。" -ForegroundColor Green
        }
    } catch {
        Write-Host "  [提示] 当前未以管理员权限运行，未自动修改防火墙。如果同 Wi-Fi 手机连不上，请手动在防火墙放行端口 $Port。" -ForegroundColor DarkYellow
    }
}

function Find-ExistingFfmpeg([string]$LocalFfmpegExe) {
    $candidates = New-Object System.Collections.Generic.List[string]
    # 1. 系统或用户 PATH 中已安装的 ffmpeg
    $cmd = Get-Command ffmpeg.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd -and $cmd.Source) { $candidates.Add($cmd.Source) }
    # 2. 常见安装路径与本安装目录
    foreach ($p in @(
        $LocalFfmpegExe,
        'C:\ffmpeg\bin\ffmpeg.exe',
        'D:\ffmpeg\bin\ffmpeg.exe',
        (Join-Path $env:ProgramFiles 'ffmpeg\bin\ffmpeg.exe'),
        'D:\Program Files\ffmpeg\bin\ffmpeg.exe',
        (Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Links\ffmpeg.exe'),
        (Join-Path $env:USERPROFILE 'scoop\shims\ffmpeg.exe'),
        'C:\ProgramData\chocolatey\bin\ffmpeg.exe'
    )) {
        if ($p) { $candidates.Add($p) }
    }
    foreach ($exe in ($candidates | Select-Object -Unique)) {
        if (Test-Path -LiteralPath $exe -PathType Leaf) {
            try {
                & $exe -version *> $null
                if ($LASTEXITCODE -eq 0) {
                    return (Resolve-Path -LiteralPath $exe).Path
                }
            } catch {
                # 不可执行时跳过
            }
        }
    }
    return ''
}

function Get-LocalAppHtml([int]$Port) {
    $req = [System.Net.HttpWebRequest]::Create("http://127.0.0.1:$Port/app/")
    $req.Proxy = $null
    $req.Timeout = 3000
    $req.ReadWriteTimeout = 3000
    $req.AllowAutoRedirect = $false
    $resp = $req.GetResponse()
    try {
        $reader = [System.IO.StreamReader]::new($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $resp.Dispose() }
}

try {
    Write-Title '星弦 (StarChord) Windows 音乐库一键安装向导'
    Write-Host '说明：本脚本会自动创建安装目录，安装 Navidrome 音乐库（自动复用电脑已有 FFmpeg）。'
    Write-Host '      绝不会修改或删除你原来的音乐文件。'
    Write-Host ''

    # 1. 选择部署模式
    Write-Host '请选择你的使用方式：' -ForegroundColor White
    Write-Host '  [1] 仅在家（同一 Wi-Fi）或配合 Tailscale / ZeroTier 听歌（推荐新手，不需要买服务器）'
    Write-Host '  [2] 配合云服务器（VPS）公网听歌（安装 Navidrome + frpc 转发客户端）'
    Write-Host ''
    do {
        $modeInput = (Read-Host '请输入数字 1 或 2（默认 1）').Trim()
        if ($modeInput -eq '') { $modeInput = '1' }
    } while ($modeInput -notin @('1', '2'))
    $useRelay = ($modeInput -eq '2')

    # 2. 音乐目录
    Write-Host ''
    $defaultMusic = [Environment]::GetFolderPath('MyMusic')
    if (-not $defaultMusic -or -not (Test-Path -LiteralPath $defaultMusic)) { $defaultMusic = 'D:\Music' }
    Write-Host "提示：你可以直接把放歌的文件夹拖进这个黑框里，再按回车。" -ForegroundColor Gray
    do {
        $musicInput = (Read-Host "请输入你的音乐文件夹路径（直接回车默认：$defaultMusic）").Trim().Trim('"')
        if ($musicInput -eq '') { $musicInput = $defaultMusic }
        if (-not (Test-Path -LiteralPath $musicInput -PathType Container)) {
            Write-Host "  找不到文件夹：$musicInput ，请检查路径后重新输入。" -ForegroundColor Red
            $musicInput = ''
        }
    } while (-not $musicInput)
    $musicDir = (Resolve-Path -LiteralPath $musicInput).Path

    # 3. 自动决定并创建软件安装目录（无需用户手动输入）
    if (-not $InstallDir) {
        $baseInstall = if (Test-Path 'D:\') { 'D:\StarChord-Server' } else { Join-Path $env:LOCALAPPDATA 'StarChord-Server' }
        if ($baseInstall.TrimEnd('\') -ieq $musicDir.TrimEnd('\')) {
            $baseInstall = if (Test-Path 'D:\') { 'D:\StarChord-App' } else { Join-Path $env:LOCALAPPDATA 'StarChord-App' }
        }
        $installDir = [IO.Path]::GetFullPath($baseInstall)
    } else {
        $installDir = [IO.Path]::GetFullPath($InstallDir)
    }
    Write-Host "软件将自动安装到：$installDir" -ForegroundColor Cyan

    # 4. 端口与监听模式
    $localPort = 4533
    $listenAddr = '127.0.0.1'
    $vpsHost = ''
    $vpsPort = 7000
    $remoteMusicPort = 4533
    $frpToken = ''

    if (-not $useRelay) {
        Write-Host ''
        $lanChoice = (Read-Host '是否允许同一 Wi-Fi 下的手机或 Tailscale 直接连接？(Y/n，默认 Y)').Trim()
        if ($lanChoice -eq '' -or $lanChoice -match '^[Yy]') {
            $listenAddr = '0.0.0.0'
        } else {
            $listenAddr = '127.0.0.1'
        }
    } else {
        Write-Host ''
        Write-Host '--- 填写云服务器（VPS）转发信息 ---' -ForegroundColor Yellow
        Write-Host '（这些信息在云服务器上运行 vps-oneclick.sh 后可从 /opt/xingxian-frp/frps.toml 看到）' -ForegroundColor Gray
        do {
            $vpsHost = (Read-Host '请输入云服务器公网 IP 或域名（不带 http:// 和端口）').Trim()
        } while ($vpsHost -notmatch '^[a-zA-Z0-9.-]+$')

        $vp = (Read-Host '请输入服务器 FRP 端口（直接回车默认 7000）').Trim()
        if ($vp) { $vpsPort = [int]$vp }

        $rp = (Read-Host '请输入服务器映射曲库端口（直接回车默认 4533）').Trim()
        if ($rp) { $remoteMusicPort = [int]$rp }

        do {
            $frpToken = (Read-Host '请粘贴服务器 frps.toml 中的 token 密钥').Trim()
        } while ($frpToken -notmatch '^[a-zA-Z0-9_.:+/=-]+$')
    }

    # 5. 下载通道选择（内置高速镜像，慢速自动切源）
    Write-Host ''
    Write-Host '请选择下载方式：' -ForegroundColor White
    Write-Host '  [1] 自动高速镜像（推荐！内置国内加速源，慢于 50KB/s 自动换源，且严格 SHA-256 校验）'
    Write-Host '  [2] 走当前 VPN / GitHub 直连（建议 VPN 开全局模式）'
    Write-Host '  [3] 手动输入自定义加速前缀'
    $dlMode = (Read-Host '请输入数字 1~3（默认 1）').Trim()
    if ($dlMode -eq '') { $dlMode = '1' }
    $mirrorList = @()
    $useSysProxy = $true
    if ($dlMode -eq '2') {
        $mirrorList = @('__DIRECT__')
    } elseif ($dlMode -eq '3') {
        $custom = (Read-Host '请输入加速前缀（必须以 https:// 开头）').Trim()
        if ($custom -notmatch '^https://') { throw '加速前缀必须以 https:// 开头。' }
        $mirrorList = @($custom, '__DIRECT__')
    } else {
        $mirrorList = @('https://ghfast.top/', 'https://gh-proxy.com/', 'https://ghproxy.net/', '__DIRECT__')
    }

    # 6. 开机自启
    Write-Host ''
    $autoChoice = (Read-Host '是否设置开机登录后自动在后台启动？(Y/n，默认 Y)').Trim()
    $enableAutoStart = ($autoChoice -eq '' -or $autoChoice -match '^[Yy]')

    # 准备目录
    Write-Title '开始下载并安装组件'
    $dataDir      = Join-Path $installDir 'data'
    $logDir       = Join-Path $installDir 'logs'
    $ffmpegBinDir = Join-Path $installDir 'ffmpeg\bin'
    $tmpDir       = Join-Path $installDir ('tmp-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Force -Path $installDir, $dataDir, $logDir, $tmpDir | Out-Null

    $ndPath      = Join-Path $installDir 'navidrome.exe'
    $frpPath     = Join-Path $installDir 'frpc.exe'
    $ffPath      = Join-Path $ffmpegBinDir 'ffmpeg.exe'
    $probePath   = Join-Path $ffmpegBinDir 'ffprobe.exe'
    $ndToml      = Join-Path $installDir 'navidrome.toml'
    $frpToml     = Join-Path $installDir 'frpc.toml'

    try {
        # Navidrome（优先复用已安装或本机工作区缓存）
        $cachedNd = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'toolchain\navidrome-0.66.0\navidrome.exe'
        if (Test-FileSha $ndPath $NavidromeExeHash) {
            Write-Host '  Navidrome 已存在且校验一致，跳过下载。' -ForegroundColor Green
        } elseif (Test-FileSha $cachedNd $NavidromeExeHash) {
            Copy-Item -LiteralPath $cachedNd -Destination $ndPath -Force
            Write-Host '  检测到本机已有 Navidrome，直接秒速复制，跳过下载！' -ForegroundColor Green
        } else {
            $ndZip = Join-Path $tmpDir "navidrome_${NavidromeVersion}_windows_amd64.zip"
            $ndUrl = "https://github.com/navidrome/navidrome/releases/download/v${NavidromeVersion}/navidrome_${NavidromeVersion}_windows_amd64.zip"
            Download-And-Verify $ndUrl $ndZip $NavidromeZipHash "Navidrome v$NavidromeVersion" $mirrorList -UseSystemProxy:$useSysProxy
            Expand-Archive -LiteralPath $ndZip -DestinationPath (Join-Path $tmpDir 'nd') -Force
            Copy-Item -LiteralPath (Join-Path $tmpDir 'nd\navidrome.exe') -Destination $ndPath -Force
        }

        # FFmpeg：优先自动检测并复用电脑上已安装的 FFmpeg，未安装时允许跳过 90MB 下载
        $resolvedFfmpegExe = Find-ExistingFfmpeg $ffPath
        if ($resolvedFfmpegExe) {
            Write-Host "  检测到电脑已安装 FFmpeg：$resolvedFfmpegExe，直接复用，无需重复下载。" -ForegroundColor Green
        } else {
            Write-Host ''
            Write-Host '  未检测到电脑已安装 FFmpeg（约 90MB，仅用于手机流量省流转码；只听原音可跳过）。' -ForegroundColor Gray
            $dlFf = (Read-Host '  是否现在下载 FFmpeg？(Y/n，默认 Y；输入 N 跳过可瞬间完成)').Trim()
            if ($dlFf -eq '' -or $dlFf -match '^[Yy]') {
                $ffZip = Join-Path $tmpDir "ffmpeg-${FfmpegVersion}-essentials_build.zip"
                $ffUrl = "https://github.com/GyanD/codexffmpeg/releases/download/${FfmpegVersion}/ffmpeg-${FfmpegVersion}-essentials_build.zip"
                Download-And-Verify $ffUrl $ffZip $FfmpegZipHash "FFmpeg v$FfmpegVersion" $mirrorList -UseSystemProxy:$useSysProxy
                Expand-Archive -LiteralPath $ffZip -DestinationPath (Join-Path $tmpDir 'ff') -Force
                $ffSrc = Join-Path $tmpDir "ff\ffmpeg-${FfmpegVersion}-essentials_build\bin"
                New-Item -ItemType Directory -Force -Path $ffmpegBinDir | Out-Null
                Copy-Item -LiteralPath (Join-Path $ffSrc 'ffmpeg.exe')  -Destination $ffPath -Force
                Copy-Item -LiteralPath (Join-Path $ffSrc 'ffprobe.exe') -Destination $probePath -Force
                $resolvedFfmpegExe = $ffPath
            } else {
                Write-Host '  已跳过 FFmpeg 下载（后续随时可重新运行脚本补装）。' -ForegroundColor Gray
                $resolvedFfmpegExe = ''
            }
        }

        # frpc（仅模式 2）
        if ($useRelay) {
            if (Test-FileSha $frpPath $FrpExeHash) {
                Write-Host '  frpc 已存在且校验一致，跳过下载。' -ForegroundColor Green
            } else {
                $frpZip = Join-Path $tmpDir "frp_${FrpVersion}_windows_amd64.zip"
                $frpUrl = "https://github.com/fatedier/frp/releases/download/v${FrpVersion}/frp_${FrpVersion}_windows_amd64.zip"
                Download-And-Verify $frpUrl $frpZip $FrpZipHash "frpc v$FrpVersion" $mirrorList -UseSystemProxy:$useSysProxy
                Expand-Archive -LiteralPath $frpZip -DestinationPath (Join-Path $tmpDir 'frp') -Force
                Copy-Item -LiteralPath (Join-Path $tmpDir "frp\frp_${FrpVersion}_windows_amd64\frpc.exe") -Destination $frpPath -Force
            }
        }
    } finally {
        if (Test-Path -LiteralPath $tmpDir) {
            Remove-Item -LiteralPath $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }

    # 写入 navidrome.toml
    $musicToml  = $musicDir -replace '\\', '/'
    $dataToml   = $dataDir -replace '\\', '/'
    $ffmpegLine = if ($resolvedFfmpegExe) { "FFmpegPath = `"$($resolvedFfmpegExe -replace '\\', '/')`"" } else { '' }
    $ndConfig = @"
MusicFolder = "$musicToml"
DataFolder = "$dataToml"
Address = "$listenAddr"
Port = $localPort
Scanner.Schedule = "@every 10m"
LogLevel = "info"
EnableSharing = false
EnableTranscodingConfig = true
$ffmpegLine
TranscodingCacheSize = "100MB"
"@
    if (Test-Path -LiteralPath $ndToml) {
        $bak = "$ndToml.bak-$(Get-Date -Format 'yyyyMMddHHmmss')"
        Copy-Item -LiteralPath $ndToml -Destination $bak -Force
        Write-Host "  已备份旧配置到：$bak" -ForegroundColor Gray
    }
    Write-Utf8NoBom $ndToml $ndConfig

    # 写入 frpc.toml（仅模式 2）
    $taskName = Get-StarChordTaskName $installDir
    if ($useRelay) {
        $frpcConfig = @"
serverAddr = "$vpsHost"
serverPort = $vpsPort
loginFailExit = false

[auth]
method = "token"
token = "$frpToken"

[transport]
tls.enable = true
heartbeatInterval = 30
heartbeatTimeout = 90

[[proxies]]
name = "starchord-navidrome-$taskName"
type = "tcp"
localIP = "127.0.0.1"
localPort = $localPort
remotePort = $remoteMusicPort
"@
        if (Test-Path -LiteralPath $frpToml) {
            $bak = "$frpToml.bak-$(Get-Date -Format 'yyyyMMddHHmmss')"
            Copy-Item -LiteralPath $frpToml -Destination $bak -Force
        }
        Write-Utf8NoBom $frpToml $frpcConfig
    }

    # 写入后台启动/停止脚本
    $startPs1 = @'
param([switch]$Stop)
$ErrorActionPreference = 'Stop'
$dir = $PSScriptRoot
$env:PATH = (Join-Path $dir 'ffmpeg\bin') + ';' + $env:PATH
$port = __PORT__

function Get-LocalService($Name) {
    Get-Process -Name $Name -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -eq (Join-Path $dir "$Name.exe") }
}
function Start-LocalService($Name, $Arguments) {
    Start-Process -FilePath (Join-Path $dir "$Name.exe") `
        -ArgumentList $Arguments `
        -WorkingDirectory $dir `
        -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $dir "logs\$Name.log") `
        -RedirectStandardError (Join-Path $dir "logs\$Name.err.log") `
        -PassThru
}

if ($Stop) {
    foreach ($name in @('frpc', 'navidrome')) {
        Get-LocalService $name | Stop-Process -Force -ErrorAction SilentlyContinue
    }
    Write-Host 'StarChord services stopped.'
    return
}

$nd = Get-LocalService 'navidrome' | Sort-Object StartTime | Select-Object -First 1
if (-not $nd) {
    Get-LocalService 'frpc' | Stop-Process -Force -ErrorAction SilentlyContinue
    $nd = Start-LocalService 'navidrome' @('--configfile', 'navidrome.toml')
}

function Get-LocalPage([string]$TargetUrl) {
    $req = [System.Net.HttpWebRequest]::Create($TargetUrl)
    $req.Proxy = $null
    $req.Timeout = 2000
    $req.ReadWriteTimeout = 2000
    $req.AllowAutoRedirect = $false
    $resp = $req.GetResponse()
    try {
        $reader = [System.IO.StreamReader]::new($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $resp.Dispose() }
}

$url = "http://127.0.0.1:$port/app/"
$ready = $false
$initialized = $false
for ($i = 0; $i -lt 30; $i++) {
    if ($nd.HasExited) { break }
    try {
        $body = Get-LocalPage $url
        if ($body) {
            $ready = $true
            $initialized = $body.Replace('\"', '"') -match '"firstTime"\s*:\s*false\b'
            break
        }
    } catch { Start-Sleep -Milliseconds 500 }
}
if ($nd.HasExited -or -not $ready) {
    Get-LocalService 'frpc' | Stop-Process -Force -ErrorAction SilentlyContinue
    throw "Navidrome failed to start. Check $dir\logs\navidrome.err.log"
}

$frpToml = Join-Path $dir 'frpc.toml'
$frpExe  = Join-Path $dir 'frpc.exe'
if ((Test-Path -LiteralPath $frpToml) -and (Test-Path -LiteralPath $frpExe)) {
    if (-not $initialized) {
        Get-LocalService 'frpc' | Stop-Process -Force -ErrorAction SilentlyContinue
        Write-Host "NEEDS_ADMIN_SETUP"
        return
    }
    if (-not (Get-LocalService 'frpc')) {
        & $frpExe verify -c $frpToml *> $null
        if ($LASTEXITCODE -ne 0) { throw 'Invalid frpc.toml. Tunnel not started.' }
        $frp = Start-LocalService 'frpc' @('-c', 'frpc.toml')
        if ($frp.WaitForExit(1000)) { throw "frpc exited unexpectedly. Check $dir\logs\frpc.log" }
    }
}
Write-Host "STARTED_OK"
'@
    $startPath = Join-Path $installDir 'start-hidden.ps1'
    Write-Utf8Bom $startPath $startPs1.Replace('__PORT__', "$localPort")

    Write-Utf8NoBom (Join-Path $installDir '启动音乐库.bat') @"
@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-hidden.ps1"
echo.
pause
"@
    Write-Utf8NoBom (Join-Path $installDir '停止音乐库.bat') @"
@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-hidden.ps1" -Stop
echo.
pause
"@
    Write-Utf8NoBom (Join-Path $installDir '打开曲库网页.bat') @"
@echo off
start "" "http://127.0.0.1:$localPort/app/"
"@
    Write-Utf8NoBom (Join-Path $installDir 'stop.bat') '@powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-hidden.ps1" -Stop'

    # 如果开放局域网，尝试加防火墙规则
    if ($listenAddr -eq '0.0.0.0') {
        Try-AddFirewallRule $localPort
    }

    # 先停止旧进程再启动（注意：不捕获子进程 stdout，避免后台进程继承句柄导致卡住）
    Write-Host '  正在启动音乐库服务...' -ForegroundColor Yellow
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $startPath -Stop
    Start-Sleep -Milliseconds 500
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $startPath
    if ($LASTEXITCODE -ne 0) { throw "启动服务失败，请查看 $logDir 中的日志。" }

    # 检查是否需要首次建管理员（绕过系统 VPN 代理访问 127.0.0.1）
    $pageHtml = Get-LocalAppHtml $localPort
    $needsAdmin = $pageHtml.Replace('\"', '"') -match '"firstTime"\s*:\s*true\b'

    if ($needsAdmin) {
        Write-Title '最后一步：创建管理员账号'
        Write-Host "正在为你打开浏览器：http://127.0.0.1:$localPort/app/" -ForegroundColor Green
        Write-Host '请在网页上：' -ForegroundColor White
        Write-Host '  1. 创建一个管理员账号并登录'
        Write-Host '  2. 建议在右上角「设置 -> 用户」里再新建一个普通账号给手机用'
        Write-Host ''
        Start-Process "http://127.0.0.1:$localPort/app/"
        if ($useRelay) {
            Read-Host '完成管理员创建后，请按回车键启动公网转发 (frpc)'
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $startPath
            $pageHtml2 = Get-LocalAppHtml $localPort
            if ($LASTEXITCODE -ne 0 -or $pageHtml2.Replace('\"', '"') -match '"firstTime"\s*:\s*true\b') {
                Write-Host '  [提醒] 尚未检测到管理员创建完成。你可以建好管理员后，双击安装目录里的「启动音乐库.bat」即可启动转发。' -ForegroundColor Yellow
            } else {
                Write-Host '  公网转发 (frpc) 已启动！' -ForegroundColor Green
            }
        }
    }

    # 注册开机自启
    if ($enableAutoStart) {
        Write-Host ''
        Write-Host "正在设置开机登录后自动启动 ($taskName)..." -ForegroundColor Yellow
        try {
            $action = New-ScheduledTaskAction -Execute 'powershell.exe' `
                -Argument "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$startPath`""
            $trigger = New-ScheduledTaskTrigger -AtLogOn
            $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
            Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
            Write-Host '  开机自启设置成功！' -ForegroundColor Green
        } catch {
            Write-Host '  [提示] 未能自动写入计划任务（不影响当前使用，以后可双击安装目录中的「启动音乐库.bat」启动）。' -ForegroundColor DarkYellow
        }
    }

    Write-Title '安装完成！'
    Write-Host "安装目录   ：$installDir"
    Write-Host "音乐目录   ：$musicDir"
    Write-Host "本机管理页 ：http://127.0.0.1:$localPort/app/"
    if (-not $useRelay -and $listenAddr -eq '0.0.0.0') {
        $ips = @(Get-LanIpv4List)
        if ($ips.Count -gt 0) {
            Write-Host ''
            Write-Host '手机星弦 App 填写地址（同一 Wi-Fi 或 Tailscale 下，勾选允许内网 HTTP）：' -ForegroundColor Green
            foreach ($ip in $ips) {
                Write-Host "  http://${ip}:$localPort" -ForegroundColor Cyan
            }
        }
    } elseif ($useRelay) {
        Write-Host ''
        Write-Host "已连接到转发服务器：${vpsHost}:${vpsPort}" -ForegroundColor Green
        Write-Host '请在手机星弦 App 中填写你在云服务器配置的 HTTPS 域名（如 https://music.你的域名.com）。'
    }
    Write-Host ''
    Write-Host '日常管理：' -ForegroundColor White
    Write-Host "  - 手动启动 / 停止：双击 $installDir 里的「启动音乐库.bat」/「停止音乐库.bat」"
    Write-Host '  - 日后如需卸载   ：双击「Windows一键卸载音乐库.bat」即可！'
} catch {
    Write-Host ''
    Write-Host "[安装出错] $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
