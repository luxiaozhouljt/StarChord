# 音乐库部署与卸载指南（Windows / Linux / NAS）

想在手机上听自己电脑或 NAS 里的音乐，只需要在存歌的设备上装一个 **Navidrome** 音乐库程序，把歌曲放进指定文件夹即可。

> **只想听手机本地的歌？** 可以直接跳过这篇文档，打开星弦 App 点「扫描本机」就能听。  
> **重装或换电脑前想保留账号、歌单和收藏？** 请先看 [备份与恢复指南](BACKUP_RESTORE.md)。

| 你的存歌设备 | 推荐安装方式 | 难易度 | 跳转到 |
| --- | --- | --- | --- |
| **Windows 电脑** | 双击一键安装/卸载脚本 | ⭐ 最简单 | [一、Windows 电脑](#windows) |
| **Linux 电脑 / 服务器** | Docker Compose 一键部署 | ⭐⭐ 简单 | [二、Linux 电脑](#linux) |
| **NAS（群晖 / 飞牛 / 威联通 / 极空间 / 绿联）** | Docker 部署 Navidrome 或直接开 WebDAV | ⭐⭐ 简单 | [三、NAS 部署](#nas) |

---

<a id="windows"></a>

## 一、Windows 电脑安装与卸载

### 1. 双击一键安装

1. 打开项目的 `deploy` 文件夹，找到并**双击运行** **`Windows一键安装音乐库.bat`**。
2. 跟着窗口里的中文提示操作（每一步填完按回车）：
   - **选择使用方式**：
     - 输入 `1`：只在家里（同一 Wi-Fi）听歌，或者配合免费的 Tailscale / ZeroTier 外网听歌（**最推荐新手，不需要买云服务器**）。
     - 输入 `2`：配合你自己的云服务器（VPS）公网听歌（需要先在云服务器装好转发，详见 [服务器转发指南](SERVER_RELAY.md)）。
   - **输入音乐文件夹路径**：直接把你放歌的文件夹（例如 `D:\Music`）**拖进黑框里**再按回车。
   - **下载加速（可选）**：如果访问 GitHub 较慢，可输入加速前缀（如 `https://gh-proxy.com/`）；网络通畅直接回车。
   - **开机自启**：直接回车默认开启，以后电脑开机登录后自动在后台运行。
3. 脚本会**自动创建安装目录**（有 D 盘默认 `D:\StarChord-Server`，否则自动建在 `%LOCALAPPDATA%\StarChord-Server`，无需手动填），自动下载并校验 **Navidrome**，并**自动检测电脑是否已安装 FFmpeg**（已安装则直接复用免下载，未安装才自动下载）。完成后会自动打开浏览器 `http://127.0.0.1:4533/app/`。
4. **在浏览器里完成最后两步**：
   - 第一次打开会让你创建一个**管理员账号**，设置用户名和密码登录。
   - 建议点击右上角头像 → **用户（Users）**，再新建一个**普通账号**专门给手机星弦 App 登录用。
   - 如果选的是模式 `2`（云服务器公网访问），建好管理员后回到黑框按一下回车，脚本会自动启动公网转发 `frpc`。

### 2. 日常使用（全部支持双击）

安装完成后，打开安装目录（默认 `D:\StarChord-Server`），里面已经帮你准备好了三个快捷脚本：

- **`启动音乐库.bat`**：手动启动音乐库（及公网转发）。
- **`停止音乐库.bat`**：安全停止音乐库（备份数据库前建议先双击这个）。
- **`打开曲库网页.bat`**：在浏览器打开 Navidrome 管理后台。

### 3. 双击一键卸载

1. 打开 `deploy` 文件夹，**双击运行** **`Windows一键卸载音乐库.bat`**。
2. 脚本会自动找到你的安装目录，并提供 3 种卸载模式（**绝不会删除你音乐文件夹里的任何歌曲**）：
   - **模式 `1`（仅卸载公网转发）**：只删掉 `frpc`，保留本地音乐库，以后只在家听。
   - **模式 `2`（卸软件，留数据）**：停止服务、删除程序和开机自启任务，但保留 `data` 文件夹里的账号、歌单、收藏和配置，方便日后重装直接恢复。
   - **模式 `3`（彻底卸载）**：输入 `YES` 确认后，彻底删除整个安装目录、程序、数据库、开机自启任务和防火墙规则。

**如果你更想确认是否清理干净（手动核对清单）**：
- 任务管理器 → 详细信息：确认没有 `navidrome.exe` 和 `frpc.exe`。
- 按 `Win + R` 输入 `taskschd.msc` → 任务计划程序库：确认没有 `StarChordMusicServer-` 开头的任务。
- 控制面板 → Windows Defender 防火墙 → 高级设置 → 入站规则：可删除 `StarChord-Navidrome-4533` 规则。
- 直接删除安装目录（如 `D:\StarChord-Server`）。

---

<a id="linux"></a>

## 二、Linux 电脑 / 云服务器本机安装与卸载

Linux 下最省心、最干净的方法是用 **Docker Compose**，不污染系统环境，卸载一条命令搞定。

### 1. 安装步骤

1. 先确保机器已安装 Docker 与 Docker Compose（Ubuntu / Debian 可执行 `curl -fsSL https://get.docker.com | sudo sh` 安装）。
2. 新建一个专门的部署目录（例如 `~/starchord-library`），把仓库里的 `deploy/docker-compose.yml` 复制进去：

```bash
mkdir -p ~/starchord-library
cp deploy/docker-compose.yml ~/starchord-library/
cd ~/starchord-library
```

3. 创建 `.env` 文件，写上你存放歌曲的实际目录路径（把 `/srv/music` 换成你自己的路径）：

```bash
echo 'MUSIC_DIR=/srv/music' > .env
```

4. 启动 Navidrome 音乐库：

```bash
docker compose up -d navidrome
docker compose ps
```

5. **首次创建管理员账号**：
   - 如果这台 Linux 有桌面浏览器，直接打开 `http://127.0.0.1:4533/app/` 创建管理员和普通账号。
   - 如果是无界面的远程 Linux 服务器，在你自己的电脑终端执行下面命令做临时端口转发（把 `user@服务器IP` 换成你的账号和 IP）：

```bash
ssh -N -L 127.0.0.1:14533:127.0.0.1:4533 user@服务器IP
```

   保持窗口打开，在你自己电脑的浏览器访问 `http://127.0.0.1:14533/app/` 建好账号，完成后在终端按 `Ctrl + C` 关闭转发即可。

> **局域网直连提示**：默认的 `docker-compose.yml` 只监听本机 `127.0.0.1:4533`（最安全，适合搭配 Caddy 反代或 frp 转发）。如果你只在家用、想让同局域网或 Tailscale 直接连，把 `docker-compose.yml` 里的 `"127.0.0.1:4533:4533"` 改成 `"4533:4533"`，再执行 `docker compose up -d navidrome` 即可。

### 2. 卸载步骤

进入部署目录执行：

```bash
cd ~/starchord-library
# 1. 停止并删除容器（不会删除音乐，也不会删除 navidrome-data 数据）
docker compose down

# 2. 如果也想删除下载的 Docker 镜像
docker compose down --rmi all
```

- **只想重装、保留歌单和账号**：保留 `~/starchord-library/navidrome-data` 文件夹即可。
- **想彻底清干净**：再执行 `rm -rf ~/starchord-library`（这只会删部署目录和数据库，**不会碰你的 `/srv/music` 音乐文件**）。

---

<a id="nas"></a>

## 三、NAS 部署与卸载（群晖 / 飞牛 fnOS / 威联通 / 极空间 / 绿联）

NAS 有两种接入方式：**方式 A（Docker 装 Navidrome，功能最全，支持歌词、收藏、在线转码）** 和 **方式 B（直接用 NAS 自带 WebDAV，零额外软件）**。

### 方式 A：在 NAS 用 Docker 部署 Navidrome（推荐）

#### 安装步骤

几乎所有主流 NAS（群晖 Container Manager、飞牛 fnOS Docker、威联通 Container Station、极空间/绿联 Docker）都支持直接粘贴 **Compose 配置** 创建项目：

1. 在 NAS 上新建一个空文件夹用于存放 Navidrome 数据（例如 `/vol1/docker/navidrome-data` 或群晖的 `/volume1/docker/navidrome-data`）。
2. 在 NAS 的 Docker 管理界面点击 **新增项目 / Compose**，项目名填 `starchord-navidrome`，粘贴下面配置（**只需把两行 `volumes` 左边的路径改成你 NAS 上的实际路径**）：

```yaml
services:
  navidrome:
    image: ghcr.io/navidrome/navidrome:0.66.0
    container_name: starchord-navidrome
    restart: unless-stopped
    ports:
      - "4533:4533"
    environment:
      ND_SCANNER_SCHEDULE: "@every 10m"
      ND_LOGLEVEL: info
      ND_ENABLESHARING: "false"
      ND_ENABLETRANSCODINGCONFIG: "true"
    volumes:
      - "/你的数据目录/navidrome-data:/data"
      - "/你的音乐目录:/music:ro"
```

3. 点击 **构建并启动**。
4. 在浏览器打开 `http://你的NAS内网IP:4533/app/`，创建管理员账号，再建一个给手机用的普通账号。
5. 如果还需要外网访问，请继续看 [服务器转发与公网访问指南](SERVER_RELAY.md)。

#### 卸载步骤

1. 打开 NAS 的 Docker 管理界面 → 找到 `starchord-navidrome` 项目 → 点击 **停止** 并 **删除项目/容器**。
2. 如需彻底清理，到「镜像」列表删除 `ghcr.io/navidrome/navidrome`，再手动删除你刚才建的 `navidrome-data` 数据文件夹即可。你的音乐共享文件夹以 `:ro`（只读）挂载，**完全不受影响**。

---

### 方式 B：直接连接 NAS 自带的 WebDAV（免装 Docker）

如果你的 NAS 已经开了 WebDAV（比如群晖 WebDAV Server、飞牛 WebDAV、Nextcloud、AList 等）：

1. 在 NAS 后台开启 WebDAV 服务，并建一个对音乐目录有**只读权限**的普通账号。
2. 如果是外网使用，请为 WebDAV 配置受信任的 HTTPS 域名或走 Tailscale 组网。
3. 在手机星弦 App 中打开 **我的 → 设置 → 远程曲库 → 添加自定义服务器 → WebDAV**：
   - **服务器地址**：例如 `https://nas.你的域名.com:5006` 或内网 `http://192.168.1.10:5005`（Nextcloud 填到 `/remote.php/dav/files/用户名`）。
   - **账号 / 密码**：填刚才建的只读账号。
   - **音乐目录**：填音乐所在子目录，例如 `/Music` 或 `/`。
   - 点 **测试连接** 看到「在线」后保存并同步即可。

**卸载 / 停用方法**：在星弦 App 的「远程曲库」里移除该服务器，并在 NAS 后台关闭 WebDAV 服务或停用该只读账号即可。

---

<a id="connect-app"></a>

## 四、手机连接曲库与常用小技巧

### 1. 在星弦 App 里添加曲库

1. 打开手机上的 **星弦**，进入 **我的 → 设置 → 远程曲库 → 添加自定义服务器**。
2. 类型选择 **Navidrome**。
3. **服务器地址**：填根地址（**不要**在末尾加 `/app/`），例如：
   - 同一 Wi-Fi / Tailscale：`http://192.168.1.20:4533`（勾选「允许此内网地址使用明文 HTTP」）
   - 公网域名：`https://music.你的域名.com`
4. 填写在 Navidrome 里创建的**普通账号和密码**，点击 **测试连接**，提示 **在线** 后点保存，再点 **同步** 即可听歌。

### 2. 音质转码与歌名乱码处理

- **流量省流转码**：Windows 一键安装和 Docker 镜像都已经内置了 FFmpeg。在星弦里打开 **我的 → 设置 → 音质**，可以单独设置 Wi-Fi 用「原始音质」、移动网络用 `320 kbps` 或 `192 kbps`。
- **老 MP3 歌名乱码修复**：如果有些老 MP3 扫描出来歌名乱码，仓库自带修复工具 `deploy/fix-mp3-tags.py`（先预览不改文件，确认后再加 `--apply` 写入，且自动备份原件支持 `--restore` 还原）：

```powershell
python -m pip install mutagen
python .\deploy\fix-mp3-tags.py "D:\Music"
```
