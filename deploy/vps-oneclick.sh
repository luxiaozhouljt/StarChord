#!/usr/bin/env bash
# ==============================================================================
# StarChord (星弦) — 云服务器 (Linux VPS) 一键转发部署脚本
# 架构：手机(星弦) -> 云服务器(frps [+ 可选 Caddy HTTPS]) -> 家里电脑(frpc + Navidrome)
# 适用：Ubuntu / Debian / CentOS / Rocky / AlmaLinux (x86_64 & arm64)
# ==============================================================================
set -euo pipefail

fail() { echo "$1" >&2; exit 1; }
# BEGIN shared install helpers
# 仅由安装器管理此站点片段。旧版仅含单站点的模板可无损迁入。
prepare_site() {
  SITE="${CADDYFILE%/*}/starchord.caddy"
  local current="$CADDYFILE" include="import $SITE"
  for file in "$CADDYFILE" "$SITE"; do
    [[ ! -L "$file" && ( ! -e "$file" || -f "$file" ) ]] || fail "请手动核对 $file"
  done
  if [[ -e "$SITE" ]]; then
    [[ -f "$CADDYFILE" ]] && grep -Fxq "$include" "$CADDYFILE" ||
      fail "检测到其他配置管理的 $SITE，请先手工核对"
    current="$SITE"
  fi
  if [[ -f "$current" ]]; then
    sed '1{/^# StarChord relay$/d;}' "$current" > "$stage/current-site"
    if ! cmp -s "$stage/current-site" "$stage/relay" &&
       ! cmp -s "$current" "$stage/Caddyfile" &&
       ! cmp -s "$current" "$stage/legacy-site" &&
       ! { [[ -f "$stage/previous-portal" ]] && cmp -s "$current" "$stage/previous-portal"; }; then
      if [[ "$SERVICE" == xingxian-frps ]] &&
         grep -Fqx "$DOMAIN {" "$current" && grep -Fq 'handle /api/feedback*' "$current"; then
        echo "保留已有门户站点，请核对其曲库端口。"
        SITE=""
        return 0
      fi
      if [[ "$current" == "$SITE" ]] || grep -Fiq -- "$DOMAIN" "$current" ||
         grep -Fq "$include" "$current"; then
        fail "保留已有自定义站点。请单独配置反代并手工合并 HTTPS 路由。"
      fi
      # 其他站点逐字保留。不能在这里更改相对 import 的解析目录。
      cp -p -- "$CADDYFILE" "$stage/main"
      printf '\n' >> "$stage/main"
    fi
  fi
  if [[ "$current" != "$SITE" ]]; then
    printf '%s\n' "$include" >> "$stage/main"
  fi
  caddy validate --adapter caddyfile --config "$stage/Caddyfile"
}

# 在相同文件系统内发布，避免替换仍在运行的程序时发生半写入。
replace_file() {
  local dst="$1" scratch
  shift
  scratch="$(mktemp "$dst.XXXXXX")"
  if ! install "$@" "$scratch" || ! mv -fT -- "$scratch" "$dst"; then
    rm -f -- "$scratch"
    return 1
  fi
}

begin_install() {
  local f
  managed=("$UNIT" "$@")
  services=("$SERVICE.service")
  if [[ -n "$SITE" ]]; then
    managed+=("$SITE")
    if [[ -f "$stage/main" ]]; then managed+=("$CADDYFILE"); fi
    services+=(caddy)
  fi
  mkdir -m 700 "$stage/previous"
  for f in "${managed[@]}"; do
    [[ ! -L "$f" && ( ! -e "$f" || -f "$f" ) ]] || fail "请手动核对 $f"
    if [[ -f "$f" ]]; then cp -p -- "$f" "$stage/previous/${f##*/}"; fi
  done
  for f in "${services[@]}"; do
    if systemctl is-active --quiet "$f"; then touch "$stage/$f.active"; fi
    if systemctl is-enabled --quiet "$f"; then touch "$stage/$f.enabled"; fi
  done
  trap 'rollback_install "$?"' EXIT
  if [[ -n "$SITE" ]]; then
    replace_file "$SITE" -m 644 "$stage/Caddyfile"
    if [[ -f "$stage/main" ]]; then
      if [[ -f "$CADDYFILE" ]]; then
        replace_file "$CADDYFILE" -m "$(stat -c %a "$CADDYFILE")" \
          -o "$(stat -c %u "$CADDYFILE")" -g "$(stat -c %g "$CADDYFILE")" "$stage/main"
      else
        replace_file "$CADDYFILE" -m 644 "$stage/main"
      fi
    fi
    caddy validate --adapter caddyfile --config "$CADDYFILE"
  fi
}

rollback_install() {
  local code="$1" f src tmp failed=0
  trap - EXIT
  set +e
  echo "部署失败，正在恢复原程序和配置。" >&2
  if [[ -e "$stage/restarting" ]]; then systemctl stop "$SERVICE.service"; fi
  for f in "${managed[@]}"; do
    src="$stage/previous/${f##*/}"
    if [[ -f "$src" ]]; then
      tmp="$(mktemp "$f.XXXXXX")" && cp -p -- "$src" "$tmp" && mv -fT -- "$tmp" "$f" || failed=1
    else
      rm -f -- "$f" || failed=1
    fi
  done
  if [[ -e "$stage/restarting" ]]; then
    systemctl daemon-reload || failed=1
    for f in "${services[@]}"; do
      if [[ "$f" == caddy && ! -e "$stage/reloading" ]]; then continue; fi
      if [[ ! -e "$stage/$f.enabled" ]]; then systemctl disable "$f" || failed=1; fi
      if [[ ! -e "$stage/$f.active" ]]; then
        systemctl stop "$f" || failed=1
      elif [[ "$f" == caddy ]]; then
        systemctl reload caddy || failed=1
      else
        systemctl restart "$f" || failed=1
      fi
    done
  fi
  if (( failed )); then
    echo "回退不完整，请管理员立即核对。仅 root 可读的临时副本在 $stage/previous" >&2
  else
    rm -rf -- "$stage"
  fi
  exit "$((code == 0 ? 1 : code))"
}

finish_install() {
  if [[ -n "$SITE" ]]; then
    touch "$stage/reloading"
    systemctl enable --now caddy
    systemctl reload caddy
    systemctl is-active --quiet caddy
  fi
  trap 'rm -rf -- "$stage"' EXIT
}
# END shared install helpers

# 门户安装从已校验的本地副本加载以上公共函数。单脚本和标准输入安装仍可独立运行。
if [[ "${1:-}" == --load-install-helpers && "${BASH_SOURCE[0]:-}" != "$0" ]]; then return 0; fi

FRP_VERSION="0.72.1"
INSTALL_DIR="/opt/xingxian-frp"
FRP_PORT=""
MUSIC_PORT=""
DOMAIN=""
TOKEN=""
MIRROR=""

print_usage() {
  cat <<'EOF'
用法:
  sudo bash vps-oneclick.sh [选项]

可选参数:
  --domain <域名>        绑定域名并自动配置 Caddy HTTPS (如 music.example.com)
  --frp-port <端口>      FRP 隧道监听端口 (默认: 7000)
  --music-port <端口>    本机回环映射端口 (默认: 4533)
  --token <密钥>         默认保留原密钥，新装生成 32 字节随机密钥
  --mirror <前缀>        GitHub 下载加速前缀 (国内服务器建议如 https://gh-proxy.com/)
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --domain) DOMAIN="${2:-}"; shift 2 ;;
    --frp-port) FRP_PORT="${2:?缺少隧道端口}"; shift 2 ;;
    --music-port) MUSIC_PORT="${2:?缺少映射端口}"; shift 2 ;;
    --token) TOKEN="${2:-}"; shift 2 ;;
    --mirror) MIRROR="${2:-}"; shift 2 ;;
    -h|--help) print_usage; exit 0 ;;
    *) echo "未知参数: $1"; print_usage; exit 1 ;;
  esac
done

if [[ $EUID -ne 0 ]]; then
  echo "[错误] 请使用 root 或 sudo 运行此脚本。"
  exit 1
fi

ARCH="$(uname -m)"
case "$ARCH" in
  x86_64|amd64) FRP_ARCH="amd64"; SHA=2cd1ea94ad059d457d52a74a5346fa7807ed196187405e834f5547df20ee4394 ;;
  aarch64|arm64) FRP_ARCH="arm64"; SHA=3e871c34999cc25a20078fe3ccd3e58c6bdd339abe7a07320c5431cb08f0ce2d ;;
  *) echo "[错误] 暂不支持架构: $ARCH"; exit 1 ;;
esac

command -v flock >/dev/null || fail "请先安装 util-linux 的 flock"
exec 9>/run/lock/starchord-install.lock
flock -n 9 || fail "另一个星弦部署进程正在运行，请稍后重试"
SERVICE=xingxian-frps
UNIT=/etc/systemd/system/$SERVICE.service
SITE=""
CONFIG="$INSTALL_DIR/frps.toml"
[[ ! -L "$INSTALL_DIR" && ! -L "$CONFIG" && ! -L "$UNIT" ]] || fail "请先核对安装目录和配置的符号链接"
if [[ -f "$CONFIG" ]]; then
  # 升级时保留已有脚本写入的端口和通信密钥。旧版未在服务端声明映射端口。
  if [[ -z "$TOKEN" ]]; then
    TOKEN="$(sed -n 's/^token = "\([^"]*\)"$/\1/p' "$CONFIG")"
    [[ -n "$TOKEN" ]] || { echo "请核对已有 frps.toml 的 token 配置"; exit 1; }
  fi
  FRP_PORT="${FRP_PORT:-$(sed -n 's/^bindPort = \([0-9]*\)$/\1/p' "$CONFIG")}"
  MUSIC_PORT="${MUSIC_PORT:-$(sed -n 's/^allowPorts = \[{ single = \([0-9]*\) }\]$/\1/p' "$CONFIG")}"
fi
FRP_PORT="${FRP_PORT:-7000}"
MUSIC_PORT="${MUSIC_PORT:-4533}"
for port in "$FRP_PORT" "$MUSIC_PORT"; do
  [[ "$port" =~ ^[1-9][0-9]{0,4}$ ]] && ((port >= 1024 && port <= 65535)) ||
    { echo "端口须为 1024–65535 的整数"; exit 1; }
done
[[ "$FRP_PORT" != "$MUSIC_PORT" ]] || { echo "隧道与曲库需要不同的端口"; exit 1; }
[[ -z "$DOMAIN" || "$DOMAIN" =~ ^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+$ ]] ||
  { echo "请传入不带协议与端口的域名"; exit 1; }
if [[ -z "$TOKEN" ]]; then
  TOKEN="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
fi
[[ "$TOKEN" =~ ^[[:alnum:]_.:+/=-]+$ ]] || { echo "Token 字符无效"; exit 1; }

# 兼容带或不带尾部斜杠的 mirror 前缀
if [[ -n "$MIRROR" && "${MIRROR: -1}" != "/" ]]; then
  MIRROR="${MIRROR}/"
fi

FRP_TAR="frp_${FRP_VERSION}_linux_${FRP_ARCH}.tar.gz"
DOWNLOAD_URL="${MIRROR}https://github.com/fatedier/frp/releases/download/v${FRP_VERSION}/${FRP_TAR}"

echo "============================================================"
echo "  星弦远程转发服务端 — 一键部署 (FRP v${FRP_VERSION})"
echo "============================================================"
echo "安装目录   : ${INSTALL_DIR}"
echo "FRP 端口   : ${FRP_PORT}"
if [[ -n "$DOMAIN" ]]; then
  echo "访问模式   : HTTPS 域名 (https://${DOMAIN}) -> 本地 127.0.0.1:${MUSIC_PORT}"
else
  echo "访问模式   : 仅本机 127.0.0.1:$MUSIC_PORT，请另配 HTTPS 反代"
fi
echo ""

stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT

echo "[1/4] 下载 frps (${FRP_ARCH})..."
curl --proto "=https" --proto-redir "=https" -fL --retry 3 --connect-timeout 15 -o "${stage}/${FRP_TAR}" "${DOWNLOAD_URL}"
echo "$SHA  $stage/$FRP_TAR" | sha256sum -c -
tar -xzf "${stage}/${FRP_TAR}" -C "${stage}"
FRPS="$stage/frp_${FRP_VERSION}_linux_${FRP_ARCH}/frps"
echo "[2/4] 验证转发配置..."
umask 077
cat > "$stage/frps.toml" <<EOF
bindAddr = "0.0.0.0"
bindPort = $FRP_PORT
proxyBindAddr = "127.0.0.1"
allowPorts = [{ single = $MUSIC_PORT }]

[auth]
method = "token"
token = "${TOKEN}"

[transport]
tls.force = true
maxPoolCount = 16
heartbeatTimeout = 90
EOF

"$FRPS" verify -c "$stage/frps.toml"
umask 022

cat > "$stage/service" <<EOF
[Unit]
Description=XingXian FRP Relay Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=starchord-frp
Group=starchord-frp
NoNewPrivileges=true
ExecStart=${INSTALL_DIR}/frps -c ${INSTALL_DIR}/frps.toml
Restart=always
RestartSec=3
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF

# 旧版模板允许省略专用账户和回环映射。其他自定义配置须由管理员手工合并。
if [[ -f "$UNIT" ]] && ! cmp -s "$UNIT" "$stage/service"; then
  sed '/^User=/d; /^Group=/d; /^NoNewPrivileges=/d' "$stage/service" > "$stage/legacy"
  cmp -s "$UNIT" "$stage/legacy" || fail "检测到自定义转发单元，请先迁移到 $UNIT.d/relay.conf"
fi
if [[ -f "$CONFIG" ]]; then
  normalize_config() {
    sed -E 's/^bindPort = [0-9]+$/bindPort = PORT/
      s/^allowPorts = \[\{ single = [0-9]+ \}\]$/allowPorts = PORT/
      s/^token = "[^"]+"$/token = "KEY"/' "$1"
  }
  normalize_config "$CONFIG" > "$stage/current"
  normalize_config "$stage/frps.toml" > "$stage/expected"
  sed '/^proxyBindAddr = /d; /^allowPorts = /d' "$stage/expected" > "$stage/legacy"
  cmp -s "$stage/current" "$stage/expected" || cmp -s "$stage/current" "$stage/legacy" ||
    fail "检测到自定义 frps.toml，已保留原文件，请手工合并配置"
fi
CADDYFILE=/etc/caddy/Caddyfile
if [[ -n "$DOMAIN" ]]; then
  if ! command -v caddy >/dev/null; then
    if command -v apt-get >/dev/null; then
      apt-get update
      apt-get install -y caddy
    else
      dnf install -y caddy
    fi
  fi
  cat > "$stage/Caddyfile" <<EOF
# StarChord relay
${DOMAIN} {
    reverse_proxy 127.0.0.1:${MUSIC_PORT}
}
EOF
  sed '1d' "$stage/Caddyfile" > "$stage/relay"
  # 允许显式切换本脚本原有映射端口。
  old_port="$MUSIC_PORT"
  if [[ -f "$CONFIG" ]]; then
    old_port="$(sed -n 's/^allowPorts = \[{ single = \([0-9]*\) }\]$/\1/p' "$CONFIG")"
  fi
  sed "s/:$MUSIC_PORT$/:${old_port:-$MUSIC_PORT}/" "$stage/Caddyfile" > "$stage/legacy-site"
  prepare_site
fi

if ! id -u starchord-frp >/dev/null 2>&1; then
  useradd --system --user-group --no-create-home --shell /usr/sbin/nologin starchord-frp
fi
install -d -m 750 -o root -g starchord-frp "$INSTALL_DIR"
begin_install "$CONFIG" "$INSTALL_DIR/frps" "$CONFIG.previous"
if [[ -f "$CONFIG" ]] && ! cmp -s "$CONFIG" "$stage/frps.toml"; then
  replace_file "$CONFIG.previous" -m 600 "$CONFIG"
fi
replace_file "$INSTALL_DIR/frps" -m 755 "$FRPS"
replace_file "$CONFIG" -m 640 -g starchord-frp "$stage/frps.toml"
echo "[3/4] 配置 systemd 开机自启服务 (xingxian-frps)..."
replace_file "$UNIT" -m 644 "$stage/service"
touch "$stage/restarting"
systemctl daemon-reload
systemctl enable "$SERVICE.service"
systemctl restart "$SERVICE.service"
sleep 1
systemctl is-active --quiet "$SERVICE.service"
finish_install

echo "[4/4] 配置系统防火墙..."
if command -v ufw >/dev/null && LC_ALL=C ufw status | grep -q '^Status: active'; then
  ufw allow "$FRP_PORT/tcp"
  if [[ -n "$DOMAIN" ]]; then
    ufw allow 80/tcp
    ufw allow 443/tcp
  fi
elif command -v firewall-cmd >/dev/null && systemctl is-active --quiet firewalld; then
  firewall-cmd --permanent --add-port="$FRP_PORT/tcp"
  if [[ -n "$DOMAIN" ]]; then
    firewall-cmd --permanent --add-service=http
    firewall-cmd --permanent --add-service=https
  fi
  firewall-cmd --reload
fi
echo "隧道端口 $FRP_PORT，曲库仅监听 127.0.0.1:$MUSIC_PORT。请移除旧的公网曲库和门户放行规则。"
echo "从 $INSTALL_DIR/frps.toml 安全读取 token，在 Windows 上运行同一版本的本地安装脚本。"
echo "Windows 参数 -VpsPort $FRP_PORT -RemoteMusicPort $MUSIC_PORT"
