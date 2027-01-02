#Requires -Version 5.1
<#
.SYNOPSIS
    星弦 (StarChord) Windows 音乐库一键卸载向导（支持双击运行）
    自动停止进程、删除开机自启任务与防火墙规则，绝不会删除用户的音乐文件夹。
#>
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)

function Write-Title([string]$Text) {
    Write-Host ''
    Write-Host '============================================================' -ForegroundColor Cyan
    Write-Host "  $Text" -ForegroundColor Cyan
    Write-Host '============================================================' -ForegroundColor Cyan
}

function Stop-DirServices([string]$Root, [string[]]$Names) {
    foreach ($name in $Names) {
        $exe = Join-Path $Root "$name.exe"
        Get-Process -Name $name -ErrorAction SilentlyContinue |
            Where-Object { $_.Path -eq $exe } | ForEach-Object {
                Write-Host "  正在停止 $name (PID $($_.Id))..." -ForegroundColor Yellow
                Stop-Process -InputObject $_ -Force
                $null = $_.WaitForExit(10000)
            }
    }
}

function Remove-DirTasks([string]$Root) {
    $norm = $Root.TrimEnd('\') + '\'
    try {
        $tasks = Get-ScheduledTask -ErrorAction SilentlyContinue | Where-Object {
            $_.TaskName -like 'StarChordMusicServer*' -or
            ($_.Actions | Where-Object {
                "$($_.Execute) $($_.Arguments) $($_.WorkingDirectory)".IndexOf($norm, [StringComparison]::OrdinalIgnoreCase) -ge 0
            })
        }
        foreach ($t in $tasks) {
            Unregister-ScheduledTask -TaskName $t.TaskName -Confirm:$false -ErrorAction SilentlyContinue
            Write-Host "  已删除开机自启任务：$($t.TaskName)" -ForegroundColor Green
        }
    } catch {
        Write-Host '  [提示] 清理计划任务时权限不足，请在「任务计划程序」中手动检查并删除 StarChordMusicServer 开头的任务。' -ForegroundColor DarkYellow
    }
}

function Remove-FirewallRules {
    try {
        $rules = Get-NetFirewallRule -DisplayName 'StarChord-Navidrome-*' -ErrorAction SilentlyContinue
        foreach ($r in $rules) {
            Remove-NetFirewallRule -Name $r.Name -ErrorAction SilentlyContinue
            Write-Host "  已删除防火墙规则：$($r.DisplayName)" -ForegroundColor Green
        }
    } catch {
        # 无管理员权限时忽略
    }
}

function Find-InstallDirs {
    $candidates = @(
        'D:\StarChord-Server',
        'D:\XingXian-Server',
        (Join-Path $env:LOCALAPPDATA 'StarChord-Server'),
        (Join-Path $env:LOCALAPPDATA 'XingXian-Server'),
        (Join-Path $env:LOCALAPPDATA 'StarChord-Library')
    )
    $candidates += Get-Process -Name navidrome, frpc -ErrorAction SilentlyContinue |
        Where-Object Path | ForEach-Object { Split-Path -Parent $_.Path }

    @($candidates | Where-Object { $_ } | ForEach-Object { $_.TrimEnd('\') } | Sort-Object -Unique | Where-Object {
        (Test-Path -LiteralPath $_ -PathType Container) -and (
            (Test-Path -LiteralPath (Join-Path $_ 'navidrome.exe')) -or
            (Test-Path -LiteralPath (Join-Path $_ 'navidrome.toml')) -or
            (Test-Path -LiteralPath (Join-Path $_ 'frpc.exe')) -or
            (Test-Path -LiteralPath (Join-Path $_ 'frpc.toml'))
        )
    })
}

function Get-MusicFolderFromToml([string]$Root) {
    $toml = Join-Path $Root 'navidrome.toml'
    if (Test-Path -LiteralPath $toml -PathType Leaf) {
        $raw = Get-Content -LiteralPath $toml -Raw -Encoding UTF8
        if ($raw -match '(?m)^\s*MusicFolder\s*=\s*"([^"]+)"') {
            return [IO.Path]::GetFullPath(($Matches[1] -replace '/', '\'))
        }
    }
    return ''
}

try {
    Write-Title '星弦 (StarChord) Windows 音乐库一键卸载向导'
    Write-Host '安全承诺：本工具【绝不会】删除你的音乐文件夹里的歌曲。' -ForegroundColor Green
    Write-Host ''

    $found = @(Find-InstallDirs)
    $installDir = ''

    if ($found.Count -gt 0) {
        Write-Host '自动检测到以下安装目录：' -ForegroundColor White
        for ($i = 0; $i -lt $found.Count; $i++) {
            Write-Host "  [$($i + 1)] $($found[$i])"
        }
        Write-Host '  [0] 手动输入其他目录'
        Write-Host ''
        $pick = (Read-Host '请选择编号（直接回车选 1）').Trim()
        if ($pick -eq '') { $pick = '1' }
        if ($pick -match '^\d+$' -and [int]$pick -ge 1 -and [int]$pick -le $found.Count) {
            $installDir = $found[[int]$pick - 1]
        }
    }

    if (-not $installDir) {
        $manual = (Read-Host '请输入（或拖入）音乐库安装目录路径').Trim().Trim('"')
        if (-not $manual -or -not (Test-Path -LiteralPath $manual -PathType Container)) {
            throw "找不到目录：$manual"
        }
        $installDir = (Resolve-Path -LiteralPath $manual).Path
    }

    $musicFolder = Get-MusicFolderFromToml $installDir
    Write-Host ''
    Write-Host "准备卸载的安装目录：$installDir" -ForegroundColor Cyan
    if ($musicFolder) {
        Write-Host "检测到的音乐文件夹：$musicFolder（将被完整保留）" -ForegroundColor Green
    }
    Write-Host ''
    Write-Host '请选择卸载方式：' -ForegroundColor White
    Write-Host '  [1] 仅卸载公网转发 (frpc) —— 保留本地 Navidrome 音乐库，以后只在家听'
    Write-Host '  [2] 卸载软件和开机自启，但保留曲库数据 (data) 和配置 —— 适合重装升级'
    Write-Host '  [3] 彻底卸载（删除整个安装目录、程序、配置、数据库、开机自启和防火墙规则）'
    Write-Host '  [0] 取消退出'
    Write-Host ''

    do {
        $mode = (Read-Host '请输入数字 0~3').Trim()
    } while ($mode -notin @('0', '1', '2', '3'))

    if ($mode -eq '0') {
        Write-Host '已取消卸载。'
        exit 0
    }

    if ($mode -eq '1') {
        Stop-DirServices $installDir @('frpc')
        foreach ($f in @('frpc.exe', 'frpc.toml')) {
            $p = Join-Path $installDir $f
            if (Test-Path -LiteralPath $p) {
                Remove-Item -LiteralPath $p -Force
                Write-Host "  已删除：$p" -ForegroundColor Green
            }
        }
        Write-Title '已完成：公网转发 (frpc) 已卸载'
        Write-Host '本地 Navidrome 音乐库与歌曲均已保留。'
        exit 0
    }

    if ($mode -eq '2') {
        Stop-DirServices $installDir @('frpc', 'navidrome')
        Remove-DirTasks $installDir
        Remove-FirewallRules
        foreach ($item in @('frpc.exe', 'navidrome.exe', 'ffmpeg', 'start-hidden.ps1', 'start-silent.vbs', 'stop.bat', '启动音乐库.bat', '停止音乐库.bat', '打开曲库网页.bat', 'logs')) {
            $p = Join-Path $installDir $item
            if (Test-Path -LiteralPath $p) {
                Remove-Item -LiteralPath $p -Recurse -Force
                Write-Host "  已清理：$item" -ForegroundColor Green
            }
        }
        Write-Title '已完成：软件已卸载，曲库数据已保留'
        Write-Host "你的账号、收藏和歌单数据仍保存在：$installDir\data" -ForegroundColor Green
        Write-Host '以后重新安装时，只要把安装目录选到这里，就能直接沿用原有数据。'
        exit 0
    }

    # 模式 3：彻底卸载
    if ($musicFolder -and ($musicFolder.TrimEnd('\').StartsWith($installDir.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase) -or
        $musicFolder.TrimEnd('\') -ieq $installDir.TrimEnd('\'))) {
        throw "安全保护已触发！检测到你的音乐文件夹 ($musicFolder) 位于安装目录 ($installDir) 内部。请先手动把音乐移走，或选择模式 [2] 仅卸载软件！"
    }

    Write-Host ''
    Write-Host "【警告】即将彻底删除目录：$installDir（包括里面的 Navidrome 账号、歌单、收藏数据库）" -ForegroundColor Red
    Write-Host '（你的原始音乐文件不会被删除）' -ForegroundColor Green
    $confirm = (Read-Host '确认彻底卸载请输入 YES 后回车').Trim()
    if ($confirm -cne 'YES') {
        Write-Host '未输入 YES，已取消卸载。'
        exit 0
    }

    Stop-DirServices $installDir @('frpc', 'navidrome')
    Remove-DirTasks $installDir
    Remove-FirewallRules
    Start-Sleep -Milliseconds 500
    Remove-Item -LiteralPath $installDir -Recurse -Force
    Write-Title '彻底卸载完成！'
    Write-Host "已删除安装目录：$installDir" -ForegroundColor Green
    Write-Host '已清理开机自启任务与防火墙规则。你的音乐文件夹完好无损。'
} catch {
    Write-Host ''
    Write-Host "[卸载出错] $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
