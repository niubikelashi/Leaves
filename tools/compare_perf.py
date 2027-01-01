"""Paired isolated server comparison, not a TPS benchmark. Requires accepted Minecraft EULA."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import tempfile

from smoke_features import BASE, CACHE, JAVA, install_probe, run_server


def measure(jar):
    work = Path(tempfile.mkdtemp(prefix='leaves-perf-', dir=BASE)).resolve()
    shutil.copyfile(jar, work / 'server.jar')
    print(work, hashlib.sha256((work / 'server.jar').read_bytes()).hexdigest(), flush=True)
    (work / 'cache').mkdir()
    shutil.copyfile(CACHE, work / 'cache/mojang_26.4.1.jar')
    (work / 'server.properties').write_text('server-ip=127.0.0.1\nview-distance=3\nsimulation-distance=3\n'
                                            'level-seed=2641001\ndifficulty=normal\ngenerate-structures=false\n')
    (work / 'eula.txt').write_text('eula=true\n')
    (work / 'plugins/bStats').mkdir(parents=True)
    (work / 'plugins/bStats/config.yml').write_text('enabled: false\n')
    java = [JAVA / 'java', '-Xms512M', '-Xmx2G', '-XX:+UseSerialGC', '-XX:ActiveProcessorCount=2',
            '-XX:TieredStopAtLevel=1', '-Dterminal.jline=false', '-Dterminal.ansi=false',
            '-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=1', '-Dstdout.encoding=UTF-8']
    subprocess.run([*java, '-Dpaperclip.patchonly=true', '-jar', 'server.jar'], cwd=work, check=True, timeout=120)
    install_probe(work, 'PerfProbe')
    run_server(work, java, '')
    text = (work / 'probe.log').read_text(encoding='utf-8', errors='replace')
    rows = re.findall(r'PROBE_SAMPLE (\w+) (\d+) (\d+) (-?\d+)', text)
    expected = [('terrain', '0')] + [(k, str(i)) for i in range(9) for k in ('query', 'equipment', 'collision')]
    if [(k, i) for k, i, _, _ in rows] != expected:
        raise ValueError('incomplete or duplicate measurements')
    times = {name: statistics.median(int(ns) for k, i, ns, _ in rows if k == name and (k == 'terrain' or int(i) >= 3)) / 1e6
             for name in ('terrain', 'query', 'equipment', 'collision')}
    print('RUN_MS', times, flush=True)
    return [digest for _, _, _, digest in rows], times


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('--accept-eula', action='store_true', required=True)
    args = parser.parse_args()
    results = {'baseline': [], 'candidate': []}
    reference = None
    for name in ('baseline', 'candidate', 'candidate', 'baseline'):
        digest, times = measure(getattr(args, name))
        if reference is not None and digest != reference:
            raise ValueError(f'{name}: workload results changed')
        reference = digest
        results[name].append(times)
    for phase in times:
        a, b = [statistics.median(r[phase] for r in runs) for runs in results.values()]
        print(f'{phase} baseline={a:.3f}ms candidate={b:.3f}ms delta={100*(b/a-1):+.1f}%')
    print('Matched all 28 workload digests across four launches; timings descriptive only.')
