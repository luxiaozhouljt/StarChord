# 构建星弦离线部署包

给运维人员的入口是解压目录里的 `Start.html`。音乐库部署在[音乐库部署与卸载](../docs/LIBRARY_DEPLOY.md)中，服务器转发在[服务器转发与公网访问](../docs/SERVER_RELAY.md)中，备份与恢复在[备份与恢复](../docs/BACKUP_RESTORE.md)中。本文只说明如何从源代码更新这些交付文件。

## 准备

在 Android 仓库根目录运行，使用 Python 3.10 或更新版本。可在独立虚拟环境里用项目给出的散列安装依赖，已准备好相同版本时跳过第一行。

```shell
python -m pip install --require-hashes -r tools/requirements-handbook.txt
python -B tools/test_build_ops.py
```

## 三种输出任选其一

| 交付对象 | 构建命令 | 入口 |
| --- | --- | --- |
| 已熟悉流程的运维人员 | `python -B tools/build_ops.py build/ops` | `StarChord-ops.zip` 内的 `StarChord-guide.html` |
| 一般自建用户 | `python -B tools/build_ops.py build/setup --wizard` | `StarChord-reinstall-kit.zip` 内的 `Start.html` |
| 需要纸质检查单的用户 | `python -B tools/build_ops.py build/paper --checklist ../output/pdf/StarChord-reinstall.pdf` | 同一向导带空白 PDF 附件 |

输出目录须为空或尚未创建，以免旧文件混入。解压整个 ZIP 后再打开，站内链接指向同目录手册。网页在本地工作，点击外部资料链接、在线下载软件时需要网络。页面不会自动连接服务器或安装程序。

- 构建时从 [版本记录](../releases/versions.properties)读取最新版本，收录最近两份版本说明。每个归档包含一份 `SHA256SUMS`，外层同时生成单文件 `.sha256`。复制到另一台电脑后在 Windows CMD 用 `certutil -hashfile StarChord-reinstall-kit.zip SHA256`，或在 Linux 运行 `sha256sum -c StarChord-reinstall-kit.zip.sha256`，对照可信来源的校验值。
- 无 PDF 时用 `--wizard`，右上角链接到验收步骤。只有经过检查的对应版本空白 PDF 才能随包分发。更新表单后检查打印预览、勾选和取消、保存后重开、隐藏字段、元数据和附件，再审核 [构建工具](build_ops.py) 的空白文件散列。保留用户填写后的副本在私有位置。
- 修改向导、站内标题或锚点后运行测试并实际打开向导，核对三种重装路线、六种连接入口、窄屏显示与码率计算。修改安装器时同时验证文件散列和脚本依赖。构建工具只按清单读取仓库资源，实际的 TOML、数据库、日志、令牌和签名文件不得加入清单。
