#!/usr/bin/env bash
# ==============================================================================
# StarChord (星弦) — Linux 云服务器一键卸载与清理脚本
# 支持按需卸载：
#   1. FRP 转发服务端 (xingxian-frps)
#   2. 星弦门户服务端 (starchord-feedback)
#   3. Caddy 中的星弦站点配置 (/etc/caddy/starchord.caddy)
# 安全说明：不会删除同一台服务器上的其他网站或数据库。
# ==============================================================================
set -euo pipefail

UNINSTALL_FRPS=false
UNINSTALL_PORTAL=false
UNINSTALL_CADDY_SITE=false
PURGE_DATA=false
NON_INTERACTIVE=false

print_usage() {
  cat <<'EOF'
用法:
  sudo bash deploy/vps-uninstall-all.sh              # 交互式菜单（推荐小白使用）
  sudo bash deploy/vps-uninstall-all.sh --frps       # 仅卸载 FRP 转发服务
  sudo bash deploy/vps-uninstall-all.sh --portal     # 仅卸载星弦门户服务
  sudo bash deploy/vps-uninstall-all.sh --all        # 卸载全部星弦服务和 Caddy 星弦路由
  sudo bash deploy/vps-uninstall-all.sh --all --purge-data  # 卸载全部并彻底删除数据与配置目录
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --frps) UNINSTALL_FRPS=true; NON_INTERACTIVE=true; shift ;;
    --portal) UNINSTALL_PORTAL=true; NON_INTERACTIVE=true; shift ;;
    --caddy-site) UNINSTALL_CADDY_SITE=true; NON_INTERACTIVE=true; shift ;;
    --all) UNINSTALL_FRPS=true; UNINSTALL_PORTAL=true; UNINSTALL_CADDY_SITE=true; NON_INTERACTIVE=true; shift ;;
    --purge-data) PURGE_DATA=true; shift ;;
    -h|--help) print_usage; exit 0 ;;
    *) echo "未知参数: $1" >&2; print_usage; exit 1 ;;
  esac
done

if [[ $EUID -ne 0 ]]; then
  echo "[错误] 请使用 root 或 sudo 运行此脚本：sudo bash deploy/vps-uninstall-all.sh" >&2
  exit 1
fi

has_frps=false
has_portal=false
has_caddy_site=false
[[ -e /etc/systemd/system/xingxian-frps.service || -d /opt/xingxian-frp ]] && has_frps=true
[[ -e /etc/systemd/system/starchord-feedback.service || -d /opt/starchord-feedback || -d /var/lib/starchord-feedback ]] && has_portal=true
[[ -f /etc/caddy/starchord.caddy ]] && has_caddy_site=true

if [[ "$NON_INTERACTIVE" == false ]]; then
  echo "============================================================"
  echo "  星弦 (StarChord) Linux 服务器一键卸载工具"
  echo "============================================================"
  echo "当前服务器检测结果："
  echo "  - FRP 转发服务 (xingxian-frps)      : $([[ "$has_frps" == true ]] && echo '已安装' || echo '未检测到')"
  echo "  - 星弦门户服务 (starchord-feedback) : $([[ "$has_portal" == true ]] && echo '已安装' || echo '未检测到')"
  echo "  - Caddy 星弦站点 (starchord.caddy)  : $([[ "$has_caddy_site" == true ]] && echo '已配置' || echo '未检测到')"
  echo ""
  echo "请选择要卸载的内容："
  echo "  [1] 仅卸载 FRP 转发服务（保留门户）"
  echo "  [2] 仅卸载星弦门户服务（保留 FRP 转发）"
  echo "  [3] 卸载全部星弦服务（FRP + 门户 + Caddy 星弦站点，保留其他网站）"
  echo "  [0] 取消退出"
  echo ""
  read -r -p "请输入数字 0~3: " choice
  case "$choice" in
    1) UNINSTALL_FRPS=true ;;
    2) UNINSTALL_PORTAL=true ;;
    3) UNINSTALL_FRPS=true; UNINSTALL_PORTAL=true; UNINSTALL_CADDY_SITE=true ;;
    0) echo "已取消。"; exit 0 ;;
    *) echo "无效选项，已取消。"; exit 1 ;;
  esac

  echo ""
  read -r -p "是否连同配置文件与数据库一起彻底删除？(输入 YES 彻底删除，直接回车则保留配置和数据方便日后恢复): " purge_ans
  if [[ "$purge_ans" == "YES" ]]; then
    PURGE_DATA=true
  fi
fi

remove_caddy_site() {
  local main="/etc/caddy/Caddyfile"
  local site="/etc/caddy/starchord.caddy"
  if [[ ! -f "$site" && ! -f "$main" ]]; then
    return 0
  fi
  echo "[Caddy] 正在移除星弦专用站点配置..."
  if [[ -f "$main" ]] && grep -Fq "import $site" "$main"; then
    local bak="${main}.bak-$(date +%Y%m%d%H%M%S)"
    cp -p "$main" "$bak"
    grep -Fxv "import $site" "$main" > "${main}.tmp"
    mv -f "${main}.tmp" "$main"
    echo "  已备份原 Caddyfile 到 $bak 并移除星弦 import 行。"
  fi
  if [[ -f "$site" ]]; then
    rm -f "$site"
    echo "  已删除 $site"
  fi
  if command -v caddy >/dev/null 2>&1 && systemctl is-active --quiet caddy; then
    if [[ -s "$main" ]] && grep -q '[^[:space:]]' "$main"; then
      if caddy validate --adapter caddyfile --config "$main" >/dev/null 2>&1; then
        systemctl reload caddy
        echo "  已重新加载 Caddy（其他站点不受影响）。"
      else
        echo "  [警告] Caddyfile 校验未通过，请手动检查 $main" >&2
      fi
    else
      systemctl disable --now caddy || true
      echo "  Caddyfile 已无其他站点，已停止并禁用 Caddy。"
    fi
  fi
}

remove_frps() {
  echo "[FRP] 正在停止并卸载 xingxian-frps..."
  if systemctl list-unit-files xingxian-frps.service >/dev/null 2>&1; then
    systemctl disable --now xingxian-frps.service 2>/dev/null || true
  fi
  rm -f /etc/systemd/system/xingxian-frps.service
  rm -rf /etc/systemd/system/xingxian-frps.service.d
  if [[ "$PURGE_DATA" == true ]]; then
    rm -rf /opt/xingxian-frp
    if id -u starchord-frp >/dev/null 2>&1; then
      userdel starchord-frp 2>/dev/null || true
    fi
    echo "  已彻底删除 /opt/xingxian-frp 及系统账户 starchord-frp。"
  else
    rm -f /opt/xingxian-frp/frps
    echo "  已删除 frps 程序与服务单元，保留配置文件：/opt/xingxian-frp/frps.toml"
  fi
}

remove_portal() {
  echo "[门户] 正在停止并卸载 starchord-feedback..."
  if systemctl list-unit-files starchord-feedback.service >/dev/null 2>&1; then
    systemctl disable --now starchord-feedback.service 2>/dev/null || true
  fi
  rm -f /etc/systemd/system/starchord-feedback.service
  if [[ "$PURGE_DATA" == true ]]; then
    rm -rf /etc/systemd/system/starchord-feedback.service.d
    rm -rf /opt/starchord-feedback /etc/starchord-feedback /var/lib/starchord-feedback
    if id -u starchord-feedback >/dev/null 2>&1; then
      userdel starchord-feedback 2>/dev/null || true
    fi
    echo "  已彻底删除 /opt/starchord-feedback、/etc/starchord-feedback、/var/lib/starchord-feedback 及系统账户。"
  else
    rm -rf /opt/starchord-feedback
    echo "  已删除门户程序与服务单元，保留配置与数据："
    echo "    - 配置与密钥：/etc/starchord-feedback"
    echo "    - 反馈与邀请码数据：/var/lib/starchord-feedback"
  fi
}

[[ "$UNINSTALL_CADDY_SITE" == true ]] && remove_caddy_site
[[ "$UNINSTALL_FRPS" == true ]] && remove_frps
[[ "$UNINSTALL_PORTAL" == true ]] && remove_portal

systemctl daemon-reload
echo ""
echo "============================================================"
echo "  卸载操作已完成！"
echo "============================================================"
echo "后续建议："
echo "  1. 如不再使用 FRP，请在云服务器控制台安全组关闭 TCP 7000 端口。"
echo "  2. 如整台服务器也不再使用 Caddy，可执行：sudo apt remove --purge caddy"
