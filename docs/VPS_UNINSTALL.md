# 云服务器完整卸载指南（IP+端口转发 / 域名 HTTPS / 门户）

这篇文档适用于卸载之前在 Linux 云服务器上为星弦（StarChord）部署的全部服务，包括 **IP+端口转发（frps）**、**HTTPS 域名反代（Caddy）** 以及可选的 **星弦自建门户（starchord-feedback）**。

> **安全说明**：以下操作**不会影响 SSH 登录，也不会删除同一台服务器上的其他网站或数据库**。  
> **需要保留数据时**：卸载前请先按 [备份与恢复指南](BACKUP_RESTORE.md) 做好备份。

---

## 一、快速查看服务器上装了哪些星弦服务

登录云服务器终端后，先运行这行只读检查，确认当前机器上实际存在哪些组件：

```bash
systemctl status xingxian-frps.service starchord-feedback.service caddy.service --no-pager 2>/dev/null || true
sudo ss -lntp | grep -E ':(80|443|7000|4533|4534|8443)\b' || echo "未检测到相关监听端口"
```

---

## 二、方式 A：使用一键卸载脚本（最省事）

如果云服务器上保留了本仓库的 `deploy` 目录，直接运行一键脚本：

```bash
# 交互式菜单（可按需勾选只卸转发、只卸门户，或全部卸载）
sudo bash deploy/vps-uninstall-all.sh

# 或者直接一条命令彻底卸载全部星弦服务、配置与数据：
sudo bash deploy/vps-uninstall-all.sh --all --purge-data
```

---

## 三、方式 B：纯手动逐条卸载（无需脚本，直接复制执行）

### 1. 卸载 IP+端口 / 域名转发服务（`xingxian-frps` 及 Caddy 星弦路由）

```bash
# 1. 停止并取消开机自启
sudo systemctl disable --now xingxian-frps.service 2>/dev/null || true

# 2. 删除 systemd 服务文件、程序、配置和专用账户
sudo rm -f /etc/systemd/system/xingxian-frps.service
sudo rm -rf /etc/systemd/system/xingxian-frps.service.d
sudo rm -rf /opt/xingxian-frp
sudo userdel starchord-frp 2>/dev/null || true
sudo systemctl daemon-reload

# 3. 如果之前用 Caddy 配过 IP+端口或域名反代，只移除星弦站点（不影响其他网站）
if [ -f /etc/caddy/starchord.caddy ]; then
  sudo rm -f /etc/caddy/starchord.caddy
  sudo sed -i '\|import /etc/caddy/starchord.caddy|d' /etc/caddy/Caddyfile
  sudo systemctl reload caddy 2>/dev/null || true
fi
```

*(如果你当初是手动把 IP+端口反代直接写进 `/etc/caddy/Caddyfile` 里的，用 `sudo nano /etc/caddy/Caddyfile` 删掉对应站点块后执行 `sudo systemctl reload caddy` 即可。)*

### 2. 卸载星弦门户服务（仅装过 `--ip-only` 或域名门户时执行）

如果这台服务器还装过门户（`starchord-feedback`），执行下面这段；没装过直接跳过：

```bash
# 1. 停止并取消开机自启
sudo systemctl disable --now starchord-feedback.service 2>/dev/null || true

# 2. 删除服务文件、程序、配置、数据与专用账户
sudo rm -f /etc/systemd/system/starchord-feedback.service
sudo rm -rf /etc/systemd/system/starchord-feedback.service.d
sudo rm -rf /opt/starchord-feedback /etc/starchord-feedback /var/lib/starchord-feedback
sudo userdel starchord-feedback 2>/dev/null || true
sudo systemctl daemon-reload
```

### 3. 彻底卸载 Caddy（可选，仅在整台服务器不再需要 Caddy 时执行）

如果这台服务器上**没有其他网站**使用 Caddy，可以顺手把 Caddy 本身也卸掉：

```bash
sudo systemctl disable --now caddy 2>/dev/null || true

# Ubuntu / Debian：
sudo apt remove --purge -y caddy

# CentOS / Rocky / AlmaLinux 请改用下面这行：
# sudo dnf remove -y caddy
```

---

## 四、清理防火墙端口并验证卸载干净

### 1. 关闭系统防火墙开放的端口

**Ubuntu / Debian（UFW）：**
```bash
sudo ufw delete allow 7000/tcp 2>/dev/null || true
sudo ufw delete allow 4533/tcp 2>/dev/null || true
sudo ufw delete allow 4534/tcp 2>/dev/null || true
sudo ufw delete allow 8443/tcp 2>/dev/null || true
```

**CentOS / Rocky / AlmaLinux（firewalld）：**
```bash
sudo firewall-cmd --permanent --remove-port=7000/tcp 2>/dev/null || true
sudo firewall-cmd --permanent --remove-port=4533/tcp 2>/dev/null || true
sudo firewall-cmd --permanent --remove-port=4534/tcp 2>/dev/null || true
sudo firewall-cmd --permanent --remove-port=8443/tcp 2>/dev/null || true
sudo firewall-cmd --reload 2>/dev/null || true
```

### 2. 关闭云厂商控制台安全组端口

登录你的云服务器网页控制台（阿里云 / 腾讯云 / 华为云等）→ **安全组 / 防火墙**，删除之前放行的 `7000`、`4533`、`4534`、`8443` 等入站规则（如果整台机器不再跑网站，也可一并关闭 `80`、`443`，**注意不要误删 SSH 的 `22` 端口**）。

### 3. 最终检查是否全部清干净

```bash
# 检查监听端口（应提示已全部清理干净）
sudo ss -lntp | grep -E ':(7000|4533|4534|8443)\b' || echo "端口已全部清理干净"

# 检查服务残留（应无任何输出）
systemctl list-unit-files | grep -E 'xingxian-frps|starchord-feedback' || echo "服务已全部卸载干净"

# 检查目录残留（应提示已全部删除）
ls -d /opt/xingxian-frp /opt/starchord-feedback /etc/starchord-feedback /var/lib/starchord-feedback /etc/caddy/starchord.caddy 2>/dev/null || echo "相关文件已全部清理干净"
```
