# 服务器转发与公网访问指南（HTTP IP+端口 / HTTPS 域名）

这篇指南专门解决一个问题：**歌曲存在家里电脑或 NAS 上，人在外面用手机流量怎么听？**

> **先完成本地音乐库安装**：如果你还没在电脑或 NAS 上装好 Navidrome，请先看 [音乐库部署与卸载指南](LIBRARY_DEPLOY.md)。

---

## 先选一个最适合你的方案（小白必看）

| 方案 | 需要准备什么 | 手机里填什么 | 适合谁 |
| --- | --- | --- | --- |
| **方案 A：HTTPS 域名转发**（推荐） | 一台云服务器 + 一个域名 | `https://music.你的域名.com` | 长期稳定外网听歌、或准备分享给朋友用 |
| **方案 B：HTTP 内网 / 组网 IP+端口** | **无需云服务器、无需域名**（装免费 Tailscale 或仅在家 Wi-Fi） | `http://100.x.x.x:4533` 或 `http://192.168.x.x:4533` | **不想花钱买服务器和域名的小白**（3 分钟搞定） |
| **方案 C：HTTPS 公网 IP+端口** | 一台云服务器 + 该 IP 的受信任 SSL 证书 | `https://服务器IP:8443` | 有云服务器但暂时没有域名 |

> **为什么手机不能直接填 `http://公网IP:端口`？**  
> 因为在公网上走明文 HTTP 会暴露账号密码。星弦 App 出于安全保护，**明文 `http://` 仅允许内网 / 私网 IP 段**（`192.168.x.x`、`10.x.x.x`、`172.16~31.x.x`、`100.64~127.x.x`、`127.0.0.1`），并且需要手动勾选确认。  
> 所以：**没域名想用 `http://IP:端口` 外网听歌，直接选下面的方案 B（Tailscale 组网），免费、加密、一步到位！**

---

<a id="https-domain"></a>

## 方案 A：云服务器 + HTTPS 域名转发（保姆级教程）

整个数据路线非常简单：
```text
手机（星弦 App）──HTTPS──▶ 云服务器（Caddy 自动证书 + frps）◀──加密隧道──▶ 家里电脑/NAS（frpc + Navidrome）
```

### 第 1 步：把域名指向云服务器

登录你买域名的平台（阿里云 / 腾讯云 / Cloudflare 等），添加一条 **DNS 解析记录**：
- **记录类型**：`A`
- **主机记录**：填子域名，比如 `music`（完整域名就是 `music.你的域名.com`）
- **记录值**：填你云服务器的**公网 IP**
- *(如果用 Cloudflare，建议把代理小云朵先调成灰色「仅 DNS」，确保 frpc 能直连服务器)*

### 第 2 步：在云服务器放行防火墙端口

登录云服务器厂商控制台，找到 **安全组 / 防火墙**，添加入站放行规则：
- **TCP `80`**（自动申请免费 HTTPS 证书用）
- **TCP `443`**（手机 HTTPS 听歌用）
- **TCP `7000`**（家里电脑 frpc 连接服务器用）
- **注意**：**不要**对外放行 `4533` 和 `4534`！

### 第 3 步：在云服务器一键安装转发与 HTTPS

用 SSH 登录你的 Linux 云服务器（支持 Ubuntu / Debian / CentOS / Rocky / AlmaLinux），把仓库上传或克隆到服务器后，在项目根目录执行下面两条命令（把 `music.你的域名.com` 换成你自己的域名）：

```bash
# 1. 一键安装 frps + Caddy 并自动申请免费 HTTPS 证书
sudo bash deploy/vps-oneclick.sh --domain music.你的域名.com

# 2. 查看自动生成的通信密钥 token（记下双引号里的那一长串字符）
sudo grep '^token =' /opt/xingxian-frp/frps.toml
```

看到脚本最后提示部署完成，且 `systemctl is-active xingxian-frps.service` 输出 `active`，服务器这边就全部搞定了！

### 第 4 步：把家里音乐库连上服务器

- **家里是 Windows 电脑**：
  1. 双击运行 `deploy/Windows一键安装音乐库.bat`。
  2. 模式选 **`2`（配合云服务器公网访问）**。
  3. 依次输入你的音乐文件夹、云服务器公网 IP、端口（直接回车默认 `7000` 和 `4533`），以及第 3 步复制出来的 **`token`**。
  4. 浏览器建好 Navidrome 管理员后，回到黑框按回车启动 `frpc` 即可。
- **家里是 Linux 电脑或 NAS（Docker）**：
  1. 在 `docker-compose.yml` 同级目录新建 `frpc.toml`，把下面两处替换成你的服务器 IP 和 `token`：

```toml
serverAddr = "你的云服务器公网IP"
serverPort = 7000
loginFailExit = false

[auth]
method = "token"
token = "粘贴第3步看到的token"

[transport]
tls.enable = true

[[proxies]]
name = "starchord-navidrome"
type = "tcp"
localIP = "127.0.0.1"
localPort = 4533
remotePort = 4533
```

  2. 执行启动命令：

```bash
chmod 600 frpc.toml
docker compose up -d frpc
docker compose ps
```

### 第 5 步：手机连接验收

1. 关掉手机 Wi-Fi（用 4G/5G 流量），在手机浏览器打开 `https://music.你的域名.com/app/`，确认能正常打开 Navidrome 登录页且地址栏带小锁（HTTPS 正常）。
2. 打开星弦 App → **我的 → 设置 → 远程曲库 → 添加自定义服务器 → Navidrome**：
   - **服务器地址**：填 `https://music.你的域名.com`（**不要加 `/app/`**）
   - **账号 / 密码**：填你在 Navidrome 创建的普通账号
   - 点击 **测试连接** → 保存 → 同步 → 播放试听！

---

<a id="http-ip"></a>

## 方案 B：HTTP IP+端口（零服务器费用、小白最省心）

### 场景 B1：只在家里同一 Wi-Fi 下听歌

1. 在 Windows 电脑双击 `deploy/Windows一键安装音乐库.bat`，选择模式 **`1`**，并在提示「是否允许同一 Wi-Fi 下的手机连接」时选 **`Y`**。
2. 安装完成后，窗口会直接打印出电脑的局域网地址，例如 `http://192.168.1.20:4533`。
3. 手机连接同一个 Wi-Fi，打开星弦 App → **添加自定义服务器 → Navidrome**：
   - **服务器地址**：写全 `http://192.168.1.20:4533`（必须带 `http://`，不写的话 App 会默认当 HTTPS 连！）
   - 勾选 **「允许此内网地址使用明文 HTTP」**
   - 填普通账号密码 → 测试连接 → 保存同步即可。

*(小提示：建议在家里路由器后台给电脑绑定一个固定局域网 IP，防止重启路由器后 IP 变化。)*

### 场景 B2：出门用手机流量也能听（免费 Tailscale 异地组网）

没有云服务器、没有公网 IP、也没有域名？用免费的 **Tailscale** 把家里电脑/NAS 和手机组成一个加密私人局域网即可：

1. 在存歌的电脑（或 NAS）和手机上分别安装 **Tailscale**（官网 `https://tailscale.com`，主流 NAS 应用商店也都有），两端登录**同一个账号**。
2. 确保家里电脑的 Navidrome 已允许局域网访问（Windows 双击安装选模式 `1` 并开启局域网访问；Docker 映射 `"4533:4533"`）。
3. 打开 Tailscale 客户端，抄下存歌电脑对应的 Tailscale IP（一定是 **`100.x.x.x`** 开头，例如 `100.88.12.34`）。
4. 手机打开 Tailscale 开关，再打开星弦 App → **添加自定义服务器 → Navidrome**：
   - **服务器地址**：`http://100.88.12.34:4533`
   - 勾选 **「允许此内网地址使用明文 HTTP」**（Tailscale 隧道本身已经全程加密，非常安全）
   - 输入普通账号密码 → 测试连接 → 保存同步即可随时随地听歌！

**卸载 Tailscale 方法**：
- Windows：在「设置 → 应用」直接卸载 Tailscale 即可。
- Linux：`sudo systemctl disable --now tailscaled && sudo apt remove --purge tailscale`。
- NAS：在 NAS 套件/应用中心卸载 Tailscale 即可。

---

<a id="https-ip"></a>

## 方案 C：云服务器 + HTTPS 公网 IP+端口（有服务器但无域名）

如果你已经有云服务器且拿到了该公网 IP 的受信任 SSL 证书（如 ZeroSSL / 商业 IP 证书，包含 `fullchain.pem` 和 `private-key.pem`）：

1. 在云服务器运行转发安装脚本（**省略 `--domain`**，只建立安全隧道）：

```bash
sudo bash deploy/vps-oneclick.sh --frp-port 7000 --music-port 4533
sudo grep '^token =' /opt/xingxian-frp/frps.toml
```

2. 安装 Caddy（若未安装：`sudo apt update && sudo apt install -y caddy`），在 `/etc/caddy/starchord.caddy` 写入站点配置（把 IP、端口和证书路径换成你自己的）：

```caddyfile
https://你的公网IP:8443 {
    tls /etc/caddy/certs/fullchain.pem /etc/caddy/certs/private-key.pem
    reverse_proxy 127.0.0.1:4533
}
```

3. 确保 `/etc/caddy/Caddyfile` 包含 `import /etc/caddy/starchord.caddy`，然后验证并重载：

```bash
sudo caddy validate --adapter caddyfile --config /etc/caddy/Caddyfile
sudo systemctl enable --now caddy
sudo systemctl reload caddy
```

4. 在云服务器安全组放行 TCP **`7000`** 和 **`8443`**（不要放行 `4533`）。
5. 家里电脑按方案 A 第 4 步连上 `frpc`，手机星弦 App 填写 `https://你的公网IP:8443` 即可。

---

<a id="vps-uninstall"></a>

## 服务器转发卸载方法（清理服务与所有文件）

> 完整的一站式云服务器卸载手册（含 IP+端口、域名 HTTPS、门户、Caddy 与防火墙清理及验证命令）也已单独整理至 [云服务器完整卸载指南](VPS_UNINSTALL.md)。

### 到底在云服务器上安装了什么？

| 组件 | 安装位置 / 服务名 | 说明 |
| --- | --- | --- |
| FRP 转发服务 | `xingxian-frps.service`（`/etc/systemd/system/xingxian-frps.service`） | 开机自启系统服务 |
| FRP 程序与配置 | `/opt/xingxian-frp/`（含 `frps` 和 `frps.toml`） | 程序与密钥配置 |
| 专用系统用户 | `starchord-frp` | 仅用于运行 `frps` |
| Caddy 星弦站点 | `/etc/caddy/starchord.caddy` 及 `/etc/caddy/Caddyfile` 中的一行 `import` | 仅管理星弦的 HTTPS 路由 |

### 方法 1：一键脚本卸载（最简单）

在云服务器项目目录运行：

```bash
# 交互式菜单（可按需选择只卸转发、只卸门户，或全部卸载，并可选是否删配置）
sudo bash deploy/vps-uninstall-all.sh

# 或者直接一行命令：只卸 FRP 转发并彻底删除配置目录
sudo bash deploy/vps-uninstall-all.sh --frps --caddy-site --purge-data
```

脚本会自动只移除星弦自己的路由，**绝不会影响同一台服务器上的其他网站**。

### 方法 2：纯手动逐条卸载

如果你想亲手一条条清干净，直接按顺序执行：

```bash
# 1. 停止并取消开机自启
sudo systemctl disable --now xingxian-frps.service

# 2. 删除 systemd 服务文件并刷新
sudo rm -f /etc/systemd/system/xingxian-frps.service
sudo rm -rf /etc/systemd/system/xingxian-frps.service.d
sudo systemctl daemon-reload

# 3. 删除程序、配置与专用用户（如果以后还要用同一份密钥，先备份 frps.toml）
sudo rm -rf /opt/xingxian-frp
sudo userdel starchord-frp 2>/dev/null || true

# 4. 移除 Caddy 的星弦站点配置（不影响服务器上的其他网站）
sudo rm -f /etc/caddy/starchord.caddy
sudo sed -i '\|import /etc/caddy/starchord.caddy|d' /etc/caddy/Caddyfile
sudo systemctl reload caddy 2>/dev/null || true
```

最后，如果你整台服务器都不再需要 Caddy，可执行 `sudo apt remove --purge caddy`，并到云厂商安全组把 TCP `7000` 端口关掉即可。

---

<a id="troubleshoot"></a>

## 常见故障 3 步快速排查

1. **打开域名提示 `502 Bad Gateway`**：
   - 说明云服务器 Caddy 是通的，但家里电脑的 `Navidrome` 或 `frpc` 没连上。
   - 在家里 Windows 电脑上检查 `http://127.0.0.1:4533/app/` 能不能打开；或者在仓库目录跑一键体检脚本：
     ```powershell
     .\deploy\check-library.ps1 -Domain music.你的域名.com -InstallDir "D:\StarChord-Server" -LibraryOnly
     ```
   - 如果本机能打开但公网仍 502，检查 `frpc.toml` 里的 `serverAddr`、`token` 是否和服务器一致，以及云服务器安全组是否放行了 TCP `7000`。
2. **手机提示无法连接 / 超时**：
   - 核对地址有没有多写了 `/app/`（App 里只能填根地址，如 `https://music.你的域名.com`）。
   - 用 HTTP 连内网或 Tailscale 时，必须写全 `http://` 且勾选「允许此内网地址使用明文 HTTP」。
3. **无损原音播放偶尔卡顿**：
   - 1600 kbps 左右的无损歌曲实时播放需要约 `200 KB/s` 以上的稳定带宽（家里宽带的上行速度或云服务器带宽不够就会缓冲）。
   - 解决办法：在星弦 **我的 → 设置 → 音质** 中，把移动网络音质改成 `320 kbps` 或 `192 kbps`（保留 Wi-Fi 原始音质），或者提前下载后离线听。
