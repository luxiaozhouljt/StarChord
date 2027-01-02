#!/usr/bin/env bash
# 从已核验的同一提交运行本脚本和 feedback-server/feedback_server.py。
# sudo bash deploy/vps-https-feedback-setup.sh --domain music.example.com
# sudo bash deploy/vps-https-feedback-setup.sh --ip-only   # 仅供同机反向代理使用
set -euo pipefail

DOMAIN=""
WEBHOOK_URL=""
NAVIDROME_UPSTREAM="127.0.0.1:4533"
FEEDBACK_PORT="4534"
IP_ONLY=false

fail() { echo "$1" >&2; exit 1; }
while [[ $# -gt 0 ]]; do
  case "$1" in
    --domain) DOMAIN="${2:?缺少域名}"; shift 2 ;;
    --webhook) WEBHOOK_URL="${2:?缺少通知地址}"; shift 2 ;;
    --navidrome-upstream) NAVIDROME_UPSTREAM="${2:?缺少曲库地址}"; shift 2 ;;
    --feedback-port) FEEDBACK_PORT="${2:?缺少门户端口}"; shift 2 ;;
    --mirror) echo "已忽略旧参数 --mirror，门户程序从本地读取。"; shift 2 ;;
    --ip-only) IP_ONLY=true; shift ;;
    *) fail "未知参数: $1" ;;
  esac
done

[[ $EUID -eq 0 ]] || fail "请使用 root 或 sudo 运行此脚本。"
if [[ "$IP_ONLY" == true ]]; then
  [[ -z "$DOMAIN" ]] || fail "--domain 和 --ip-only 只能选一项"
else
  [[ "$DOMAIN" =~ ^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+$ ]] || fail "请指定 --domain 有效域名或 --ip-only"
fi
[[ "$NAVIDROME_UPSTREAM" =~ ^(127\.0\.0\.1|localhost):[0-9]+$ ]] || fail "曲库上游须为 127.0.0.1:端口 或 localhost:端口"
for port in "$FEEDBACK_PORT" "${NAVIDROME_UPSTREAM##*:}"; do
  [[ "$port" =~ ^[1-9][0-9]{0,4}$ ]] && (( port >= 1024 && port <= 65535 )) || fail "请输入 1024 到 65535 之间的端口"
done
[[ "$FEEDBACK_PORT" != "${NAVIDROME_UPSTREAM##*:}" ]] || fail "曲库和门户端口须不同"

command -v flock >/dev/null || fail "请先安装 util-linux 的 flock"
exec 9>/run/lock/starchord-install.lock
flock -n 9 || fail "另一个星弦部署进程正在运行，请稍后重试"
SITE=""
SERVICE=starchord-feedback
UNIT="/etc/systemd/system/$SERVICE.service"
INSTALL_DIR="/opt/starchord-feedback"
DATA_DIR="/var/lib/starchord-feedback"
CREDENTIAL_DIR="/etc/starchord-feedback"
CADDYFILE="/etc/caddy/Caddyfile"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SOURCE="$SCRIPT_DIR/feedback-server/feedback_server.py"
PORTAL_SHA256="03ac2e347699a06eb558038aa29e1e3094c78059bb630c660d7fb4920369db9c"

echo "[1/4] 校验本地门户程序和原配置..."
[[ -f "$SOURCE" && ! -L "$SOURCE" ]] || fail "缺失同版本 feedback-server/feedback_server.py"
stage="$(mktemp -d)"
trap 'rm -rf -- "$stage"' EXIT
# 只从同一版本的本地副本加载共享安装函数。
HELPERS_SHA256="92592ebcb6e9e4d4ca94e6c73a45dc1340ac213409a66247c866a4d22eb4c60b"
install -m 600 "$SCRIPT_DIR/vps-oneclick.sh" "$stage/installer"
echo "$HELPERS_SHA256  $stage/installer" | sha256sum -c - || fail "安装脚本 SHA-256 不符，请核对同版本源码与 LF 换行"
# shellcheck source=vps-oneclick.sh
source "$stage/installer" --load-install-helpers
install -m 644 "$SOURCE" "$stage/feedback_server.py"
echo "$PORTAL_SHA256  $stage/feedback_server.py" | sha256sum -c - || fail "门户 SHA-256 不符，请核对同版本源码与 LF 换行"
python3 -I -c 'import sys; sys.exit(sys.version_info < (3, 10))' || fail "门户需 Python 3.10 或更新版本"

for path in "$INSTALL_DIR" "$DATA_DIR" "$CREDENTIAL_DIR" "$UNIT" "$DATA_DIR/downloads"; do
  [[ ! -L "$path" ]] || fail "请手动核对符号链接 $path"
done
# 保留已分离的凭据，缺失时独立生成。旧版 URL 令牌文件不参与迁移。
for name in admin publish; do
  file="$CREDENTIAL_DIR/$name.token"
  if [[ -e "$file" || -L "$file" ]]; then
    [[ -f "$file" && ! -L "$file" ]] || fail "无效的凭据文件 $file"
    install -m 600 "$file" "$stage/$name.token"
  else
    (umask 077; head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' > "$stage/$name.token")
  fi
done

WEBHOOK_FILE="$CREDENTIAL_DIR/webhook.url"
[[ ! -L "$WEBHOOK_FILE" ]] || fail "请手动核对通知文件"
if [[ -n "$WEBHOOK_URL" ]]; then
  (umask 077; printf '%s' "$WEBHOOK_URL" > "$stage/webhook.url")
elif [[ -s "$WEBHOOK_FILE" ]]; then
  install -m 600 "$WEBHOOK_FILE" "$stage/webhook.url"
else
  WEBHOOK_FILE=""
fi

# 用已核验的服务模块预检凭据格式。以非 __main__ 名称加载，不创建数据库或启动监听。
ADMIN_TOKEN_FILE="$stage/admin.token" PUBLISH_TOKEN_FILE="$stage/publish.token" \
WEBHOOK_URL="" WEBHOOK_URL_FILE="${WEBHOOK_FILE:+$stage/webhook.url}" \
  python3 -IB -c 'import runpy, sys; runpy.run_path(sys.argv[1])' "$stage/feedback_server.py"

cat > "$stage/service" <<EOF
[Unit]
Description=StarChord Feedback & Missing-Song Wishlist Service
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$SERVICE
Group=$SERVICE
UMask=0077
NoNewPrivileges=true
ReadOnlyPaths=$CREDENTIAL_DIR
ExecStart=/usr/bin/env FEEDBACK_BIND=127.0.0.1 /usr/bin/python3 $INSTALL_DIR/feedback_server.py
Environment=FEEDBACK_PORT=$FEEDBACK_PORT
Environment=FEEDBACK_DATA_DIR=$DATA_DIR
Environment=STARCHORD_PORTAL_BASE_URL=${DOMAIN:+https://$DOMAIN}
Environment=ADMIN_TOKEN_FILE=$CREDENTIAL_DIR/admin.token
Environment=PUBLISH_TOKEN_FILE=$CREDENTIAL_DIR/publish.token
Environment=WEBHOOK_URL_FILE=$WEBHOOK_FILE
Environment=RATE_LIMIT_MAX=5
Environment=RATE_LIMIT_WINDOW=600
Environment=LIBRARY_BASE_URL=
Environment=LIBRARY_NAME=星弦云曲库
Environment=NAVIDROME_INTERNAL_URL=http://$NAVIDROME_UPSTREAM
Environment=NAVIDROME_ADMIN_USER=
Environment=NAVIDROME_ADMIN_PASS=
Environment=INVITE_CODE=
Restart=on-failure
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

# 只替换脚本的标准单元，业务自定义项由 service.d 下的 drop-in 保留。
if [[ -f "$UNIT" ]]; then
  sed -E '/^(User|Group|UMask|NoNewPrivileges|ReadOnlyPaths)=/d
    s|^ExecStart=/usr/bin/env FEEDBACK_BIND=127.0.0.1 |ExecStart=|
    /^Environment=(ADMIN_TOKEN_FILE|PUBLISH_TOKEN_FILE|WEBHOOK_URL_FILE|STARCHORD_PORTAL_BASE_URL)=/d' "$stage/service" > "$stage/legacy"
  # 只识别脚本生成的标准凭据路径，保留运维人员自定义的文件位置。
  for entry in ADMIN_TOKEN_FILE:admin.token PUBLISH_TOKEN_FILE:publish.token WEBHOOK_URL_FILE:webhook.url; do
    key="Environment=${entry%:*}="
    if grep -F "$key" "$UNIT" | grep -Fvx -e "$key" -e "$key$CREDENTIAL_DIR/${entry#*:}" >/dev/null; then
      fail "检测到自定义凭据路径，请先将其配置迁至 $UNIT.d/portal.conf 并核对权限"
    fi
  done
  sed -E '/^Environment=(FEEDBACK_BIND|ADMIN_TOKEN|WEBHOOK_URL|ADMIN_TOKEN_FILE|PUBLISH_TOKEN_FILE|WEBHOOK_URL_FILE)=/d' "$UNIT" > "$stage/current"
  sed -E '/^Environment=WEBHOOK_URL_FILE=/d' "$UNIT" > "$stage/current-private"
  sed -E '/^Environment=WEBHOOK_URL_FILE=/d' "$stage/service" > "$stage/service-private"
  # 第 04 项的标准服务未写入门户来源。只在旧文件没有此项时匹配旧模板。
  if ! grep -q '^Environment=STARCHORD_PORTAL_BASE_URL=' "$UNIT"; then
    sed -i '/^Environment=STARCHORD_PORTAL_BASE_URL=/d' "$stage/service-private"
  fi
  if ! cmp -s "$stage/legacy" "$stage/current" && ! cmp -s "$stage/current-private" "$stage/service-private"; then
    fail "检测到自定义服务单元，请核对端口并先将自定义配置迁至 $UNIT.d/portal.conf"
  fi
  if [[ -z "$WEBHOOK_FILE" ]] && grep -q '^Environment=WEBHOOK_URL=.' "$UNIT"; then
    fail "请先将原有 Webhook 迁到 $CREDENTIAL_DIR/webhook.url 或传入 --webhook"
  fi
fi

if [[ "$IP_ONLY" == false ]]; then
  cat > "$stage/Caddyfile" <<EOF
${DOMAIN} {
    encode zstd gzip

    header {
        Strict-Transport-Security "max-age=31536000; includeSubDomains"
        X-Content-Type-Options "nosniff"
    }
    header ?Referrer-Policy "no-referrer"

    handle /api/feedback* {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    handle /api/client-config {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    @registration path /api/register /api/register/account
    handle @registration {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    handle /api/app/* {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    handle /downloads/* {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    handle /admin/* {
        reverse_proxy 127.0.0.1:${FEEDBACK_PORT}
    }

    handle {
        reverse_proxy ${NAVIDROME_UPSTREAM}
    }
}
EOF
  printf '%s {\n    reverse_proxy %s\n}\n' "$DOMAIN" "$NAVIDROME_UPSTREAM" > "$stage/relay"
  # BEGIN previous portal templates
  sed '/^    @registration path /d; s|handle @registration {|handle /api/register {|' \
    "$stage/Caddyfile" > "$stage/previous-portal"
  sed '/^    header ?Referrer-Policy/d; /X-Content-Type-Options/a\        Referrer-Policy "no-referrer"' \
    "$stage/previous-portal" > "$stage/legacy-site"
  # END previous portal templates
  if ! command -v caddy >/dev/null; then
    if command -v apt-get >/dev/null; then
      apt-get update
      apt-get install -y caddy
    elif command -v dnf >/dev/null; then
      dnf install -y caddy
    else
      fail "请使用系统软件仓库安装 Caddy 后重试"
    fi
  fi
  prepare_site
fi

echo "[2/4] 配置门户独立账户与文件权限..."
if ! id -u "$SERVICE" >/dev/null 2>&1; then
  useradd --system --user-group --no-create-home --shell /usr/sbin/nologin "$SERVICE"
fi
[[ "$(id -u "$SERVICE")" != 0 && "$(id -gn "$SERVICE")" == "$SERVICE" ]] || fail "请核对门户服务账户与同名专用组"
install -d -m 755 -o root -g root "$INSTALL_DIR"
install -d -m 710 -o root -g "$SERVICE" "$CREDENTIAL_DIR"
begin_install "$INSTALL_DIR/feedback_server.py" "$CREDENTIAL_DIR/admin.token" \
  "$CREDENTIAL_DIR/publish.token" "$CREDENTIAL_DIR/webhook.url"
touch "$stage/restarting"


# 旧版本以 root 写入 SQLite 和 APK。先停写，再转交门户所需文件，不改其他备份和旧令牌。
if systemctl is-active --quiet "$SERVICE.service"; then
  systemctl stop "$SERVICE.service"
fi
install -d -m 700 -o "$SERVICE" -g "$SERVICE" "$DATA_DIR" "$DATA_DIR/downloads"
find "$DATA_DIR" -maxdepth 1 -type f \( -name feedback.db -o -name 'feedback.db-*' \
  -o -name feedback.jsonl -o -name app_release.json \) -exec chown -h "$SERVICE:$SERVICE" {} +
find "$DATA_DIR/downloads" -maxdepth 1 -type f -name '*.apk' -exec chown -h "$SERVICE:$SERVICE" {} +
for file in "$stage"/*.token "$stage"/webhook.url; do
  if [[ -f "$file" ]]; then
    replace_file "$CREDENTIAL_DIR/${file##*/}" -m 600 -o "$SERVICE" -g "$SERVICE" "$file"
  fi
done
replace_file "$INSTALL_DIR/feedback_server.py" -m 644 "$stage/feedback_server.py"
replace_file "$UNIT" -m 644 "$stage/service"
systemctl daemon-reload
systemctl enable "$SERVICE.service"
systemctl restart "$SERVICE.service"
# 不依赖环境代理，也不跟随重定向。读取固定路径的状态码，绝不写入业务数据。
python3 -I - "$FEEDBACK_PORT" <<'PY'
import http.client, sys, time
for attempt in range(12):
    connection = http.client.HTTPConnection("127.0.0.1", int(sys.argv[1]), timeout=2)
    try:
        connection.request("GET", "/ready")
        if connection.getresponse().status == 200:
            break
    except (OSError, http.client.HTTPException):
        pass
    finally:
        connection.close()
    time.sleep(1)
else:
    sys.exit("门户就绪检查失败，请核对服务日志及数据目录")
PY
systemctl is-active --quiet "$SERVICE.service"
finish_install
echo "管理和发布凭据分别存于 $CREDENTIAL_DIR/admin.token 与 $CREDENTIAL_DIR/publish.token，仅供管理员安全读取。"

echo "[3/4] 门户仅监听本机 127.0.0.1:$FEEDBACK_PORT"
if [[ "$IP_ONLY" == true ]]; then
  echo "[4/4] 请由同机 HTTPS 代理转发至门户，并收回公网曲库和门户端口的放行规则。"
  echo "发布本站 APK 前，请在 $UNIT.d/portal.conf 中设置 STARCHORD_PORTAL_BASE_URL 为公开 HTTPS 来源。"
  exit 0
fi

echo "[4/4] 全部部署完成！"
echo "============================================================"
echo " 1. StarChord 远程曲库 HTTPS 地址："
echo "    https://${DOMAIN}"
echo " 2. StarChord 反馈接口（自动推导，无需手动填）："
echo "    https://${DOMAIN}/api/feedback"
echo " 3. 管理员查看 Bug 与缺歌清单："
echo "    https://${DOMAIN}/admin/feedback"
echo " 4. 安全加固提醒："
echo "    - 请在云厂商防火墙放行 TCP 80 / 443（以及 frp 所需的 7000）"
echo "    - 请在云防火墙关闭公网 TCP 4533 与 4534，所有流量统一走 443 HTTPS！"
echo "============================================================"
