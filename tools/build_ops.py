"""Build the offline handbook and a reproducible operations ZIP. Python 3.10+, mistune 3, beautifulsoup4."""
import argparse
import hashlib
from html import escape
from pathlib import Path
import posixpath
import re
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from bs4 import BeautifulSoup
import mistune

ROOT = Path(__file__).resolve().parents[1]
PAGES = {
    "README.md": "使用指南",
    "docs/LIBRARY_DEPLOY.md": "音乐库部署与卸载",
    "docs/SERVER_RELAY.md": "服务器转发与公网访问",
    "docs/VPS_UNINSTALL.md": "云服务器完整卸载",
    "docs/SELF_HOST_CUSTOMIZE.md": "二次改造与自建门户",
    "docs/BACKUP_RESTORE.md": "备份与恢复",
    "docs/APP_SETUP.md": "客户端使用",
    "docs/PRIVACY.md": "数据与权限",
    "docs/RELEASE.md": "发行手册",
}
FILES = [
    "releases/versions.properties", "tools/requirements-handbook.txt",
    "LICENSE", "docs/THIRD_PARTY.json", "app/src/main/assets/third_party/NOTICE.txt",
    ".github/workflows/build-android.yml", ".github/workflows/verify-android-signing.yml",
    "deploy/docker-compose.yml", "deploy/fix-mp3-tags.py", "deploy/publish_update.py",
    "deploy/vps-https-feedback-setup.sh", "deploy/vps-oneclick.sh", "deploy/vps-uninstall-all.sh",
    "deploy/Windows一键安装音乐库.bat", "deploy/Windows一键卸载音乐库.bat",
    "deploy/windows-easy-install.ps1", "deploy/windows-easy-uninstall.ps1",
    "deploy/check-library.ps1",
    "deploy/feedback-server/feedback_server.py", "deploy/feedback-server/feedback_snapshot.py",
    "deploy/feedback-server/configure_account_mail.py",
]


def digest(content):
    return hashlib.sha256(content).hexdigest()


def slug(text):
    return re.sub(r'[^\w -]', '', text.lower()).replace(' ', '-')


def page_id(path):
    return Path(path).stem.lower().replace('_', '-')


def handbook(files):
    render = mistune.create_markdown(escape=False, plugins=['table'])
    parts, nav, targets, links = [], [], set(), []
    for path, title in PAGES.items():
        prefix = page_id(path)
        nav.append(f'<a href="#{prefix}">{title}</a>')
        page = BeautifulSoup(render(files[path].decode('utf-8')), 'html.parser')
        ids = set()
        for tag in page.select('[id], h1, h2, h3, h4, h5, h6'):
            key = tag.get('id') or slug(tag.get_text())
            if not key:
                raise ValueError(f'Empty heading in {path}')
            if key in ids:
                n = 1
                while f'{key}-{n}' in ids:
                    n += 1
                key += f'-{n}'
            ids.add(key)
            tag['id'] = prefix + '--' + key
            targets.add(tag['id'])
        targets.add(prefix)
        for a in page.select('a[href]'):
            ref = urlsplit(a['href'])
            if ref.scheme in ('https', 'http'):
                a['target'], a['rel'] = '_blank', 'noopener noreferrer'
                continue
            if ref.scheme or ref.netloc:
                raise ValueError(a['href'])
            name = posixpath.normpath(posixpath.join(posixpath.dirname(path), unquote(ref.path))) if ref.path else path
            if name not in files:
                raise ValueError(f'{path}: missing file {name}')
            if name not in PAGES:
                # The same handbook can be read outside the ZIP.
                note = page.new_tag('code')
                note.string = f'{a.get_text()}（解压后打开 {name}）'
                a.replace_with(note)
                continue
            dest = page_id(name)
            if ref.fragment:
                dest += '--' + unquote(ref.fragment)
            links.append((path, dest))
            a['href'] = '#' + dest
        for table in page.select('table'):
            table.wrap(page.new_tag('div', attrs={'class':'table'}))
            labels = [th.get_text(strip=True) for th in table.select('thead th')]
            for row in table.select('tbody tr'):
                for cell, label in zip(row.select('td'), labels):
                    cell['data-label'] = label
        parts.append(f'<article id="{prefix}">{page}<a href="#top">返回目录 ↑</a></article>')
    missing = [(path, key) for path, key in links if key not in targets]
    if missing:
        raise ValueError(f'Broken anchors: {missing}')
    template = Path(__file__).with_name('handbook.html').read_text('utf-8')
    return template.replace('<!--NAV-->', ''.join(nav)).replace('<!--PAGES-->', '\n'.join(parts)).encode('utf-8')


def release_notes(history):
    versions = [line.partition("=")[2] for line in history.splitlines()[-2:]]
    if not versions or not all(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", v) for v in versions):
        raise ValueError("Missing or malformed release name")
    return [f"releases/v{v}.md" for v in versions]


# Only the reviewed blank form can leave the workspace. Filled-in copies may contain local notes.
BLANK_CHECKLISTS = {"4.11.3": "7d81c7fe037638a148edd4757c9f3be20209a8a303bbb1e9484741566a481e5e"}


def wizard_pages(version, checklist):
    pages = {}
    link = '<a href="StarChord-guide.html#backup-restore">备份与恢复</a>'
    if checklist is not None:
        if checklist.is_symlink() or not checklist.is_file() or checklist.stat().st_size > 2_000_000:
            raise ValueError("Expected the approved blank checklist")
        data = checklist.read_bytes()
        if digest(data) != BLANK_CHECKLISTS.get(version):
            raise ValueError(f"Use the approved blank checklist for {version}, or --wizard without a PDF")
        pages['StarChord-reinstall.pdf'] = data
        link = '<a href="StarChord-reinstall.pdf">勾选清单 PDF</a>'
    template = Path(__file__).with_name('reinstall.html').read_text('utf-8')
    pages['Start.html'] = template.replace('<!--VERSION-->', version).replace('<!--CHECKLIST-->', link).encode()
    return pages


def build(dest, *, wizard=False, checklist=None):
    notes = release_notes((ROOT / "releases/versions.properties").read_text("utf-8"))
    files = {}
    for path in [*PAGES, *FILES, *notes]:
        if (ROOT/path).is_symlink():
            raise ValueError(f'Unexpected symlink: {path}')
        files[path] = (ROOT / path).read_bytes()
        if path.endswith(('.sh', '.py')) and b'\r' in files[path]:
            raise ValueError(f'Expected LF: {path}')
    for key, name in [('PORTAL', 'feedback-server/feedback_server.py'), ('HELPERS', 'vps-oneclick.sh')]:
        expected = digest(files['deploy/'+name])
        if f'{key}_SHA256="{expected}"'.encode() not in files['deploy/vps-https-feedback-setup.sh']:
            raise ValueError(f'Installer pin mismatch for {name}')
    guide = 'StarChord-guide.html'
    files[guide] = handbook(files)
    extra = wizard_pages(Path(notes[-1]).stem[1:], checklist) if wizard or checklist is not None else {}
    files.update(extra)
    files['SHA256SUMS'] = ''.join(f'{digest(data)}  {name}\n' for name, data in sorted(files.items())).encode()
    dest.mkdir(parents=True, exist_ok=True)
    if any(dest.iterdir()):
        raise ValueError('Select an empty directory.')
    archive = dest / ('StarChord-reinstall-kit.zip' if extra else 'StarChord-ops.zip')
    with ZipFile(archive, 'x') as out:
        for name, data in sorted(files.items()):
            info = ZipInfo('StarChord-ops/'+name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            out.writestr(info, data, compress_type=ZIP_DEFLATED)
    with ZipFile(archive) as check:
        if check.testzip() or len(check.namelist()) != len(files):
            raise ValueError('ZIP verification failed')
        for name, data in files.items():
            if check.read('StarChord-ops/'+name) != data:
                raise ValueError(name)
    for name in [guide, *extra]:
        (dest / name).write_bytes(files[name])
    for p in [archive, dest / guide, *(dest / name for name in extra)]:
        sha = digest(p.read_bytes())
        (dest / (p.name+'.sha256')).write_bytes(f'{sha}  {p.name}\n'.encode('ascii'))
        print(p.name, sha)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--wizard', action='store_true', help='Include the offline Start.html setup wizard')
    parser.add_argument('--checklist', type=Path, help='Include the wizard and a verified blank checklist PDF')
    args = parser.parse_args()
    build(args.output, wizard=args.wizard, checklist=args.checklist)
