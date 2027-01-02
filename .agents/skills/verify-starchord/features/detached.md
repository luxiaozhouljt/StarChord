# 移除失效曲目与冷启动恢复

用户移除自定义服务器后，歌单保留歌名和原顺序。用户仍可单独移除不可用的条目。

## Sub-features

- `mix-detach` 核对失效行的顺序、数量和提示。
- `mix-remove-unavailable` 只移除中间一首 Bravo。
- `mix-restart` 停止测试应用进程，重新启动并打开同一歌单。

## How to get to it (user POV)

- 「我的 → 设置 → 远程曲库」中，点 WebDAV 卡片的「移除」，在确认框再次点「移除」。
- 返回「我的 → 音乐 → StarMix」，在 Bravo 所在行点「移除」。
- 重新启动星弦后，再次打开「我的 → StarMix」。

## Driving it with verify-starchord

Preconditions: [StarMix](playlist.md) 中只有 Alpha、Bravo、Cedar，且都来自同一台临时 WebDAV 服务器。

- **断开。** `python -B .agents/skills/verify-starchord/scripts/verify.py run` 的最后一段移除服务器。检查 `04-detached` 中有三行「暂不可用 · 等待原账号同步」及三个「移除」按钮。
- **移除并重启。** 对照 `05-removed` 和 `06-restarted`。两个画面都应只剩 Alpha、Cedar，两行仍然不可用且各有移除按钮。检查 `actions.txt` 中间确实有停止和启动操作。

## Gotchas

- 此处验证自定义 WebDAV 曲库的移除。内置云账号退出、重新绑定、跨版本升级和手机重启需要分别测试。
- 不清除应用数据。清除数据会让持久化检查失去意义。

## 账号切换与恢复

执行 `python -B .agents/skills/verify-starchord/scripts/verify.py run --scenario accounts`。从一开始就使用具名测试用户。匿名连接没有可认领的原账号身份，不能用来验证自动恢复。

1. **乙不能接管歌单。** 在 `06-restarted` 后从歌单返回「我的 → 设置 → 远程曲库」，用乙重新添加同址、同根的 WebDAV。等 `07-other-sync` 显示 4 首。返回两次打开 StarMix，`08-other` 应仅有 Alpha、Cedar，两行仍不可用。
2. **甲已连接，目录尚未返回。** 移除乙，再添加甲。服务器收到甲的子目录扫描请求后暂缓返回条目。回到 StarMix，`09-pending` 的两行仍应不可用，不能出现「播放全部」。
3. **甲同步完成。** 放行同样的四条记录，留在原页面等待更新。`10-restored` 应只有 Alpha、Cedar，显示「播放全部」和两个「更多」，不可用提示和行尾「移除」消失。强停后再打开，`11-restored-restart` 仍相同。

账号使用相同协议、服务器地址和音乐目录，只有用户名不同。重新连接时保留用户名大小写。这里验证可用控件和条目归属，不点击播放，也不代表真实远程服务的身份验证已通过。
