# 二次改造与自建云曲库门户指南

星弦源码内置了一个 **「星弦云曲库」** 入口（默认指向 `https://music.lumastar.vip`）。

- **如果你只是自己听歌**：不需要改源码，也不需要部署门户，直接在手机 App 里点「添加自定义服务器」连自己的 Navidrome 或 WebDAV 即可。
- **如果你想拿源码部署一整套属于自己的音乐平台**（自定义内置云曲库、开放用户注册、发放邀请码、收集反馈与建议、邮箱验证码找回密码、App 内推送新版本更新），请按本篇指南操作。

---

## 整体架构一览

```text
自建版星弦 App ──HTTPS──▶ 你的域名 (Caddy 443)
                            ├── /api/* /admin/* /downloads/* ──▶ 星弦门户 (127.0.0.1:4534)
                            │     (云曲库下发 / 注册 / 邀请码 / 邮箱找回 / 反馈 / 版本更新)
                            └── 其余路径 (/app/ /rest/*) ──────▶ Navidrome 音乐库 (127.0.0.1:4533)
```

---

<a id="deploy-portal"></a>

## 第一步：在云服务器部署你的门户服务端

### 1. 前置准备

- 一台 Linux 服务器（Ubuntu / Debian / CentOS 等，需 `systemd` 和 Python 3.10+）。
- 一个已经解析到这台服务器的域名（例如 `music.example.com`），安全组已放行 TCP `80` 和 `443`。
- 这台服务器本机已经能通过 `http://127.0.0.1:4533/app/` 访问到 Navidrome（不管是同机部署还是通过 [FRP 转发](SERVER_RELAY.md#https-domain) 映射过来的都可以）。

### 2. 一键安装门户

在云服务器的项目根目录执行：

```bash
sudo bash deploy/vps-https-feedback-setup.sh --domain music.example.com
```

验证服务是否正常启动：

```bash
systemctl is-active starchord-feedback.service
curl -fsS http://127.0.0.1:4534/ready
curl -fsS https://music.example.com/api/feedback/ready
```

### 3. 获取后台登录密码（管理员凭据）

安装脚本会自动生成两把随机密钥，分别存放在：
- **管理后台登录凭据**：`/etc/starchord-feedback/admin.token`
- **自动化发布 APK 凭据**：`/etc/starchord-feedback/publish.token`

查看后台登录凭据：

```bash
sudo cat /etc/starchord-feedback/admin.token
```

在浏览器打开 `https://music.example.com/admin/feedback`，把刚才看到的密钥粘贴进 **管理员凭据** 即可进入管理后台！（登录会话默认 20 分钟有效。）

> **如果服务器已经有其他反向代理（如 Nginx / 宝塔 / Cloudflare Tunnel）**：安装时把 `--domain ...` 换成 `--ip-only`，然后在你的反代里把 `/api/feedback*`、`/api/client-config`、`/api/register`、`/api/register/account`、`/api/app/*`、`/downloads/*`、`/admin/*` 转发到 `127.0.0.1:4534`，其余路径转发到 `127.0.0.1:4533`，并正确传递 `X-Forwarded-Proto: https`。

---

<a id="configure-features"></a>

## 第二步：配置云曲库、注册、邀请码、反馈、邮箱和更新

门户的所有业务开关都通过一个配置文件 `/etc/starchord-feedback/portal.env` 统一管理。

### 1. 创建统一配置文件并绑定到服务

```bash
# 创建仅 root 可读的配置文件
sudo install -m 0600 /dev/null /etc/starchord-feedback/portal.env
sudo nano /etc/starchord-feedback/portal.env
```

按你的需要粘贴下面内容（把域名、账号和密码改成你自己的）：

```ini
# === 基础云曲库配置 ===
STARCHORD_PORTAL_BASE_URL=https://music.example.com
LIBRARY_BASE_URL=https://music.example.com
LIBRARY_NAME="我的云曲库"
NAVIDROME_INTERNAL_URL=http://127.0.0.1:4533

# === 自助注册与邀请码 ===
REGISTRATION_ENABLED=true
INVITE_CODE_REQUIRED=true
NAVIDROME_ADMIN_USER=你的Navidrome管理员账号
NAVIDROME_ADMIN_PASS=你的Navidrome管理员密码
# 可选：指定新注册用户默认能看到的曲库 ID（不填则沿用 Navidrome 默认设置）
# NAVIDROME_LIBRARY_IDS=1

# === 可选：反馈 Webhook 推送 ===
# WEBHOOK_URL_FILE=/etc/starchord-feedback/webhook.url

# === 可选：邮箱 SMTP 找回密码（完成下方“配置邮箱”后再取消注释） ===
# ACCOUNT_MAIL_CONFIG=/etc/starchord-feedback/account-mail.json
```

让 `starchord-feedback.service` 加载这份配置文件：

```bash
sudo mkdir -p /etc/systemd/system/starchord-feedback.service.d
sudo tee /etc/systemd/system/starchord-feedback.service.d/portal.conf > /dev/null <<'EOF'
[Service]
EnvironmentFile=/etc/starchord-feedback/portal.env
EOF

sudo systemctl daemon-reload
sudo systemctl restart starchord-feedback.service
```

验证配置是否生效：

```bash
curl -fsS https://music.example.com/api/client-config
```

看到返回的 JSON 里 `libraryBaseUrl`、`libraryName`、`registrationEnabled`、`inviteCodeRequired` 与你填的一致，就配置成功了！

---

### 2. 管理用户注册与邀请码

1. 上一步在 `portal.env` 里填好 `NAVIDROME_ADMIN_USER`、`NAVIDROME_ADMIN_PASS`，并把 `REGISTRATION_ENABLED=true`、`INVITE_CODE_REQUIRED=true` 后重启服务。
2. 登录管理后台 `https://music.example.com/admin/feedback`，找到 **邀请码管理**：
   - 选择单个邀请码的**可用次数**、**有效期**和**生成数量**，点击 **一键生成邀请码**。
   - 把邀请码发给朋友，朋友在 App 里点 **星弦云曲库 → 注册账号**，输入邀请码即可自动在你的 Navidrome 里创建普通听歌账号。
   - 随时可以在后台**作废**某个邀请码，或者在 `portal.env` 里把 `REGISTRATION_ENABLED=false` 重启服务来暂停全部注册。

*(如果不想用邀请码、想完全开放自由注册，把 `INVITE_CODE_REQUIRED=false` 重启即可，但公网建议保持开启防刷号。)*

---

### 3. 接收与管理「反馈与建议」

1. 门户部署好后，**Bug 反馈**和**缺歌登记**功能已经自动开启。
2. 登录管理后台 `https://music.example.com/admin/feedback`，可以直接按「仅 Bug / 仅缺歌 / 仅待处理」筛选、标记已处理、导出 JSON 或删除记录。
3. **可选：新反馈实时推送到手机（Webhook）**：
   - 把钉钉 / 飞书 / 企业微信 / Bark 等 Webhook 地址写入文件：
     ```bash
     sudo sh -c 'printf "%s" "https://你的Webhook地址" > /etc/starchord-feedback/webhook.url'
     sudo chown starchord-feedback:starchord-feedback /etc/starchord-feedback/webhook.url
     sudo chmod 600 /etc/starchord-feedback/webhook.url
     ```
   - 在 `/etc/starchord-feedback/portal.env` 里取消注释 `WEBHOOK_URL_FILE=/etc/starchord-feedback/webhook.url` 并重启服务即可。

---

### 4. 配置邮箱（SMTP 绑定与找回密码）

配置好邮箱后，用户可以在 App 的 **账号管理 · 邮箱与密码** 中绑定找回邮箱，忘记密码时直接收 8 位验证码自助重置密码。

1. **先准备发件邮箱的 SMTP 信息**（以常用邮箱为例）：
   - **QQ 邮箱**：主机 `smtp.qq.com`，方式 `ssl`，端口 `465`。在 QQ 邮箱网页版「设置 → 账户 → POP3/SMTP 服务」开启并生成 **16 位授权码**（不是 QQ 密码！）。
   - **网易 163 邮箱**：主机 `smtp.163.com`，方式 `ssl`，端口 `465`，同样使用邮箱设置里生成的授权码。
   - **Gmail**：主机 `smtp.gmail.com`，方式 `ssl`，端口 `465`，使用 Google 账号的「应用专用密码」。
2. 在云服务器项目目录运行交互式向导：

```bash
sudo python3 deploy/feedback-server/configure_account_mail.py
```

按提示输入 SMTP 主机、方式（`ssl` 或 `starttls`）、端口、发件邮箱和授权码。看到 `MAIL_CONFIG_CREATED` 即表示配置已安全写入 `/etc/starchord-feedback/account-mail.json`。

3. 在 `/etc/starchord-feedback/portal.env` 中加入（或取消注释）：

```ini
ACCOUNT_MAIL_CONFIG=/etc/starchord-feedback/account-mail.json
```

4. 重启服务并检查邮箱状态：

```bash
sudo systemctl restart starchord-feedback.service
curl -fsS -H 'Content-Type: application/json' --data '{"action":"info"}' https://music.example.com/api/register/account
```

返回内容里出现 `"mailReady": true` 就成功了！建议马上用测试账号在 App 里实际绑一次邮箱并收一封验证码验证。

> **重要**：`/etc/starchord-feedback/account-mail.json` 里自动生成了一个 `secret` 密钥，用来校验已绑定的邮箱记录。**以后迁移服务器时务必备份这份文件**，详见 [备份与恢复指南](BACKUP_RESTORE.md)。

---

### 5. 配置应用内版本更新推送

你有两种发布新版本 APK 的方式：
- **手动后台发布（最简单）**：把你打好的正式签名 APK 上传到可访问的 HTTPS 下载地址（或通过 `deploy/publish_update.py` 上传到门户 `/downloads/`），然后登录管理后台 → **版本推送**，填写版本码、版本号、APK 的 SHA-256、下载直链和更新说明，点发布即可。
- **GitHub Actions 自动发布**：在你的 GitHub 仓库配置 `STARCHORD_PORTAL_BASE_URL`、`PORTAL_BASE_URL` 变量，以及 `portal-release` 环境密钥 `PORTAL_PUBLISH_TOKEN`（填入 `/etc/starchord-feedback/publish.token` 的值），推送版本标签即可自动编译签名并推送到门户。如果用 Cloudflare R2 托管 APK，再补充配置 `R2_*` 系列变量并把 R2 域名加入 `STARCHORD_APK_ORIGINS`。

---

<a id="customize-android"></a>

## 第三步：改造 Android 源码并打包自己的 App

**注意**：服务端改完配置后，旧 APK 里写死的还是原域名。必须用你自己的域名重新编译 APK！

### 1. 一条命令指定你自己的门户域名并打包

在电脑上装好 JDK 21 和 Android SDK 后，在 `android` 项目根目录执行（把 `https://music.example.com` 换成你的域名，不要带末尾斜杠或路径）：

**Windows PowerShell：**
```powershell
# 编译测试版（可与原版共存）
.\gradlew.bat "-Pstarchord.portalBaseUrl=https://music.example.com" :app:assembleDebug

# 编译正式版（配好下方签名后使用）
.\gradlew.bat "-Pstarchord.portalBaseUrl=https://music.example.com" -Pstarchord.signRelease=true :app:assembleRelease
```

**Linux / macOS：**
```bash
./gradlew -Pstarchord.portalBaseUrl=https://music.example.com :app:assembleDebug
```

> 传入 `starchord.portalBaseUrl` 后，内置云曲库配置接口、自助注册接口、邮箱找回接口、检查更新接口以及**反馈与建议接口**（默认自动拼成 `<你的域名>/api/feedback`）都会自动切换到你自己的服务器！

### 2. 常见二次改造位置速查表

如果你想进一步把品牌、包名、签名彻底改成自己的，改下面对应文件即可：

| 你想改什么 | 修改哪个文件 | 说明 |
| --- | --- | --- |
| **默认门户 / 反馈域名** | `app/build.gradle.kts` | 搜索 `https://music.lumastar.vip` 改成你的默认域名（也可打包时通过 `-Pstarchord.portalBaseUrl=...` 或环境变量 `STARCHORD_PORTAL_BASE_URL` 覆盖） |
| **额外信任的 APK 下载域名** | `app/build.gradle.kts` | 通过 `-Pstarchord.apkOrigins=https://cdn.example.com` 或 `STARCHORD_APK_ORIGINS` 指定（如使用 R2 或外部网盘直链） |
| **App 显示名称** | `app/src/main/res/values-zh-rCN/strings.xml` 和 `app/src/main/res/values/strings.xml` | 修改 `<string name="app_name">星弦</string>` |
| **内置云曲库默认名称** | `core-music/src/main/kotlin/com/starchord/app/core/portal/PortalProtocol.kt` | 修改 `DEFAULT_LIBRARY_NAME`（服务端 `LIBRARY_NAME` 也会覆盖显示名） |
| **包名（避免和原版冲突）** | `app/build.gradle.kts` | 修改 `defaultConfig` 下的 `applicationId = "com.starchord.app"` |
| **你自己的正式签名密钥** | 项目根目录 `keystore.properties` | 复制 `keystore.properties.example` 改名为 `keystore.properties`，填入你用 `keytool` 生成的 `.jks` 路径和密码（切勿提交到公开仓库！） |
| **隐私政策 / 账号删除页** | 环境变量 | 上架应用商店时设置 `STARCHORD_PRIVACY_POLICY_URL` 和 `STARCHORD_ACCOUNT_DELETION_URL` |
| **（高级）放开公网明文 HTTP** | `core-music/src/main/kotlin/com/starchord/app/core/remote/LibraryTransport.kt` | 客户端默认禁止公网 `http://` 以防密码泄露，如二次开发明确需要调整规则，请查看此文件中的 `isLocalHttp` 与 `allowed` |

打包完成后，APK 输出在 `app/build/outputs/apk/` 目录下。装到手机上后，打开 **我的 → 设置 → 隐私与权限** 确认显示的门户域名已经变成你的域名，再完整测试一次「注册 → 同步听歌 → 绑邮箱 → 提反馈 → 查更新」。

---

<a id="uninstall-portal"></a>

## 第四步：卸载门户服务与清理文件

### 门户在服务器上装了哪些东西？

| 组件 | 路径 / 名称 | 说明 |
| --- | --- | --- |
| 系统服务 | `starchord-feedback.service`（`/etc/systemd/system/starchord-feedback.service` 及 `.service.d/`） | 门户后台守护进程 |
| 门户程序 | `/opt/starchord-feedback/` | Python 服务端脚本 |
| 配置与密钥 | `/etc/starchord-feedback/` | `portal.env`、`admin.token`、`publish.token`、`account-mail.json`、`webhook.url` |
| 数据库与 APK | `/var/lib/starchord-feedback/` | 反馈、邀请码 SQLite 数据库与托管的 APK |
| 专用系统用户 | `starchord-feedback` | 门户运行账户 |
| Caddy 路由 | `/etc/caddy/starchord.caddy` | HTTPS 反向代理配置 |

### 方法 1：一键卸载（推荐）

卸载前如需保留数据，请先看 [备份与恢复指南](BACKUP_RESTORE.md)。

```bash
# 交互式选择卸载项（可选择保留配置与数据，或彻底删除）
sudo bash deploy/vps-uninstall-all.sh

# 或命令行直接只卸载门户并彻底删除所有配置和数据
sudo bash deploy/vps-uninstall-all.sh --portal --purge-data
```

*(如果连整站域名也不用了，再加 `--caddy-site` 即可自动撤掉星弦的 Caddy 路由，不影响服务器上其他网站。)*

### 方法 2：纯手动逐条卸载

```bash
# 1. 停止并禁用门户服务
sudo systemctl disable --now starchord-feedback.service

# 2. 移除服务单元文件
sudo rm -f /etc/systemd/system/starchord-feedback.service
sudo rm -rf /etc/systemd/system/starchord-feedback.service.d
sudo systemctl daemon-reload

# 3. 删除程序目录（如要保留配置和数据，跳过第 4 步）
sudo rm -rf /opt/starchord-feedback

# 4. 彻底删除配置、密钥、数据库与专用账户（确认已备份再执行！）
sudo rm -rf /etc/starchord-feedback /var/lib/starchord-feedback
sudo userdel starchord-feedback 2>/dev/null || true

# 5. 如不再保留该域名，移除 Caddy 路由并重载
sudo rm -f /etc/caddy/starchord.caddy
sudo sed -i '\|import /etc/caddy/starchord.caddy|d' /etc/caddy/Caddyfile
sudo systemctl reload caddy 2>/dev/null || true
```
