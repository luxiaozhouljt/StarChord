# WebDAV 曲库同步

用户在空白安装中添加一台自定义服务器，保存后能看到同步的曲目数。

## Sub-features

- `dav-add` 从空曲库进入添加服务器界面。
- `dav-sync` 保存连接并等待四首曲目出现。

## How to get to it (user POV)

- 首次打开「发现」→「自定义服务器」→「添加自定义服务器（Navidrome / WebDAV）」。
- 其他入口有「我的 → 设置 → 远程曲库」和远程曲库为空时的「配置远程曲库」。本场景走第一个入口。

## Driving it with verify-starchord

Preconditions: 使用脚本创建的空白模拟器和临时目录服务，不填用户账号。

- **添加。** 执行 `python -B .agents/skills/verify-starchord/scripts/verify.py run`。脚本选择 WebDAV，填入 `http://127.0.0.1:18762`，只为本次回环地址勾选 HTTP 选项。目录保持为 `/`。默认留空账号。加 `--scenario accounts` 时，第一次就填入虚构账号甲，密码留空。服务仅接受预期的测试身份。
- **验证。** 保存后在同一张服务器卡片核对地址和「4 首」。查看 `01-sync.png` 和 `01-sync.xml`。在全部曲库中还应能找到 Alpha、Bravo、Cedar、Delta。

## Gotchas

- 连接详情中的延迟会改变，不对毫秒数做断言。
- 具名场景中，根目录只包含一个子目录 `/music/`。保存连接和同步前的探测也会读取根目录，只有递归扫描读取子目录。两个账号返回相同的文件名和路径。测试不记录认证头。
- 本地服务只响应目录查询。没有音频、封面、真实账号或外部服务器。此结果不能用来判断播放是否正常。
