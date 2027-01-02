# 备份与恢复指南

换电脑、换服务器、重装系统或升级版本之前，**务必先做好备份**。  
这份指南把所有需要备份的文件单独整理出来，照着做就能无损迁移，**账号、收藏、歌单、反馈、邀请码和已绑定的找回邮箱一个都不会丢**。

> **安全提醒**：备份文件里包含你的 `frp` 密钥、后台登录凭据和邮箱授权码，请存到**仅自己可见的私密硬盘或加密压缩包**里，切勿发到公开群聊或公开网盘链接。

---

## 备份清单总览

| 你用了什么 | 必须备份的东西 | 丢了会怎样 |
| --- | --- | --- |
| **本地音乐库（Windows / Linux / NAS）** | 1. 原始音乐文件夹<br>2. Navidrome 的 `data` 文件夹（整个目录！）<br>3. `navidrome.toml` 和 `frpc.toml` | 丢了 `data` 文件夹，所有 Navidrome 账号、歌单、红心收藏和播放记录都会清空 |
| **云服务器转发（FRP + Caddy）** | 1. `/opt/xingxian-frp/frps.toml`<br>2. `/etc/caddy/Caddyfile` 和 `/etc/caddy/starchord.caddy` | 只是重配麻烦，不丢歌曲和歌单 |
| **星弦自建门户（二次改造用）** | 1. `/var/lib/starchord-feedback`（用快照工具备）<br>2. `/etc/starchord-feedback`（含 `portal.env`、令牌和 `account-mail.json`） | 丢了会失去反馈记录、邀请码和已验证找回邮箱的绑定关系 |
| **手机端星弦 App** | 远程曲库数据都在服务器里；仅手机本地自建的歌单建议提前在 App 里导出 | 卸载 App 会删本机离线下载和本机歌单，但**不会删手机里的原音频文件** |

---

<a id="windows-backup"></a>

## 一、Windows 音乐库备份与恢复

### 1. 备份步骤

1. **先停止音乐库服务（非常重要！）**：  
   打开安装目录（默认 `D:\StarChord-Server`），**双击 `停止音乐库.bat`**。  
   *(一定要停服再复制数据库，否则正在写入的 `navidrome.db` 可能损坏！)*
2. **复制整个数据与配置目录到另一块盘或 U 盘**：
   - 最简单的方法：直接把 `D:\StarChord-Server\data`、`navidrome.toml`、`frpc.toml`（如果有）右键复制到备份盘，例如 `E:\StarChord-Backup\20270102\`。
   - 或者在 CMD 里用命令整目录安全复制（不会覆盖或删原文件）：

```bat
robocopy "D:\StarChord-Server\data" "E:\StarChord-Backup\data" /E /COPY:DAT /DCOPY:DAT /XJ /R:1 /W:1
copy "D:\StarChord-Server\navidrome.toml" "E:\StarChord-Backup\"
if exist "D:\StarChord-Server\frpc.toml" copy "D:\StarChord-Server\frpc.toml" "E:\StarChord-Backup\"
```

   > **重要**：复制 `data` 文件夹时，一定要**整文件夹复制**，不要只挑 `navidrome.db` 一个文件（同目录下的 `navidrome.db-wal` 和 `navidrome.db-shm` 也要一起保留）。
3. **音乐原文件**：建议定期把你的音乐文件夹（如 `D:\Music`）同步备份到移动硬盘或 NAS。
4. 备份完后，双击 `启动音乐库.bat` 恢复正常使用。

### 2. 换电脑 / 重装后如何恢复

1. 在新电脑上先把音乐文件放到指定路径（尽量保持文件夹结构一致）。
2. 双击 `deploy/Windows一键安装音乐库.bat` 装好新程序（此时网页如果弹出「创建管理员」页面，**先不要建号！直接关掉浏览器**）。
3. 双击新安装目录里的 **`停止音乐库.bat`** 停掉服务。
4. 把备份的 **`data` 文件夹** 完整覆盖到新安装目录的 `data` 文件夹（先清空新目录里刚生成的空 `data`）。
5. 如果有旧的 `frpc.toml` 并且服务器没变，也复制回来；检查新目录里的 `navidrome.toml`，确认 `MusicFolder` 指向你新电脑上的音乐路径。
6. 双击 **`启动音乐库.bat`**，浏览器打开 `http://127.0.0.1:4533/app/`：
   - 看到直接是**登录界面**（不是首次创建管理员界面），用原来的账号密码登录，确认歌单和收藏都在，就完美恢复了！

---

<a id="docker-backup"></a>

## 二、Linux / NAS（Docker）音乐库备份与恢复

### 1. 备份步骤

进入部署目录（NAS 用户可直接在图形界面先停止容器，再把 `navidrome-data` 文件夹打包下载）：

```bash
cd ~/starchord-library

# 1. 先暂停容器，保证数据库静止
docker compose stop

# 2. 打包备份数据库和配置（不打包音乐原文件）
tar -czf ~/starchord-library-backup-$(date +%Y%m%d).tar.gz \
  navidrome-data docker-compose.yml .env $([ -f frpc.toml ] && echo frpc.toml)

# 3. 恢复运行
docker compose start
```

### 2. 恢复步骤

```bash
mkdir -p ~/starchord-library
tar -xzf ~/starchord-library-backup-日期.tar.gz -C ~/starchord-library
cd ~/starchord-library
# 检查 .env 里的 MUSIC_DIR 路径在新机器上是否正确
cat .env
# 启动服务
docker compose up -d
```

---

<a id="vps-backup"></a>

## 三、Linux 云服务器备份与恢复（转发 + 门户）

### 1. 备份转发与 Caddy 配置

```bash
BACKUP_DIR="/root/starchord-vps-backup-$(date +%Y%m%d)"
sudo mkdir -m 700 -p "$BACKUP_DIR"

# 备份 FRP 配置（如果装了转发）
sudo [ -f /opt/xingxian-frp/frps.toml ] && sudo cp -p /opt/xingxian-frp/frps.toml "$BACKUP_DIR/"

# 备份 Caddy 站点配置（如果装了 Caddy）
sudo [ -f /etc/caddy/Caddyfile ] && sudo cp -p /etc/caddy/Caddyfile "$BACKUP_DIR/"
sudo [ -f /etc/caddy/starchord.caddy ] && sudo cp -p /etc/caddy/starchord.caddy "$BACKUP_DIR/"

echo "已备份到：$BACKUP_DIR"
```

### 2. 备份星弦门户（如果部署了自建门户）

门户数据包含 SQLite 数据库（反馈、邀请码）和托管 APK，请使用仓库自带的一致性快照工具备份（会自动校验 SQLite 完整性和文件 SHA-256）：

```bash
BACKUP_DIR="/root/starchord-portal-backup-$(date +%Y%m%d)"
sudo mkdir -m 700 -p "$BACKUP_DIR"

# 1. 暂停门户写入（防止备份中途有新数据写入）
sudo systemctl stop starchord-feedback.service

# 2. 创建并校验数据快照（反馈、邀请码、本地 APK）
sudo python3 deploy/feedback-server/feedback_snapshot.py create \
  /var/lib/starchord-feedback "$BACKUP_DIR/snapshot"

# 3. 打包配置、密钥与邮箱配置（含 portal.env、admin.token、publish.token、account-mail.json）
sudo tar -czf "$BACKUP_DIR/etc-starchord-feedback.tar.gz" -C / \
  etc/starchord-feedback \
  $([ -d /etc/systemd/system/starchord-feedback.service.d ] && echo etc/systemd/system/starchord-feedback.service.d)

# 4. 恢复门户运行
sudo systemctl start starchord-feedback.service
echo "门户备份完成：$BACKUP_DIR"
```

> 请把 `$BACKUP_DIR` 里的文件通过 `scp` / SFTP 下载到你本地电脑加密保存，不要只留在即将到期或重装的云服务器上！

### 3. 在新服务器恢复星弦门户

1. 在新服务器上先正常执行一遍门户安装（`sudo bash deploy/vps-https-feedback-setup.sh --domain 你的域名`）。
2. 把备份目录传到新服务器（假设放在 `/root/restore-pack`），然后按下面顺序恢复：

```bash
# 1. 先停掉新服务器上的门户服务
sudo systemctl stop starchord-feedback.service

# 2. 校验并解出快照到临时目录
sudo python3 deploy/feedback-server/feedback_snapshot.py restore \
  /root/restore-pack/snapshot /root/restore-pack/verified-data

# 3. 替换数据目录并修正权限
sudo mv /var/lib/starchord-feedback /var/lib/starchord-feedback.empty
sudo mv /root/restore-pack/verified-data /var/lib/starchord-feedback
sudo chown -R starchord-feedback:starchord-feedback /var/lib/starchord-feedback
sudo chmod 700 /var/lib/starchord-feedback /var/lib/starchord-feedback/downloads

# 4. 恢复配置、密钥、邮箱配置和 systemd drop-in
sudo tar -xzf /root/restore-pack/etc-starchord-feedback.tar.gz -C /
sudo chown root:starchord-feedback /etc/starchord-feedback
sudo chmod 710 /etc/starchord-feedback
sudo chown starchord-feedback:starchord-feedback /etc/starchord-feedback/*.token 2>/dev/null || true
sudo chown starchord-feedback:starchord-feedback /etc/starchord-feedback/account-mail.json 2>/dev/null || true
sudo chown starchord-feedback:starchord-feedback /etc/starchord-feedback/webhook.url 2>/dev/null || true
sudo chmod 600 /etc/starchord-feedback/*.token /etc/starchord-feedback/account-mail.json /etc/starchord-feedback/webhook.url 2>/dev/null || true

# 5. 重新加载并启动门户
sudo systemctl daemon-reload
sudo systemctl start starchord-feedback.service
curl -fsS http://127.0.0.1:4534/ready
```

3. 打开 `https://你的域名/admin/feedback` 用原来的 `admin.token` 登录，确认历史反馈、邀请码、版本信息和邮件状态都已恢复正常后，即可删除 `/var/lib/starchord-feedback.empty` 和临时目录。

---

<a id="phone-backup"></a>

## 四、手机端数据与换机说明

- **手机原音频文件**：存在手机系统 `Music` 等目录下，卸载或重装星弦**不会删除**原音频，换手机直接拷走音频文件夹即可。
- **远程曲库的收藏和歌单**：保存在 Navidrome 的 `data/navidrome.db` 里，换手机重新登录同一个远程账号就能自动同步回来。
- **纯本地自建歌单**：星弦出于隐私安全关闭了系统云备份。如果你在手机本地建了歌单，换机前请把对应歌单导出保存，新手机装好后再通过「导入外部歌单」导回。
- **覆盖升级不要卸载**：升级同签名的星弦新版本时，直接安装覆盖即可保留全部本地歌单、设置和离线下载，千万不要先卸载再装。
