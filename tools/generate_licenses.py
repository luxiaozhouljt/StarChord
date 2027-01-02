"""Build the offline Android release notices from Gradle's artifact TSV. No network access."""
import argparse
import hashlib
import io
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

MANIFEST = Path("docs/THIRD_PARTY.json")
OFFLINE = Path("app/src/main/assets/third_party/NOTICE.txt")
APACHE_URL = re.compile(r"https?://(?:www\.)?apache\.org/licenses/LICENSE-2\.0(?:\.txt|\.html)?/?", re.I)
# The full Apache 2.0 license with its appendix. Only reuse it if actually present
# in the selected runtime artifacts and the POM points to the same license.
APACHE_FULL = "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
LEGAL = re.compile(r"licen[cs]e|copying|notice|copyright", re.I)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def valid(coordinates):
    return all(v not in ("", ".", "..") and not re.search(r"[/\\:\s]", v) for v in coordinates)


def pom_licenses(cache, coordinates, record):
    """Maven license metadata can be inherited even across differing versions."""
    while True:
        gav = ":".join(coordinates)
        if not valid(coordinates) or gav in record["poms"]:
            record["gaps"].append("无效或循环的 POM 继承关系")
            return []
        matches = sorted(cache.joinpath(*coordinates).glob("*/*.pom"))
        if not matches:
            record["gaps"].append(f"本地缺少 {gav} 的 POM")
            return []
        content = matches[0].read_bytes()
        if any(p.read_bytes() != content for p in matches[1:]):
            raise ValueError(f"{gav} 存在内容不同的多份 POM，需人工核对")
        record["poms"][gav] = digest(content)
        pom = ET.fromstring(content)
        licenses = []
        for item in pom.findall("{*}licenses/{*}license"):
            name = item.findtext("{*}name", "").strip()
            url = item.findtext("{*}url", "").strip()
            if name or url:
                licenses.append({"name": name, "url": url, "source": gav})
        if licenses:
            return licenses
        parent = pom.find("{*}parent")
        if parent is None:
            record["gaps"].append("POM 未找到许可声明")
            return []
        coordinates = [parent.findtext("{*}" + field, "").strip()
                       for field in ("groupId", "artifactId", "version")]


def archive_texts(archive, record, texts, prefix=""):
    for entry in sorted(archive.infolist(), key=lambda i: i.filename):
        path = Path(entry.filename)
        source = prefix + entry.filename
        if entry.is_dir():
            continue
        if not prefix and path.suffix.lower() == ".jar":
            with zipfile.ZipFile(io.BytesIO(archive.read(entry))) as nested:
                archive_texts(nested, record, texts, source + "!/")
            continue
        if not LEGAL.search(path.name) or path.suffix.lower() in (".class", ".dex", ".so"):
            continue
        raw = archive.read(entry)
        try:
            text = raw.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = ""
        if not text.strip() or "\x00" in text:
            record["gaps"].append(f"需人工检查非 UTF-8 或空声明 {source}")
            continue
        checksum = digest(raw)
        texts[checksum] = text
        record["embedded"][source] = checksum


def build(tsv, cache):
    records, texts, seen = [], {}, set()
    for row in sorted(set(tsv.read_text("utf-8-sig").splitlines())):
        group, module, version, filename = row.split("\t")
        coordinates = (group, module, version)
        gav = ":".join(coordinates)
        path = Path(filename)
        if not valid(coordinates) or (gav, path.name) in seen:
            raise ValueError(f"无效或重复的制品 {gav} {path.name}")
        seen.add((gav, path.name))
        record = {
            "coordinate": gav, "artifact": path.name, "sha256": digest(path.read_bytes()),
            "poms": {}, "embedded": {}, "gaps": []
        }
        record["licenses"] = pom_licenses(cache, coordinates, record)
        with zipfile.ZipFile(path) as archive:
            archive_texts(archive, record, texts)
        records.append(record)
    if not records:
        raise ValueError("制品列表为空")

    ids = {key: f"T{i:03}" for i, key in enumerate(sorted(texts), 1)}
    notices = sum(any("notice" in name.lower() for name in item["embedded"]) for item in records)
    lines = [
        "星弦 Android 版第三方许可",
        "",
        f"共 {len(records)} 份外部运行时制品，按 releaseRuntimeClasspath 解析。",
        "本清单不包含本项目模块、测试工具、远程服务或独立下载的服务器程序。",
        f"其中 {notices} 份含独立命名的 NOTICE 声明。",
        "“附带”指在制品中找到的许可、NOTICE 或版权文件。未找到不代表原项目没有其他声明。",
        "“共用”仅指 POM 声明相同且在本批其他制品中找到的标准许可全文。",
        "文末按文件内容去重，保留不同版本的原文。未核实项请查阅对应上游版本。",
        "",
    ]
    for record in records:
        labels = []
        for lic in record["licenses"]:
            if APACHE_URL.fullmatch(lic["url"]):
                labels.append("Apache-2.0")
                if APACHE_FULL in ids and APACHE_FULL not in record["embedded"].values():
                    lic["shared"] = ids[APACHE_FULL]
            else:
                labels.append(lic["name"] or lic["url"])
        attached = {name: ids[key] for name, key in record["embedded"].items()}
        record["embedded"] = attached
        shared = sorted({lic["shared"] for lic in record["licenses"] if "shared" in lic})
        if not any(re.search(r"licen[cs]e|copying", name, re.I) for name in attached) and not shared:
            record["gaps"].append("未匹配许可原文")
        references = "附带 " + "、".join(sorted(set(attached.values()))) if attached else "未找到附带声明"
        if shared:
            references += " · 共用 " + "、".join(shared)
        lines += [record["coordinate"], f"{' / '.join(labels) or '声明未知'} · {references}"]
        lines += record["gaps"] + [""]
    for key, title in ids.items():
        lines += [f"── {title} ──", texts[key], ""]
    manifest = {
        "configuration": "releaseRuntimeClasspath",
        "asset": OFFLINE.as_posix(), "texts": {v: k for k, v in ids.items()}, "artifacts": records,
    }
    offline = "\n".join(lines).replace("\r\n", "\n")
    return {MANIFEST: json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", OFFLINE: offline}


def main():
    home = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle"))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tsv", type=Path, help="group, artifact, version, file (tab-separated, no header)")
    parser.add_argument("--cache", type=Path, default=home / "caches/modules-2/files-2.1")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--check", action="store_true", help="Verify checked-in outputs without writing")
    args = parser.parse_args()
    if not args.cache.is_dir():
        parser.error("Gradle cache not found. Set GRADLE_USER_HOME or --cache.")
    results = build(args.tsv, args.cache)
    for relative, text in results.items():
        output = args.root / relative
        if args.check:
            if not output.is_file() or output.read_bytes() != text.encode("utf-8"):
                parser.error(f"Outdated file: {relative}")
        else:
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_bytes(text.encode("utf-8"))
    manifest = json.loads(results[MANIFEST])
    records = manifest["artifacts"]
    gaps = sum(bool(item["gaps"]) for item in records)
    print(f"{len(records)} artifacts, {len(manifest['texts'])} distinct texts, {gaps} unresolved entries")
    return 1 if gaps else 0


if __name__ == "__main__":
    sys.exit(main())
