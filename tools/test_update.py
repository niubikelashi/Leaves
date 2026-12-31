import hashlib
import io
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
REPO = 'niubikelashi/Leaves'
OLD, NEW = 'a' * 40, 'b' * 40
NAME = 'leaves-leavesclip-26.4.1-bbbbbbb.jar'
TAG = 'leaves-26.4.1-compat-bbbbbbb'


def jar(payload, version='26.4.1'):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w') as z:
        z.writestr('META-INF/versions.list', f'{OLD}\t{version}\t{version}/leaves-{version}.jar\n')
        z.writestr(f'META-INF/versions/{version}/server-{version}.jar.patch', payload)
    return buf.getvalue()


def digest(data):
    return hashlib.sha256(data).hexdigest()


class Updates(unittest.TestCase):
    def setUp(self):
        for name in ['update.py', 'update.sh', 'run.sh']:
            self.assertTrue((HERE / name).is_file(), f'Missing {name}')
        import update
        self.u = update
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.core = self.root / 'leaves-leavesclip-26.4.1-R0.1-SNAPSHOT.jar'
        self.state = self.root / '.leaves-update'
        self.state.mkdir()
        self.old, self.new = jar('previous'), jar('next')
        self.core.write_bytes(self.old)
        self.marker = self.state / 'pending.json'
        self.candidate = self.state / 'candidate.jar'
        self.meta = dict(repository=REPO, minecraft='26.4.1', current=OLD, target=NEW,
                         currentSha256=digest(self.old), sha256=digest(self.new))
        self.app = update.Updater(self.root, REPO, OLD)

    def java_stage(self, **kwargs):
        self.candidate.write_bytes(self.new)
        self.marker.write_text(json.dumps(dict(self.meta, **kwargs)), encoding='utf8')

    def test_mutation(self):
        for field, value in [('current', NEW), ('repository', 'other/Leaves'), ('minecraft', '26.3'),
                             ('currentSha256', '1' * 64), ('sha256', '2' * 64), ('target', 'bad')]:
            with self.subTest(field=field):
                self.java_stage(**{field: value})
                with self.assertRaises(ValueError):
                    self.app.execute('apply')
                self.assertEqual(self.core.read_bytes(), self.old)
        self.java_stage()
        self.candidate.write_bytes(b'changed')
        with self.assertRaises(ValueError):
            self.app.execute('apply')
        self.assertEqual(self.core.read_bytes(), self.old)
        self.java_stage()
        self.core.write_bytes(jar('external'))
        before = self.core.read_bytes()
        with self.assertRaises(ValueError):
            self.app.execute('apply')
        self.assertEqual(self.core.read_bytes(), before)

    def test_rollback(self):
        self.java_stage()
        with patch('socket.getaddrinfo', side_effect=AssertionError('must work offline')):
            self.app.execute('apply')
            self.assertEqual(self.core.read_bytes(), self.new)
            self.assertFalse(self.marker.exists())
            fresh = self.u.Updater(self.root, REPO, None)
            self.assertEqual(fresh.identity(), NEW)
            self.java_stage()
            fresh.execute('rollback')
            self.assertEqual(self.core.read_bytes(), self.old)
            self.assertFalse(self.marker.exists())
            self.assertEqual((self.state / 'blocked.txt').read_text().strip(), NEW)
            self.assertEqual(fresh.identity(), OLD)
            fresh.execute('apply')
            self.assertEqual(self.core.read_bytes(), self.old)

    def test_corrupt_deflate_still_launches_old_core(self):
        buf = io.BytesIO()
        index = 'META-INF/versions.list'
        with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as archive:
            archive.writestr(index, f'{NEW}\t26.4.1\t26.4.1/leaves-26.4.1.jar')
            archive.writestr('META-INF/versions/26.4.1/server-26.4.1.jar.patch', 'patch')
        corrupt = bytearray(buf.getvalue())
        corrupt[30 + len(index)] |= 6  # reserved DEFLATE block type in the first entry
        for sha, reason in [('0' * 64, '摘要'), (digest(corrupt), '压缩')]:
            with self.subTest(reason=reason):
                self.java_stage(sha256=sha)
                self.candidate.write_bytes(corrupt)
                errors = io.StringIO()
                with patch('sys.stderr', errors), patch('os.execv', side_effect=SystemExit), self.assertRaises(SystemExit):
                    self.app.execute('run')
                self.assertIn(reason, errors.getvalue())
                self.assertFalse(self.marker.exists())
                self.assertEqual(self.core.read_bytes(), self.old)

    def test_bad_pending_is_quarantined_on_start(self):
        self.java_stage(repository='wrong/repo')
        with patch('os.execv', side_effect=SystemExit), self.assertRaises(SystemExit):
            self.app.execute('run')
        self.assertFalse(self.marker.exists())
        self.assertEqual(self.core.read_bytes(), self.old)

    def test_latest_bootstrap_then_java_update(self):
        with patch.object(self.u, 'select', return_value=None):
            self.app.execute('stage')
        self.assertFalse(self.marker.exists())
        self.java_stage()
        with patch('os.execv', side_effect=SystemExit), self.assertRaises(SystemExit):
            self.u.Updater(self.root, REPO, None).execute('run')
        self.assertEqual(self.core.read_bytes(), self.new)

    def test_installed_but_cleanup_failed(self):
        self.java_stage()
        stale = self.state / ('backup-' + '0' * 64 + '.jar')
        stale.write_bytes(b'old')
        original = Path.unlink

        def deny(path, *args, **kwargs):
            if path in (self.marker, stale):
                raise OSError('read only')
            return original(path, *args, **kwargs)

        errors = io.StringIO()
        with patch.object(Path, 'unlink', deny), patch('sys.stderr', errors), \
                patch('os.execv', side_effect=SystemExit), self.assertRaises(SystemExit):
            self.app.execute('run')
        self.assertEqual(self.core.read_bytes(), self.new)
        self.assertNotIn('无法应用暂存', errors.getvalue())
        for text in ('已安装 bbbbbbb', stale.name, self.marker.name):
            self.assertIn(text, errors.getvalue())

    def test_unknown_bootstrap(self):
        self.java_stage()
        with self.assertRaises(ValueError):
            self.u.Updater(self.root, REPO, None).execute('apply')
        self.assertEqual(self.core.read_bytes(), self.old)

    def test_failed_replace(self):
        self.java_stage()
        original = self.u.os.replace

        def fail_once(src, dest):
            if dest == self.core:
                raise OSError('disk error')
            original(src, dest)

        with patch('os.replace', side_effect=fail_once), self.assertRaises(OSError):
            self.app.execute('apply')
        self.assertEqual(self.core.read_bytes(), self.old)
        self.app.execute('apply')
        self.assertEqual(self.core.read_bytes(), self.new)

    def test_second_failure_preserves_rollback(self):
        self.java_stage()
        self.app.execute('apply')
        fresh = self.u.Updater(self.root, REPO, None)
        third = jar('third')
        self.java_stage(current=NEW, target='c' * 40, currentSha256=digest(self.new), sha256=digest(third))
        self.candidate.write_bytes(third)
        original = self.u.os.replace

        def fail(src, dest):
            if dest == self.core:
                raise OSError('disk error')
            original(src, dest)

        with patch('os.replace', side_effect=fail), self.assertRaises(OSError):
            fresh.execute('apply')
        fresh.execute('rollback')
        self.assertEqual(self.core.read_bytes(), self.old)

    def test_stage(self):
        release = dict(tag_name=TAG, draft=False, prerelease=True, published_at='2026-12-31T12:00:00Z',
                       assets=[{'name': NAME}, {'name': 'SHA256SUMS.txt'}])
        entries = [dict(release, draft=True), dict(release, tag_name='leaves-26.3-compat-bbbbbbb'), release]
        api = 'https://api.github.com/repos/' + REPO
        base = 'https://github.com/' + REPO + '/releases/download/' + TAG + '/'
        compare = api + '/compare/' + OLD + '...' + NEW + '?per_page=1'
        urls = {api + '/releases?per_page=30&page=1': json.dumps(entries).encode(),
                api + '/commits/tags/' + TAG: json.dumps({'sha': NEW}).encode(),
                compare: b'{"status":"ahead"}', base + NAME: self.new}
        sums = f'{digest(self.new)}  {NAME}\n'.encode()
        with patch.object(self.u, 'fetch', side_effect=lambda url, limit: urls[url]):
            self.app.execute('check')
            self.assertFalse(self.marker.exists())
            for bad in (sums + sums, b'', b'0' * 64 + b'  ' + NAME.encode()):
                urls[base + 'SHA256SUMS.txt'] = bad
                with self.assertRaises(ValueError):
                    self.app.execute('stage')
                self.assertFalse(self.marker.exists())
            urls[base + 'SHA256SUMS.txt'] = sums
            self.app.execute('stage')
            self.assertEqual(json.loads(self.marker.read_bytes()), self.meta)
            self.assertEqual(self.core.read_bytes(), self.old)
            urls[compare] = b'{"status":"diverged"}'
            with self.assertRaises(ValueError):
                self.app.execute('stage')
            self.assertEqual(self.candidate.read_bytes(), self.new)
        self.u.Updater(self.root, REPO, None).execute('apply')
        self.assertEqual(self.core.read_bytes(), self.new)

    @unittest.skipUnless(sys.platform.startswith('linux'), 'requires Linux POSIX locks')
    def test_lock(self):
        import fcntl
        self.java_stage()
        for name in ['update.py', 'update.sh', 'run.sh']:
            shutil.copy2(HERE / name, self.root / name)
        for filename, acquire in [('stage.lock', fcntl.lockf), ('run.lock', fcntl.flock)]:
            with (self.state / filename).open('a+b') as lock:
                acquire(lock, fcntl.LOCK_EX)
                result = subprocess.run(['bash', 'update.sh', 'apply', '--current', OLD], cwd=self.root, timeout=5)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.core.read_bytes(), self.old)
        subprocess.run(['bash', 'update.sh', 'apply', '--current', OLD], cwd=self.root, check=True)
        self.assertEqual(self.core.read_bytes(), self.new)
        subprocess.run(['bash', 'update.sh', 'rollback'], cwd=self.root, check=True)
        self.assertEqual(self.core.read_bytes(), self.old)
