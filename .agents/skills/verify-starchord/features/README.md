# 星弦验证场景

在 Android 仓库根目录执行[验证技能](../SKILL.md)的 `doctor`，再执行 `run`（匿名）或 `run --scenario accounts`（账号切换）。每次运行都在独立模拟器中按表中顺序操作，前一项的结果是后一项的输入。

| 入口 | 检查内容 | 证据文件前缀 |
| --- | --- | --- |
| [发现 → 自定义服务器](webdav.md) | 通过 WebDAV 同步四条测试记录 | `01-sync` |
| [我的 → 全部曲库](playlist.md) | 新建 StarMix、依次添加四首、移除最后一首 | `02-playlist`、`03-removed` |
| [我的 → 设置 → 远程曲库](detached.md) | 移除服务器，移除失效行，重启核对顺序 | `04-detached`、`05-removed`、`06-restarted` |
| [更换账号、重连原账号](detached.md#账号切换与恢复) · 仅 accounts | 乙同步后、甲同步前均不可用，甲同步完成后只恢复保留的两首，重启复查 | `07-other-sync`、`08-other`、`09-pending`、`10-restored`、`11-restored-restart` |

[权限、联网与覆盖升级](release.md)是独立场景。`privacy` 采集 12 组界面，`channels` 采集 5 组，`compact` 采集 10 组，`upgrade` 采集 8 组。正式包升级需要两份来自同一正式签名的 APK。`store` 从未签名测试 AAB 安装分包，采集 4 组。

每个前缀对应一张 PNG 和一份界面 XML。`actions.txt` 记录操作。若某个前置条件不满足，保留失败现场，后续未到达的场景标为未验证。运行结果仅覆盖自动化实际点击的入口。
