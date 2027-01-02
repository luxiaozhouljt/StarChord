"""Run with python -B tools/test_build_ops.py in the documentation build environment."""
import hashlib
from pathlib import Path
import re
import tempfile
import textwrap
import unittest
from zipfile import ZipFile

from bs4 import BeautifulSoup

import build_ops as ops


class HandbookTests(unittest.TestCase):
    def test_handbook_follows_the_two_most_recent_releases(self):
        self.assertEqual(
            ["releases/v4.11.0.md", "releases/v4.11.1.md"],
            ops.release_notes("35=4.10.1\n36=4.11.0\n37=4.11.1\n")
        )
        for history in ("", "35=../notes", "35=4.10.1\n36=4.11.0-beta", "35=4.10.1\n36="):
            with self.subTest(history=history), self.assertRaises(ValueError):
                ops.release_notes(history)

    def test_reinstall_kit_has_a_versioned_offline_entry_and_no_private_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / 'kit'
            ops.build(dest, wizard=True)
            with ZipFile(dest / 'StarChord-reinstall-kit.zip') as z:
                entry = z.read('StarChord-ops/Start.html')
                self.assertEqual(entry, (dest / 'Start.html').read_bytes())
                self.assertFalse(any(path.lower().endswith('.pdf') for path in z.namelist()))
                self.assertIn(hashlib.sha256(entry).hexdigest() + '  Start.html',
                              z.read('StarChord-ops/SHA256SUMS').decode())
            start = BeautifulSoup(entry.decode(), 'html.parser')
            release = ops.release_notes((ops.ROOT / 'releases/versions.properties').read_text('utf-8'))[-1]
            self.assertIn(Path(release).stem[1:], start.get_text())
            self.assertEqual(len(start.select('select option')), 6)
            self.assertEqual(len(start.select('.switch button')), 3)
            self.assertFalse(start.select('[src], form, [action]'))
            self.assertTrue(all(a['href'].split('#')[0] == 'StarChord-guide.html' for a in start.select('a[href]')))
            guide = BeautifulSoup((dest / 'StarChord-guide.html').read_text('utf-8'), 'html.parser')
            links = [a['href'].partition('#')[2] for a in start.select('a[href*="#"]')]
            routes = re.findall(r"^ *\['([a-z-]+)',", entry.decode(), re.M)
            self.assertGreaterEqual(len(routes), 14)
            for anchor in links + routes:
                self.assertIsNotNone(guide.find(id=anchor), anchor)

    def test_cannot_ship_a_filled_or_unapproved_checklist(self):
        with tempfile.TemporaryDirectory() as tmp:
            pdf = Path(tmp) / 'private.pdf'
            pdf.write_bytes(b'%PDF-1.4 private notes')
            out = Path(tmp) / 'kit'
            with self.assertRaises(ValueError):
                ops.build(out, checklist=pdf)
            self.assertFalse(out.exists())

    def test_package(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / 'first'
            other = Path(tmp) / 'second'
            ops.build(out)
            ops.build(other)
            with self.assertRaises(ValueError):
                ops.build(out)
            for f in out.iterdir():
                self.assertEqual(f.read_bytes(), (other / f.name).read_bytes())
            with ZipFile(out / 'StarChord-ops.zip') as archive:
                prefix = 'StarChord-ops/'
                names = set(archive.namelist())
                self.assertIn(prefix+'deploy/check-library.ps1', names)
                self.assertIn(prefix+'deploy/vps-uninstall-all.sh', names)
                self.assertIn(prefix+'deploy/Windows一键安装音乐库.bat', names)
                self.assertIn(prefix+'deploy/Windows一键卸载音乐库.bat', names)
                for guide in ("docs/LIBRARY_DEPLOY.md", "docs/SERVER_RELAY.md",
                              "docs/SELF_HOST_CUSTOMIZE.md", "docs/BACKUP_RESTORE.md"):
                    self.assertIn(guide, ops.PAGES)
                    self.assertIn(prefix + guide, names)
                for guide in ops.PAGES:
                    self.assertEqual(archive.read(prefix+guide), (ops.ROOT / guide).read_bytes())
                self.assertFalse(any('UPGRADE_FROM_' in x for x in names))
                hashes = prefix+'SHA256SUMS'
                for entry in archive.read(hashes).decode().splitlines():
                    sha, path = entry.split('  ')
                    name = prefix+path
                    self.assertEqual(sha, hashlib.sha256(archive.read(name)).hexdigest())
                    names.remove(name)
                self.assertEqual(names, {hashes})
            page = BeautifulSoup((out / 'StarChord-guide.html').read_text('utf8'), 'html.parser')
            ids = [e['id'] for e in page.select('[id]')]
            self.assertEqual(len(ids), len(set(ids)))
            for link in page.select('a[href]'):
                target = link['href']
                if target.startswith('#'):
                    self.assertIn(target[1:], ids)
                else:
                    self.assertTrue(target.startswith(('https://', 'http://')))
            for src in ops.PAGES:
                body = (ops.ROOT / src).read_text('utf8')
                self.assertNotIn('UPGRADE_FROM_', body)
                article = page.find('article', id=ops.page_id(src))
                expected = re.findall(r'^([ ]*)```[^\n]*\n(.*?)^\1```', body, re.S | re.M)
                snippets = [textwrap.dedent(code) if indent else code for indent, code in expected]
                self.assertEqual(snippets, [e.get_text() for e in article.select('pre code')], src)


if __name__ == '__main__':
    unittest.main()
