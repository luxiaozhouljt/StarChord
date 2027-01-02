# 权限、联网与覆盖升级

从仓库根目录运行。每次启动时先用相同参数运行 `doctor`。一个端口只能用于一台新模拟器。每份检出内的 Gradle 构建按顺序执行。所有设备操作固定到本次创建且名称匹配的实例。

所有场景都先开启飞行模式，核对系统报告 Wi-Fi 已关闭，再确认没有默认网络和可用的 IPv4、IPv6 对外路由。旧系统从英文版系统设置开启飞行模式。模拟器仍可通过 ADB 反向转发连接本机测试服务。

## 本机使用与门户访问

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
$image = "system-images;android-36;google_apis;x86_64"
python -B $verify doctor --scenario privacy --image $image
if ($LASTEXITCODE) { throw "Device check failed" }
python -B $verify run --scenario privacy --image $image
```

脚本将测试包的门户与反馈地址固定到 `https://127.0.0.1:18763`，只记录发起 TLS 连接的阶段，不完成握手，不保存请求内容。`connections.json` 不代表整个系统的网络流量。

| 证据 | 验收条件 |
| --- | --- |
| 01 至 05 | 冷启动不弹授权。拒绝扫描后可继续使用自建入口。自动检查和反馈设备信息默认关闭。进入自建曲库、回前台、打开反馈表单均未尝试连接测试门户 |
| 06 至 07 | 手动检查和开启开关时能观测到请求，失败后立即重启仍遵守间隔。关闭后再启动，选择仍保留 |
| 08 至 10 | API 33 起主动点通知管理后拒绝。进入系统应用详情，通过模拟器授予音频权限，返回应用看到已允许及本机样本。撤销权限后再启动，返回空曲库状态 |
| 11 至 12 | 用户主动打开内置账号页后出现配置请求。服务不可用时显示重试入口，点击后再次收到请求 |

## 播放通知渠道

选择 API 33 或更新的镜像。此场景使用新建的临时设备，系统设置页支持英文和简体中文的渠道名称。

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
$image = "system-images;android-36;google_apis;x86_64"
python -B $verify doctor --scenario channels --image $image
if ($LASTEXITCODE) { throw "Device check failed" }
python -B $verify run --scenario channels --image $image
```

默认安装回环调试版。要核对准备交付的文件，在上面两条命令后都加同一个参数。直发版用 `--candidate $new`，商店版用 `--bundle $bundle`。不要同时传两种包，也不要传旧包。`doctor` 先校验输入，`run` 使用单独的临时副本再次核验后离线安装。`summary.json` 的 `artifact` 应为 `debug`、`release` 或 `store`。商店版的 `sha256` 指原始 AAB，分包仅用临时证书签名。

1. 播放并暂停本机静音样本，重启应用，在「隐私与权限」点「通知管理」并允许通知。捕获 `01`。
2. 在系统设置确认「播放控制」渠道已开启，捕获 `02`。只关闭这个渠道。返回应用，系统总权限仍然允许，应用应显示「未开启」。捕获 `03`。
3. 点「通知管理」进入系统的应用通知设置，捕获 `04`。返回后重新开启播放渠道，再次回到应用必须显示「已开启」。捕获 `05`。脚本核对「通知管理」所在行的状态和系统返回的渠道重要性。`summary.json` 里的 `channels.importance` 应从正值变为 0，再恢复为正值。

## 小屏与大字体

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
$image = "system-images;android-36;google_apis;x86_64"
python -B $verify doctor --scenario compact --image $image
if ($LASTEXITCODE) { throw "Device check failed" }
python -B $verify run --scenario compact --image $image
```

- `01` 至 `04` 在 720 × 1280 像素、320 dpi、字体比例 1.3 的设备上，确认首次允许读取音频后可看见静音样本，隐私页能滚动到「管理数据」。
- `05` 至 `06` 分别预览配置在回环地址的隐私政策、云账号删除申请网址，核对隐私政策预览在旋转后仍可见，再点取消。验证页面未主动打开，不涉及真实账号或删除操作。
- `07` 至 `10` 用虚构反馈草稿勾选设备信息，旋转至横屏再返回，确认草稿与勾选仍在。点击取消并重新打开，草稿应为空，勾选应恢复关闭。整个过程不提交反馈，测试门户不应收到连接。

## 商店分包安装

需要已缓存的 [bundletool](https://developer.android.com/tools/bundletool) 和 JDK 中的 `keytool`。使用本次检查输出的未签名 AAB，路径示例见[发行手册](../../../../docs/RELEASE.md)。`doctor` 和 `run` 各自检查传入的 AAB。`run` 对同一份临时副本完成校验、生成分包和安装。

- 保持模拟器离线。按 x86_64、360 dpi、英文及简体中文配置选择分包，使用一次性测试证书签名。脚本不修改原包，临时签名材料和分包在安装后清除。
- `01` 至 `03` 查看首屏、设置与隐私页。安装版本及分包数必须匹配，应用不得声明安装其他应用的权限。设置中不能有「检查更新」，隐私页中不能有「自动检查更新」。
- `04` 重启后点击「扫描本机」，在系统对话框授权，播放两分钟的静音样本并暂停。核对标题和时长。此场景只在 x86_64 临时设备检查全新安装、界面和本机播放，不验证商店实际下发、签名迁移或审核。
- 设备回收后，从同一份 AAB 生成另外三组分包。`summary.json` 的 `armSplitChecks` 记录 API 26 的 armeabi-v7a 以及 API 36 和 37 的 arm64-v8a。逐份校验签名、应用 ID、安装权限和 16 KB 对齐，每组需包含正确的基础包和对应架构的原生库。这些属于静态检查，仍需独立的 ARM 真机测试。

## 旧版升级

未指定安装包的 `upgrade` 需要 Git 历史中存在 `v4.10.1` 对应的提交，以及可离线构建旧版的依赖缓存。脚本读取该提交的独立归档，原检出保持不动。要验证正式版请按[发行手册](../../../../docs/RELEASE.md)给 `doctor` 和 `run` 同时传 `--previous` 与 `--candidate`。只传其中之一会中止。

- 启动应用前开启飞行模式。Android 8 镜像通过系统设置中的 `Airplane mode` 切换，使用原始英文界面。确认系统无默认网络，检查 IPv4 与 IPv6 对保留测试地址的路由。检查不向这些地址发包。只有回环 WebDAV 使用 ADB 反向转发。
- 测试服务提供四个虚构的文件名。用临时用户名和每次生成的密码进行认证，不记录认证头。`01`、`02` 验证旧版同步及 StarMix 歌单内的 Alpha、Cedar 顺序。
- `fixtures/StarProbe.flac` 是 44.1 kHz、单声道、16 位的全零 PCM 静音样本，时长 120 秒。Android 媒体库必须返回正确时长。`03` 记录旧版收藏和暂停位置。在 API 33 起测试前为旧版授权通知，避免其启动弹窗干扰升级。通知默认行为由 `privacy` 单独验证。
- `04` 至 `07` 验证覆盖安装后保留音频访问、收藏、暂停状态、歌单和账号，进度差不超过 2 秒。升级后和再启动后均需完成原账号认证的目录读取。以 `requests.json`、`actions.txt` 和 `summary.json` 为准。
- `08` 冷启动后进入设置，确认直发版可以手动检查，音频访问仍是已允许，旧用户的「自动检查更新」默认关闭。
- 本场景不打开真实门户，不验证生产推送、系统安装授权对话框或用户登录真实服务的结果。
