"""Real restart regression test. Requires an accepted EULA, Java 25 and a built Leavesclip."""
import argparse
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import threading

SERVER = Path(__file__).resolve().parents[1] / 'leaves-server'


def boot(work, java, attempt):
    log = work / f'boot-{attempt}.log'
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
    command = [java, '-Xms512M', '-Xmx2G', '-Dterminal.jline=false', '-Dterminal.ansi=false',
               '-jar', 'server.jar', '--nogui', '--host', '127.0.0.1', '--port', str(port)]
    if attempt == 2:
        # No automatic check on this boot. Exercise manual requests without a live release.
        command[1:1] = ['-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=1', '-Dstdout.encoding=UTF-8']
    with subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT) as proc:
        timer = threading.Timer(240, proc.kill)
        timer.start()
        try:
            with log.open('wb') as out:
                commands = iter([b'leaves update check\n', b'leaves update\n', b'stop\n'])
                for line in proc.stdout:
                    out.write(line)
                    if b'Done (' in line:
                        proc.stdin.write(b'leaves reload\n' + (next(commands) if attempt == 2 else b'stop\n'))
                        proc.stdin.flush()
                    elif attempt == 2 and '更新失败：'.encode() in line:
                        proc.stdin.write(next(commands))
                        proc.stdin.flush()
            assert proc.wait() == 0, log
        finally:
            timer.cancel()
            if proc.poll() is None:
                proc.kill()
    text = log.read_text(encoding='utf-8', errors='replace')
    assert 'Done (' in text and 'Stopping server' in text, log
    assert f'127.0.0.1:{port}' in text, log
    print(f'Boot {attempt}: Done and stopped on 127.0.0.1:{port}', flush=True)
    return text


def test_restart(base, java, jar):
    work = Path(tempfile.mkdtemp(prefix='leaves-smoke-', dir=base))
    print(work, flush=True)
    shutil.copyfile(jar, work / 'server.jar')
    cache = SERVER / '.gradle/caches/paperweight/taskCache/downloadServerJar.jar'
    if cache.exists():
        (work / 'cache').mkdir()
        shutil.copyfile(cache, work / 'cache/mojang_26.4.1.jar')
    (work / 'server.properties').write_text('server-ip=127.0.0.1\nview-distance=3\nsimulation-distance=3\n')
    (work / 'eula.txt').write_text('eula=true\n')
    config = work / 'leaves.yml'
    first = boot(work, java, 1)
    assert config.is_file(), 'Missing leaves.yml'
    assert first.count('Leaves config reload complete') == 1, 'Expected a single reload response'
    text = config.read_text(encoding='utf-8')
    section = re.search(r'(?m)^settings:\n  update:\n((?:    .*\n)+)', text)
    assert section, 'Missing settings.update'
    for setting in ('enabled: true', 'repository: niubikelashi/Leaves', 'allow-prerelease: true',
                    'check-on-startup: true', 'auto-download: false'):
        assert f'    {setting}\n' in section[1], setting
    config.write_text(text.replace('check-on-startup: true', 'check-on-startup: false'), encoding='utf-8')
    second = boot(work, java, 2)
    assert second.count('Leaves config reload complete') == 1, 'Expected a single reload response'
    assert '    check-on-startup: false' in config.read_text(encoding='utf-8')
    assert second.count('正在检查 niubikelashi/Leaves') == 2, 'Expected both update commands'
    assert second.count('更新失败：') == 2, 'Expected two offline responses'
    assert not (work / '.leaves-update' / 'pending.json').exists()
    print('PASS: preserved config, reload, offline update check and stage requests')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('--accept-eula', action='store_true', required=True)
    parser.add_argument('--java', default=os.environ.get('JAVA', 'java'))
    parser.add_argument('--jar', type=Path, default=SERVER / 'build/libs/leaves-leavesclip-26.4.1-R0.1-SNAPSHOT.jar')
    args = parser.parse_args()
    test_restart(args.base, args.java, args.jar)
