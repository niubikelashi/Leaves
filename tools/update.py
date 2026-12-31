"""Offline Leavesclip installer and standalone GitHub updater (Python 3.9+)."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
from contextlib import contextmanager, ExitStack
from urllib.parse import urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, Request
import zipfile
import zlib

REPO = 'niubikelashi/Leaves'
MC = '26.4.1'
CORE = f'leaves-leavesclip-{MC}-R0.1-SNAPSHOT.jar'
MAX_JAR = 256 << 20
BOOTSTRAP = {'51c5586fef3f31d4f1e9bb26e939fa0c7173fc7c7ca0f099ded19147cc61ad3a':
             '8253dbd55582002b0223952644b9d070adee35d8'}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def validate_url(url):
    parsed = urlsplit(url)
    host = parsed.hostname or ''
    require(parsed.scheme == 'https' and parsed.port in (None, 443) and not parsed.username and
            (host in ('github.com', 'api.github.com') or host.endswith('.githubusercontent.com')),
            '下载地址不受支持')


class GitHubRedirect(HTTPRedirectHandler):
    max_redirections = 4

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        validate_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(url, limit):
    validate_url(url)
    request = Request(url, headers={'User-Agent': 'Leaves-Updater/' + MC})
    with build_opener(GitHubRedirect).open(request, timeout=20) as response:
        length = int(response.headers.get('Content-Length', '-1'))
        require(response.status == 200 and length <= limit, '响应错误或超过大小限制')
        data = bytearray()
        while True:
            chunk = response.read(1 << 18)
            if not chunk:
                break
            data.extend(chunk)
            require(len(data) <= limit, '超过大小限制')
            if limit == MAX_JAR and len(data) % (4 << 20) == 0:
                print('已下载', len(data) >> 20, 'MiB', flush=True)
        require(length == -1 or length == len(data), '下载不完整')
        return data


def select(repo, current):
    def query(path):
        return json.loads(fetch('https://api.github.com/repos/' + repo + path, 4 << 20))

    latest = None
    for page in range(1, 11):
        releases = query(f'/releases?per_page=30&page={page}')
        for item in releases:
            if item['draft'] or not re.fullmatch(r'leaves-26\.4\.1-compat-[a-f0-9]{7,40}', item['tag_name']):
                continue
            require(not latest or latest['published_at'] != item['published_at'], '发布时间有歧义')
            if not latest or item['published_at'] > latest['published_at']:
                latest = item
        if len(releases) < 30:
            break
    else:
        raise ValueError('发布页数过多')
    if not latest:
        return None
    tag = latest['tag_name']
    suffix = tag.split('-')[-1]
    target = query('/commits/tags/' + tag)['sha']
    require(re.fullmatch('[a-f0-9]{40}', target) and target.startswith(suffix), '标签与提交不匹配')
    if target == current:
        return None
    status = query(f'/compare/{current}...{target}?per_page=1')['status']
    if status == 'behind':
        return None
    require(status == 'ahead', '目标不是当前提交的后继')
    name = f'leaves-leavesclip-{MC}-{suffix}.jar'
    names = [a['name'] for a in latest['assets']]
    require(names.count(name) == names.count('SHA256SUMS.txt') == 1, '发布附件缺失或重复')
    return target, f'https://github.com/{repo}/releases/download/{tag}/', name


@contextmanager
def locked(path):
    with path.open('a+b') as stream:
        if os.name == 'nt':
            import msvcrt
            stream.seek(0)
            msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            lock = fcntl.flock if path.name == 'run.lock' else fcntl.lockf
            lock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield stream


@contextmanager
def temporary(directory):
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as tmp:
        path = Path(tmp.name)
    try:
        yield path
    finally:
        path.unlink(missing_ok=True)


def save(path, data):
    with temporary(path.parent) as tmp:
        tmp.write_bytes(data)
        os.replace(tmp, path)


def read_meta(path):
    require(not path.is_symlink() and path.stat().st_size <= 4096, '更新记录异常')
    return json.loads(path.read_bytes())


def verify(path, expected=None):
    require(not path.is_symlink() and path.is_file() and path.stat().st_size <= MAX_JAR, '核心文件异常')
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(65536), b''):
            digest.update(chunk)
    if expected is not None:
        require(digest.hexdigest() == expected, '核心摘要错误')
    try:
        with zipfile.ZipFile(path) as jar:
            entry = jar.getinfo('META-INF/versions.list')
            require(entry.file_size <= 1024, '版本记录过大')
            require(entry.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED), '版本索引压缩格式不支持')
            with jar.open(entry) as stream:
                fields = stream.read(1025).decode().strip().split('\t')
            require(fields[1:] == [MC, f'{MC}/leaves-{MC}.jar'], '核心版本不符')
            jar.getinfo(f'META-INF/versions/{MC}/server-{MC}.jar.patch')
    except (zlib.error, zipfile.BadZipFile, EOFError, RuntimeError, KeyError) as exc:
        raise ValueError('核心压缩数据损坏或格式不支持') from exc
    return digest.hexdigest()


class Updater:
    def __init__(self, root, repository, current):
        require(re.fullmatch(r'[\w-]+/[\w-][\w.-]*', repository, re.ASCII), '仓库应为 owner/name')
        if current:
            require(re.fullmatch('[a-f0-9]{40}', current), '--current 需要完整提交号')
        self.repo, self.current = repository, current
        self.core = root / CORE
        self.state = root / '.leaves-update'
        require(not self.state.is_symlink(), '更新目录不能是软链接')
        self.state.mkdir(mode=0o700, exist_ok=True)
        self.marker = self.state / 'pending.json'
        self.candidate = self.state / 'candidate.jar'
        self.history = self.state / 'installed.json'

    def identity(self):
        sha = verify(self.core)
        revision = BOOTSTRAP.get(sha)
        if self.history.exists():
            record = read_meta(self.history)
            revision = record.get(sha, revision)
        require(not revision or not self.current or revision == self.current, '指定版本与已知核心不符')
        revision = revision or self.current
        require(revision and re.fullmatch('[a-f0-9]{40}', revision), '未知核心，请核对摘要后指定 --current 完整提交号')
        return revision

    def stage(self, check):
        revision = self.identity()
        current_hash = verify(self.core)
        if self.current and not check:
            known = read_meta(self.history) if self.history.exists() else {}
            known[current_hash] = revision
            save(self.history, json.dumps(known).encode())
        release = select(self.repo, revision)
        if not release:
            print('未找到可用更新')
            return
        target, base, name = release
        print(f'{MC}：{revision[:7]} → {target[:7]}')
        if check:
            return
        sums = fetch(base + 'SHA256SUMS.txt', 65536).decode().splitlines()
        pattern = re.compile(r'([0-9a-fA-F]{64})[ \t]+\*?' + re.escape(name))
        digests = [m[1].lower() for line in sums if (m := pattern.fullmatch(line))]
        require(len(digests) == 1, '摘要缺失或重复')
        with temporary(self.state) as tmp:
            tmp.write_bytes(fetch(base + name, MAX_JAR))
            verify(tmp, digests[0])
            meta = dict(repository=self.repo, minecraft=MC, current=revision, target=target,
                        currentSha256=current_hash, sha256=digests[0])
            os.replace(tmp, self.candidate)
            save(self.marker, json.dumps(meta).encode())
        print('已校验并暂存，正常重启后生效')

    def apply(self):
        if not self.marker.exists():
            return
        meta = read_meta(self.marker)
        require(meta['repository'] == self.repo and meta['minecraft'] == MC, '来源或版本不符')
        current, target = meta['current'], meta['target']
        require(current == self.identity() and current != target and re.fullmatch('[0-9a-f]{40}', target),
                '本地版本或目标提交错误')
        require(isinstance(meta['sha256'], str) and isinstance(meta['currentSha256'], str), '摘要格式错误')
        before = verify(self.core, meta['currentSha256'])
        after = verify(self.candidate, meta['sha256'])
        require(before != after, '目标核心与当前核心相同')
        backup = self.state / ('backup-' + before + '.jar')
        with temporary(self.state) as tmp:
            shutil.copyfile(self.core, tmp)
            require(verify(tmp) == before, '备份校验失败')
            os.replace(tmp, backup)
        # Map both digests before the swap so a failed/interrupted rename still resolves the old core.
        known = read_meta(self.history) if self.history.exists() else {}
        history = {before: current, after: target, 'previous': before,
                   'installed': after, 'repository': self.repo}
        if known.get('installed') == before:
            prior = known['previous']
            history['prior'] = prior
            history[prior] = known[prior]
            history['priorRepository'] = known['repository']
        elif known.get('previous') == before and 'prior' in known:
            prior = known['prior']
            history['prior'] = prior
            history[prior] = known[prior]
            history['priorRepository'] = known['priorRepository']
        save(self.history, json.dumps(history).encode())
        os.replace(self.candidate, self.core)
        print('已切换至', target[:7], flush=True)
        stale = [self.marker]
        try:
            stale.extend(old for old in self.state.glob('backup-*.jar')
                         if old != backup and re.fullmatch(r'backup-[a-f0-9]{64}\.jar', old.name))
        except OSError as exc:
            print(f'已安装 {target[:7]}，未能列出旧备份：{exc}', file=sys.stderr)
        for old in stale:
            try:
                old.unlink(missing_ok=True)
            except OSError as exc:
                print(f'已安装 {target[:7]}，未能清理 {old.name}：{exc}', file=sys.stderr)

    def rollback(self):
        record = read_meta(self.history)
        before, after = record['previous'], record['installed']
        repo = record['repository']
        actual = verify(self.core)
        if actual == before and 'prior' in record:
            before, after, repo = record['prior'], actual, record['priorRepository']
        require(repo == self.repo and actual == after and
                re.fullmatch('[a-f0-9]{64}', before), '当前核心不对应备份')
        target = self.identity()
        backup = self.state / ('backup-' + before + '.jar')
        require(verify(backup) == before, '备份摘要错误')
        save(self.state / 'blocked.txt', (target + '\n').encode())
        self.marker.unlink(missing_ok=True)
        self.candidate.unlink(missing_ok=True)
        os.replace(backup, self.core)
        print('已恢复', record[before][:7], '并屏蔽自动下载', target[:7])

    def execute(self, action):
        with ExitStack() as stack:
            if action in ('apply', 'rollback', 'run'):
                run_lock = stack.enter_context(locked(self.state / 'run.lock'))
            with locked(self.state / 'stage.lock'):
                if action in ('check', 'stage'):
                    self.stage(action == 'check')
                elif action == 'rollback':
                    self.rollback()
                elif action == 'apply':
                    self.apply()
                elif action == 'run':
                    try:
                        self.apply()
                    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as exc:
                        print('无法应用暂存，保留现有核心：', exc, file=sys.stderr)
                        if self.marker.is_file():
                            try:
                                os.replace(self.marker, self.state / 'rejected.json')
                            except OSError as error:
                                print('无法隔离无效标记：', error, file=sys.stderr)
                    verify(self.core)
            if action == 'run':
                os.set_inheritable(run_lock.fileno(), True)
                java = '/mc/jdk/jdk-25.0.5.0.3/bin/java'
                os.execv(java, [java, '-Xms4G', '-Xmx6G', '-jar', str(self.core), '--nogui'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('action', nargs='?', default='stage', choices=['check', 'stage', 'apply', 'rollback', 'run'])
    parser.add_argument('--repository', default=REPO)
    parser.add_argument('--current')
    args = parser.parse_args()
    try:
        Updater(Path.cwd(), args.repository, args.current).execute(args.action)
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as error:
        sys.exit(f'操作失败（请检查文件、网络或是否有其他进程持锁）：{error}')
