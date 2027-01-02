# 星弦发行手册

这份手册适用于 Android 项目根目录，目录里有 `gradlew`、`app/` 和 `releases/`。日常验证不会上传文件、推送标签、安装到个人手机或调用生产门户。签名和公开发布需要单独执行。

## 先区分要交付的包

| 用途 | Gradle 构建输出，位于 `app/build/outputs/` | 安装身份与更新方式 |
| --- | --- | --- |
| 日常试用 | `apk/debug/app-debug.apk` | `com.starchord.app.debug`，显示为星弦·测试。可以与正式版并存，只查询版本 |
| 直接安装 | `apk/release/app-release-unsigned.apk` | `com.starchord.app`，必须使用原正式证书签名。用户可以手动检查、确认下载和安装 |
| 商店侧检查 | `apk/store/app-store-unsigned.apk` | 未签名，仅供清单、原生库和渠道差异检查 |
| 商店提交准备 | `bundle/store/app-store.aab` | 未签名。没有应用内安装权限、更新入口或 APK 文件共享组件。提交需要商店配置、上传签名和审核 |

正式直发包和商店包共享应用 ID。先确认商店管理的**应用签名证书**与现有安装兼容，再承诺用户可跨渠道升级。上传密钥和设备上验证的应用签名密钥用途不同，详见 [Android 应用签名](https://developer.android.com/studio/publish/app-signing)。商店采用不同证书时，应先规划迁移并实测，不能把商店 APK 当作直发版的覆盖包。

## 接手和本地构建

在干净的检出目录记录 `git rev-parse HEAD`、`git status --short` 与上一个公开版的 APK 摘要。保留用户正在进行的改动。先跑受影响的旧版行为，再写能复现问题的测试。

需要 Git、Python 3.10+、JDK 21、Android SDK Platform 37.1 和 Build-Tools 37.0.0。Windows 使用 Git for Windows 自带的 Bash。在 Linux 或 macOS 上确认 `gradlew` 有执行权限。运行 `--docs` 的安装脚本测试需要 Bash 和 GNU coreutils。运行机需事先接受所需 Android SDK 许可，可用 [sdkmanager](https://developer.android.com/tools/sdkmanager) 检查。脚本可复用工作区旁的 `../toolchain/`，其他环境设置 `JAVA_HOME` 和 `ANDROID_HOME`。

```powershell
python -B tools/release_check.py doctor
python -B tools/release_check.py check
```

新环境优先使用仍有安全维护的 Python 版本。仓库保留 Python 3.10 的兼容检查。CI 的只读构建会分别用运行机的默认 Python 和 3.10 跑门户测试，共用经过摘要校验的 Navidrome 程序，各自使用临时数据目录。

首次构建需要下载依赖。检查商店包会从 [Google bundletool 1.18.3](https://github.com/google/bundletool/releases/tag/1.18.3) 获取工具，核对固定 SHA-256 后使用。也可设置 `BUNDLETOOL_JAR` 指向同一文件。已有依赖缓存时加 `--offline`。要包含手册、许可证工具、Linux 安装脚本的临时目录测试和本地 Navidrome 联调，先在独立 Python 环境安装[固定版本的依赖](https://pip.pypa.io/en/stable/topics/secure-installs/)，设置 `ND_TEST_BINARY` 指向经过校验的 Navidrome 0.66.0 可执行文件。Windows 还会识别并校验 `../toolchain/navidrome-0.66.0/navidrome.exe`。

```powershell
python -m pip install --require-hashes --only-binary=:all: -r tools/requirements-handbook.txt
python -B tools/release_check.py check --offline --docs --require-navidrome
```

检查包括发布脚本测试、门户测试、两组强制重跑的 JVM 测试、三种构建的 Lint、APK 检查及商店 AAB 验证。每次检查使用独立输出目录。报告在 `build/release-check/<本次时间>/summary.json`，本次验证的文件在同一目录的 `app/build/outputs/` 下。直接运行 Gradle 则使用仓库里的 `app/build/outputs/`。失败时看同目录下对应步骤的日志，跳过项需单独说明。`--workers 2` 适合内存有限的机器。若从旧检出升级后出现 `mipmap/ic_launcher` 资源缺失，重跑资源合并后再检查。

```powershell
.\gradlew.bat :app:mergeDebugResources --rerun :app:mergeReleaseResources --rerun :app:mergeStoreResources --rerun
```

构建工具默认使用 `https://music.lumastar.vip`。自建客户端先将 `STARCHORD_PORTAL_BASE_URL` 设为单一 HTTPS 来源，不能含账号、查询串或子路径。`STARCHORD_DEFAULT_FEEDBACK_URL` 允许单独指定含路径的 HTTPS 地址。额外下载来源用 `STARCHORD_APK_ORIGINS` 配置，以英文逗号分隔。将实际接收方和数据保留方式写进[数据与权限说明](PRIVACY.md)。

## 版本与设备验收

1. 在 `releases/versions.properties` 末尾追加一行 `版本码=主版本.次版本.修订号`，版本码和版本名都要递增。不要改写已发行的行。写好 `releases/v<版本名>.md`，检查升级路径和用户可见的行为变化。参考 [Android 版本管理](https://developer.android.com/studio/publish/versioning)。
2. 日常先跑 `accounts` 验证 WebDAV 账号隔离，再跑 `privacy` 观察回环门户的连接次数、用户授权与撤销、冷启动和重试。`compact` 用小屏、大字体和横竖屏切换验证首次扫描与反馈表单。`channels` 验证保留系统通知总权限、只关闭和恢复播放渠道的情况，需 API 33 及以上。每个场景都先运行对应的 `doctor`。使用独立模拟器和合成数据，不连接真实用户账号。
3. 要验证公开发行的 APK，保存旧版原文件和校验文件，核对发布来源。通过隔离的签名步骤生成新 APK。新文件名使用 `StarChord-<版本名>-release.apk`，校验文件为同名加 `.sha256`。核验通过后再执行覆盖安装。

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
python -B $verify doctor --scenario accounts
python -B $verify run --scenario accounts
python -B $verify doctor --scenario privacy
python -B $verify run --scenario privacy
python -B $verify doctor --scenario compact
python -B $verify run --scenario compact
$channelImage = "system-images;android-36;google_apis;x86_64"
python -B $verify doctor --scenario channels --image $channelImage
python -B $verify run --scenario channels --image $channelImage
```

以下示例中的路径指向保管的正式包和送签时的原始未签名文件。请替换为本次实际路径。`--unsigned` 会逐项比对内容，只允许签名新增的文件。只把已签名 APK 路径交给模拟器。Android SDK 的 `platform-tools`、`emulator` 和 `cmdline-tools/latest` 需已安装。

```powershell
$old = "../dist/internal/4.11.0-36-536fa542/StarChord-4.11.0-release.apk"
$new = "../dist/local/4.11.1/StarChord-4.11.1-release.apk"
$unsigned = "app/build/outputs/apk/release/app-release-unsigned.apk"
python -B .github/scripts/check_apk.py release $new --previous $old --tag v4.11.1 --checksum "$new.sha256" --unsigned $unsigned
if ($LASTEXITCODE) { throw "APK verification failed" }
$pair = @("--scenario", "upgrade", "--previous", $old, "--candidate", $new)
python -B $verify doctor @pair
if ($LASTEXITCODE) { throw "Device check failed" }
python -B $verify run @pair
```

`upgrade` 不带 APK 参数时会从固定的 4.10.1 提交和当前检出构建两个回环测试版。它只能证明测试版的数据迁移。带参数时会验证两份正式签名和版本顺序，确认临时设备离线后，按旧版安装、创建账号和歌单、收藏并暂停本机静音文件、覆盖安装、冷启动的顺序执行。脚本不卸载旧包，不清空数据。核对 `build/verification/<本次时间>/summary.json` 的摘要、播放秒数、收藏状态、曲目顺序、具名账号扫描及截图。

| 覆盖面 | 传给 doctor 和 run 的 `--image` | 重点 |
| --- | --- | --- |
| Android 8，最低版本 | `system-images;android-26;google_apis;x86_64` | 旧音频权限、授权恢复、安装签名和旧状态 |
| Android 11，默认镜像 | `system-images;android-30;google_apis;x86_64` | 媒体库、账号隔离和升级恢复 |
| Android 16，目标版本 | `system-images;android-36;google_apis;x86_64` | 分开的音频和通知权限、前后台与覆盖升级 |
| Android 17，16 KB 环境 | `system-images;android-37.1;google_apis_ps16k;x86_64` | 验证模拟器报告的实际页大小、启动和播放。记录模拟环境与真机的差异 |

这是验收清单。某个镜像的结果只以对应的证据为准。还需用真实 ARM64 设备确认蓝牙耳机、锁屏控制、后台下载、厂商省电策略和低存储情况。当前目标 API 36，保留最低 API 26。升级目标版本前复核 [Android 16 行为变更](https://developer.android.com/about/versions/16/behavior-changes-16)、[局域网访问权限](https://developer.android.com/privacy-and-security/local-network-permission)、[16 KB 页面](https://developer.android.com/guide/practices/page-sizes) 和 [Google Play 目标 API 要求](https://developer.android.com/google/play/requirements/target-sdk)。

## 商店分包安装测试

完成发行检查后，将下例的 `<本次时间>` 换成输出目录名。直接用 Gradle 构建时可用 `app/build/outputs/bundle/store/app-store.aab`。脚本先验证未签名 AAB，再用本地一次性测试证书为模拟器生成分包。它保留原始 AAB，不读取正式签名材料。核对 4 组截图和界面记录。设置和隐私页不应出现应用内更新入口，允许音频访问后应能播放并暂停本机静音样本。完整步骤位于源码的 `.agents/skills/verify-starchord/features/release.md`。

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
$bundle = "build/release-check/<本次时间>/app/build/outputs/bundle/store/app-store.aab"
$store = @("--scenario", "store", "--bundle", $bundle, "--image", "system-images;android-36;google_apis;x86_64")
python -B $verify doctor @store
if ($LASTEXITCODE) { throw "Store preflight failed" }
python -B $verify run @store
```

### 批量复验候选版本

有旧版正式 APK、同证书候选 APK 和本轮未签名 AAB 时，可一次运行全部 14 组设备验收。沿用上面已核验的 `$old`、`$new` 和 `$bundle`。一次只启动一台新模拟器。`--matrix` 自行选择镜像，不能与 `--image` 或 `--scenario` 混用。

```powershell
$verify = ".agents/skills/verify-starchord/scripts/verify.py"
$checks = @("--matrix", "all", "--previous", $old, "--candidate", $new, "--bundle", $bundle)
python -B $verify doctor @checks
if ($LASTEXITCODE) { throw "Matrix preflight failed" }
python -B $verify run @checks
if ($LASTEXITCODE) { throw "Device verification failed" }
```

| 系统镜像 | 场景 |
| --- | --- |
| `system-images;android-26;google_apis;x86_64` | `privacy-26`、`upgrade-26` |
| `system-images;android-30;google_apis;x86_64` | `accounts-30`、`anonymous-30`、`upgrade-30` |
| `system-images;android-36;google_apis;x86_64` | `privacy-36`、`channels-36`、`channels-release-36`、`channels-store-36`、`compact-36`、`upgrade-36`、`store-36` |
| `system-images;android-37.1;google_apis_ps16k;x86_64` | `upgrade-37.1`、`store-37.1`，实测页大小必须为 16384 字节 |

只复查部分入口时，按执行顺序把 `all` 换成表里的场景名。涉及 `upgrade` 时需要 `--previous` 和 `--candidate`，`channels-release-36` 只需 `--candidate`。`store` 场景和 `channels-store-36` 使用 `--bundle`。同一文件只传一次。比如仅检查授权和播放渠道时，把 `$checks` 改为 `@("--matrix", "privacy-36", "channels-36")`，重新执行 `doctor` 和 `run`。

脚本先复制输入包，在启动第一台设备前核对所选镜像、端口和包身份。`build/verification/matrix-*/summary.json` 汇总每组状态和证据目录名。中途失败即停止，其余标记 `PENDING`。同一渠道的安装文件发生变化也会中止。仅当汇总为 `PASS` 并且 `full` 为 `true` 时，才表示这一轮全部通过。单独复跑不会改写原来的失败记录。

### 分别检查三个版本的播放通知

`channels-36` 安装回环调试版，另两组使用签名候选和未签名 AAB。三组已包含在 `all` 中，也可单独复跑。

```powershell
$checks = @("--matrix", "channels-36", "channels-release-36", "channels-store-36",
            "--candidate", $new, "--bundle", $bundle)
python -B $verify doctor @checks
if ($LASTEXITCODE) { throw "Notification input check failed" }
python -B $verify run @checks
if ($LASTEXITCODE) { throw "Notification check failed" }
```

核对每份 `summary.json` 的 `artifact` 依次为 `debug`、`release`、`store`。直发版和商店版的 `sha256` 应与各自输入文件一致。各组保留应用总通知授权，单独关闭播放渠道后应显示「未开启」。再打开系统设置，恢复播放渠道。核对 `channels.importance` 从正值变成 0 后恢复、五组截图及对应界面树。

临时设备使用 720 × 1520 像素和 240 dpi，小屏场景另外切换为 360 × 640 dp 并放大字体。脚本在安装前检查实际尺寸、密度和桌面焦点。如果系统进程无响应，保留失败记录，确认主机资源充足后再用新设备复验。

## 商店提交前的公开页面

未配置公开页面时，商店 AAB 只用于内部测试。星弦支持在应用内注册云账号。按 [Google Play 的账号删除要求](https://support.google.com/googleplay/android-developer/answer/13327111?hl=zh-Hans)，需要在应用内提供申请入口，并让已卸载应用的人也能通过网页申请。还需填写[数据安全表单](https://support.google.com/googleplay/android-developer/answer/10787469?hl=zh-Hans)并提供隐私政策链接。

1. 运营方准备两个可以在外部浏览器打开的公开 HTTPS 页面。隐私政策注明应用名、运营者、联系渠道、数据用途、接收方、实际保留期限和删除方式。删除页说明申请步骤、身份核验、删除范围、保留项目及原因，提供可直接使用的申请表或联系渠道。不要求用户重新安装应用、发送密码或验证码。
2. 设置 `STARCHORD_PRIVACY_POLICY_URL` 与 `STARCHORD_ACCOUNT_DELETION_URL` 两个环境变量。线上构建使用同名 GitHub 仓库变量。使用以小写 `https://` 开头的已编码 ASCII 地址，不带账号、查询串、片段或令牌。两项均留空时不显示网页入口，CI 产物标为 `StarChord-Store-Test-Only-Unsigned-AAB`。只配置一项时，发行检查会中止。
3. 打包前后都运行下列预检。第一条检查配置，第二条会核对各渠道生成的配置字段，还会检查 APK 和 AAB 的代码里是否包含完整地址。查看本轮 `summary.json` 中的 `artifacts.bundle.publicLinksChecked`。预检不联网探测页面，也无法确认页面归属、实际内容、办理结果或平台审核状态。

```powershell
python -B tools/release_check.py doctor --offline --require-public-links
if ($LASTEXITCODE) { throw "Missing operator pages" }
python -B tools/release_check.py check --offline --docs --require-navidrome --require-public-links
```

4. 人工在 **我的 → 设置 → 隐私与权限 → 服务方页面** 核对两个入口及其目标地址。分别点取消和打开网页。用测试账号验证申请流程，再在没有安装应用的浏览器中复查。另行核验账号、反馈、邮件、备份和导出文件是否按运营方的承诺处理。商店控制台填写相同地址。

## 签名、发布和异常处置

- 公开发布前确认分发渠道、运营方身份、隐私联系与删除方式、受信任下载来源、真实设备验收和回退负责人。不要在反馈、代码、命令行参数、审查文本或日志中提供密钥和密码。保留候选 APK、校验文件、混淆映射、测试报告和对应源代码。
- PR 和普通主分支构建不使用正式密钥。CI 在 Linux 上校验并启动固定的 [Navidrome 0.66.0](https://github.com/navidrome/navidrome/releases/tag/v0.66.0) 临时实例，门户测试不允许跳过。在 `android-signing` 环境配置原有 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS` 和 `KEY_PASSWORD`，设置环境审批及分支、标签保护。可在主分支手动运行验签工作流。签名作业只拿未签名 APK，核对交接摘要，在独立作业签名后检查应用 ID、版本、签名方案、证书和对齐。正式证书 SHA-256 为 `9b6ea432cd6f14fc0ff7c47644990fed80f931f532b037c00939bb2a0f7957ad`。
- 仅发布 GitHub Release 时设置 `STARCHORD_GITHUB_ONLY=true`。需要同步门户时，参阅[二次改造与自建云曲库门户指南](SELF_HOST_CUSTOMIZE.md#configure-features)。推送 `v<版本名>` 标签会触发线上发布，必须在审核通过后执行。手动从主分支勾选 `publish_update` 会执行门户发布。不要把这两个入口当作构建预览。
- GitHub 作业通过 [gh api](https://cli.github.com/manual/gh_api) 查询已有版本，核对[发布状态](https://cli.github.com/manual/gh_release_view)，下载并逐字节比对 APK 和校验文件。查询失败、草稿、预发布或内容不一致时停止。已对外的 APK 不能在同一标签下换包。重复构建即使源码相同，也要看实际摘要。
- 若新版本有问题，停止进一步分发并通知维护者。保留用户已安装的应用及其数据。修正后发布使用同一签名、更高版本码的修复版，重新验证从受影响版本升级。旧版测试签名占用正式包名时，先保全原数据和原构建来源，避免卸载。签名不同的安装无法通过这条路径保留数据覆盖。
- 商店 AAB 未经上传密钥签署和平台审核前不可对外分发。核对商店的隐私表单、账号删除途径和[安装权限政策](https://support.google.com/googleplay/android-developer/answer/12085295?hl=en)。直发版不应被误作商店提交物。
