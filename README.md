# StarChord · 星弦

星弦是一款简洁纯粹的 Android 音乐播放器。你可以直接扫描播放手机本地音频，也可以连接自己部署的 **Navidrome** 或 **WebDAV** 音乐库随时随地听歌。

---

## 文档导航

| 你想做什么 | 阅读这篇指南 |
| --- | --- |
| **在电脑或 NAS 上搭音乐库**（Windows 双击安装/卸载、Linux、群晖/飞牛等 NAS） | [音乐库部署与卸载指南](docs/LIBRARY_DEPLOY.md) |
| **让手机在外面也能听家里的歌**（HTTPS 域名转发、HTTP 内网/Tailscale IP+端口、服务器卸载） | [服务器转发与公网访问指南](docs/SERVER_RELAY.md) |
| **单独卸载云服务器服务**（IP+端口转发、域名 HTTPS、门户、Caddy 与防火墙清理） | [云服务器完整卸载指南](docs/VPS_UNINSTALL.md) |
| **拿源码做二次改造**（自建内置云曲库、用户注册、邀请码、反馈与建议、邮箱找回密码、改名打包） | [二次改造与自建云曲库门户指南](docs/SELF_HOST_CUSTOMIZE.md) |
| **重装或换机前做备份**（音乐库、转发、门户快照与无损恢复） | [备份与恢复指南](docs/BACKUP_RESTORE.md) |
| **手机 App 日常使用**（扫描本机、连接远程曲库、音质、歌单、歌词、下载） | [客户端使用指南](docs/APP_SETUP.md) |
| **隐私、权限与开源许可 / 维护者发版** | [数据与权限](docs/PRIVACY.md) · [发行手册](docs/RELEASE.md) |

---

## 极速上手

### 1. 安装 Android 客户端

支持 Android 8.0 及以上版本：

- **直接安装正式版**：前往 [GitHub Releases](https://github.com/luxiaozhouljt/StarChord/releases/latest) 下载 `-release.apk` 安装即可。
- **只想听手机里的歌**：安装后打开星弦，点首页的 **扫描本机** 并授予音频权限即可开始播放，无需部署任何服务器。

### 2. Windows 电脑 3 分钟搭好自己的音乐库

1. 打开仓库里的 `deploy` 文件夹，**双击运行 `Windows一键安装音乐库.bat`**。
2. 按提示拖入你的音乐文件夹，选择使用模式（在家 / Tailscale 听歌，或连云服务器公网听歌）。
3. 自动打开浏览器后创建管理员账号和普通账号，在手机星弦里打开 **我的 → 设置 → 远程曲库 → 添加自定义服务器** 填入地址即可听歌。
4. 日后不想用了，**双击 `Windows一键卸载音乐库.bat`** 即可干净卸载（绝不删除你的歌曲文件）。

详细步骤（含 Linux、NAS、服务器转发和卸载方法）请查看上方文档导航。

---

## 从源码构建（开发者）

本地需要 JDK 21、Android SDK（Platform 37.1 / Build-Tools 37.0.0）与 Git：

```powershell
# 编译可与正式版共存的调试版（星弦·测试）
.\gradlew.bat :app:assembleDebug

# 安装到 USB 连接的 Android 手机
adb install app/build/outputs/apk/debug/app-debug.apk
```

如果你想把源码里的内置云曲库、注册、邀请码、反馈和邮箱改成自己的服务器，请查看 [二次改造与自建云曲库门户指南](docs/SELF_HOST_CUSTOMIZE.md)。

维护者完整构建与验收检查：

```powershell
python -B tools/release_check.py doctor
python -B tools/release_check.py check
```

---

## 卸载客户端

- **正式版**：在手机 **设置 → 应用 → 星弦 → 卸载**。卸载会移除本机设置、应用内歌单和离线下载，但**不会删除手机 `Music` 文件夹里的原音频**。
- **源码调试版**：连接设备后执行 `adb uninstall com.starchord.app.debug`。

---

参阅版本说明：[v5.0.0](releases/v5.0.0.md)。  
项目按 [MIT 许可证](LICENSE) 发布，第三方开源许可见 [依赖清单](docs/THIRD_PARTY.json)。
