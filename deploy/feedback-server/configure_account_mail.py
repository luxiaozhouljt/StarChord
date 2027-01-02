"""Create the mail configuration once on a systemd host. Does not send mail or restart services."""
import getpass
import json
import os
from pathlib import Path
import re
import secrets
import sys
import tempfile
import warnings


def prompt_settings():
    host = input("SMTP 主机名（不带端口）: ").strip()
    tls = input("连接方式 ssl 或 starttls [ssl]: ").strip().lower() or "ssl"
    default = 465 if tls == "ssl" else 587
    port = input(f"端口 [{default}]: ").strip() or str(default)
    sender = input("发件邮箱: ").strip()
    user = input("SMTP 用户名 [与发件邮箱相同]: ").strip() or sender
    if not (re.fullmatch(r"[a-zA-Z0-9.-]+", host) and "." in host and tls in ("ssl", "starttls")
            and re.fullmatch("[0-9]{1,5}", port) and 1 <= int(port) <= 65535
            and re.fullmatch(r"[A-Za-z0-9_+.%'-]+@[a-zA-Z0-9.-]+\.[a-zA-Z0-9-]+", sender)):
        sys.exit("配置格式无效，未写入文件")
    print(f"确认邮件服务器 {host}:{port} ({tls})，请核对服务商提供的地址。")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        password = getpass.getpass("SMTP 专用授权码（隐藏输入，回车取消）: ")
    if not password.strip():
        sys.exit("已取消")
    return dict(host=host, port=int(port), tls=tls, user=user, password=password,
                secret=secrets.token_hex(32), **{"from": sender})


def create(path, uid, gid):
    if path.is_symlink() or path.exists():
        sys.exit("已存在邮件配置，请保留原密钥，不会覆盖。")
    settings = prompt_settings()
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent) as out:
        json.dump(settings, out)
        out.flush()
        os.fsync(out.fileno())
        os.fchmod(out.fileno(), 0o600)
        os.fchown(out.fileno(), uid, gid)
        os.link(out.name, path)


if __name__ == "__main__":
    if os.name != "posix" or os.geteuid() != 0 or not sys.stdin.isatty():
        sys.exit("请在 Ubuntu 交互式终端使用 sudo 执行")
    import pwd
    service = pwd.getpwnam("starchord-feedback")
    folder = Path("/etc/starchord-feedback")
    if (not service.pw_uid or folder.is_symlink() or not folder.is_dir()
            or folder.stat().st_uid != 0 or folder.stat().st_mode & 0o022):
        sys.exit("请先核对专用账户和配置目录")
    create(folder / "account-mail.json", service.pw_uid, service.pw_gid)
    print("MAIL_CONFIG_CREATED，启用前请加密备份该文件。")
