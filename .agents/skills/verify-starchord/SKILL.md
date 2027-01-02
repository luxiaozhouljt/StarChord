---
name: verify-starchord
description: 在临时 Android 模拟器验证星弦 StarChord 的音频与通知授权、门户联网、WebDAV 同步、歌单编辑、账号隔离、冷启动恢复、APK 覆盖升级和商店 AAB 分包安装。用于修改对应代码前后的行为对照和回归排查。
---

# 验证星弦 Android 客户端

先读[场景索引](features/README.md)，选出本次改动影响的入口。在含有 `gradlew.bat` 的源码根目录运行命令。在一份检出中按顺序构建，避免两个构建共用输出。

## Doctor

需要 Python 3.10+、JDK 21、已缓存的 Gradle 依赖、Android 37.1 编译平台、Build-Tools 37.0.0、ADB，以及可用的 Android Emulator、命令行工具和所选系统镜像。默认使用 `system-images;android-30;google_apis;x86_64`。其他镜像请在 doctor 和 run 传入相同的 `--image`，示例见[发行手册](../../../docs/RELEASE.md)。

脚本优先使用相邻的 `../toolchain` 中的 JDK、SDK 和 Gradle 缓存。模拟器可以来自另一份 SDK。此时将 `STARCHORD_EMULATOR_SDK` 设为包含 `emulator` 和 `system-images` 的目录，或在命令末尾加 `--emulator-sdk` 和该目录的完整路径。

```powershell
python -B .agents/skills/verify-starchord/scripts/verify.py doctor
```

此命令检查本机工具、镜像和设备列表。若传入两份正式 APK，另核对签名、包名和版本。每次启动新模拟器前运行一次。若默认的 5582 已有设备，给检查与运行命令都加 `--port 5576` 或其他空闲偶数端口。保留原设备及其中的数据。

## Launch

匿名歌单回归使用原来的命令。

```powershell
python -B .agents/skills/verify-starchord/scripts/verify.py run
```

账号隔离和恢复需要从第一次连接就使用具名身份。单独运行下列命令，它会重复歌单回归并继续换账号。两条命令互不依赖。

```powershell
python -B .agents/skills/verify-starchord/scripts/verify.py run --scenario accounts
```

首次使用体验和隐私回归用 `privacy`。授权后单独关闭和恢复播放通知渠道用 `channels`（API 33 及以上）。小屏、大字体和旋转用 `compact`。升级用 `upgrade`。商店分包安装用 `store` 和 `--bundle`。场景的证据要求和命令见[权限、联网与覆盖升级](features/release.md)。

`store` 使用传入的商店包，指定两份正式 APK 的 `upgrade` 使用这两个安装包。其余场景离线构建指向回环地址的 Debug 包，在新建的 Pixel 4 模拟器中检查设备名称、空白安装状态和安装版本。包名为 `com.starchord.app.debug`。启动后必须能看到「发现」和「我的」。在 `actions.txt` 中核对应用身份与冷启动记录。

要复验同一候选的全部入口，使用[发行手册的批量复验](../../../docs/RELEASE.md#批量复验候选版本)。先 `doctor --matrix all`，再 `run --matrix all`。这两个命令都需要 `--previous`、`--candidate` 和 `--bundle`。按需选取 `--matrix privacy-36 channels-36` 等组合。`channels-36` 使用回环调试版，`channels-release-36` 使用 `--candidate` 指定的直发版，`channels-store-36` 使用 `--bundle` 指定的商店测试包。执行中请保持检出内容不变。

## Drive

匿名与 `accounts` 歌单场景各自在独立临时设备上依次执行以下步骤。

1. [添加 WebDAV 服务器](features/webdav.md)，核对四条虚构的目录记录。
2. [新建和编辑 StarMix](features/playlist.md)，先移除正常条目 Delta。
3. [移除服务器并处理不可用曲目](features/detached.md)，移除 Bravo，强制停止应用并从桌面入口重新启动。再次打开歌单，应仅剩 Alpha、Cedar，顺序不变且仍不可用。
4. 仅 `accounts` 继续[账号切换与恢复](features/detached.md#账号切换与恢复)。乙同步四条同路径记录后不能恢复甲的歌单。重连甲后，先暂缓返回目录，确认两行仍不可用。放行后应只恢复 Alpha 和 Cedar，再次冷启动复查。

本机服务只提供目录元数据。具名场景只用两个虚构用户名和空密码，服务按阶段核对请求的身份。`upgrade` 另用临时随机密码和静音音频覆盖播放与安装。真实云端登录和真机兼容性需要独立验证。

## Evidence

批量运行的 `build/verification/matrix-*/summary.json` 会区分每组已通过、运行中、失败和待执行的记录。先核对 `status`、`full` 和每组摘要，再到 `evidence` 对应的同级目录查看截图和动作。

每次运行都会输出独立目录 `build/verification/日期-时间-微秒/`。使用本次打印的路径，对照修改前后两次结果，避免拿旧的通过记录当作新结果。

- `summary.json` 记录状态、Git 提交、安装版本、APK 或 AAB 摘要及失败原因。工作区有改动时，另记 `git status --short`。
- `actions.txt` 包含动作和实际曲目顺序。匿名场景有 6 组 PNG 与 XML，具名场景有 11 组。具名测试的第 9 组必须采集于目录暂停和放行两条日志之间。
- `requests.json` 按请求记录所属阶段、账号代号和请求类别，不记录认证头。`probe` 为浅层检测，`root` 包含根目录连接测试。具名场景只以 `scan`（读取唯一的子目录）统计完整扫描。比较 `summary.json` 的 `scans` 和上次同场景结果，首次同步、乙同步、甲重连与最后冷启动各 1 次，两次从歌单移除各 0 次。其他时段的轮询保留在原始记录中。
- 只有命令退出码为 0、状态为 `PASS` 且证据齐全才算通过。失败时先看动作记录、失败截图及 XML。处于输入表单时跳过失败截图。构建和启动问题分别查看 `build.log`、`boot.log`。
- 项目已忽略 `build/`。需要长期保留时，在执行 Gradle clean 前另存证据。回复时给出实际结果、未覆盖的入口和证据链接。

## Cleanup

正常结束或出现异常时，脚本释放本次 ADB 反向转发、关闭本地服务并回收自建模拟器和临时数据。保留证据。若宿主强行中断，先用 `adb devices` 和 `adb -s emulator-5582 emu avd name` 核对本次日志中的端口和随机名称，确认完全匹配后才结束该实例。

## Helpers

- `scripts/verify.py` 是唯一入口，负责构建、创建临时设备、校验安装和清理。
- `scripts/verification.gradle` 只将验证用的应用构建输出重定向到 `build/verify-starchord/app/`。
- `scripts/catalog.py` 在本机随机端口响应 WebDAV 目录查询，核对身份并控制原账号目录何时返回。
- `scripts/playlist.py` 读取 Android 无障碍界面树，按控件名称和所在行执行操作，校验顺序并截图。填写服务器信息后先收起软键盘，重新读取位置并确认本地 HTTP 选项，再点保存。
- `scripts/compact.py` 测试小屏、大字体、首次授权以及反馈草稿的保留与清除。
- `scripts/channels.py` 在保留应用通知权限的情况下，检查单独关闭播放渠道后回到应用时的状态和设置入口。
- `scripts/privacy.py` 只记录临时门户的连接阶段。`scripts/local_audio.py` 给系统音频库放入两分钟的静音文件。
- `scripts/upgrade.py` 检查网络隔离、覆盖安装与重启后的账号和用户状态。
- `scripts/store.py` 在本机从未签名 AAB 生成分包，只使用一次性测试证书。x86_64 分包在离线模拟器中安装，另外三种 ARM 配置仅检查包内容和签名。

另行运行 `python -B tools/release_check.py check --offline`，核对核心模块单元测试、应用单元测试、三个渠道的 Lint 和打包结果。界面检查与这些检查分开报告。
