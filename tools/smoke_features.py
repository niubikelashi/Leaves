"""Real isolated server fixtures. Run only after accepting the Minecraft EULA."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import threading
import zipfile

from smoke_leaves import SERVER

BASE = Path(os.environ.get('LEAVES_TEST_ROOT', r'E:\mc\sdai'))
JAVA = Path(os.environ.get('LEAVES_TEST_JDK', r'E:\mc\tools\jdk25\jdk-25.0.5.1+2')) / 'bin'
CACHE = SERVER / '.gradle/caches/paperweight/taskCache/downloadServerJar.jar'


def install_probe(work: Path, name: str) -> None:
    classes = work / 'classes'
    classes.mkdir()
    jars = [*work.glob('versions/**/*.jar'), *work.glob('libraries/**/*.jar')]
    assert jars, 'Paperclip dependencies missing'
    args = work / 'javac.args'
    args.write_text('-proc:none\n-cp\n"' + os.pathsep.join(p.relative_to(work).as_posix() for p in jars) + '"\n', encoding='utf-8')
    subprocess.run([JAVA / 'javac', '@javac.args', '-d', classes, Path(__file__).with_name(name + '.java')], cwd=work, check=True)
    plugins = work / 'plugins'
    plugins.mkdir(exist_ok=True)
    with zipfile.ZipFile(plugins / (name + '.jar'), 'w') as plugin:
        plugin.writestr('plugin.yml', f'name: {name}\nmain: {name}\nversion: 1.0\napi-version: \'1.21\'\ncommands:\n  probe: {{}}\n')
        plugin.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\r\npaperweight-mappings-namespace: mojang\r\n\r\n')
        for path in classes.rglob('*.class'):
            plugin.write(path, path.relative_to(classes).as_posix())


def run_case(jar: Path, case: str) -> None:
    if case not in ('wire', 'bot', 'bottab', 'botdamage', 'botactions', 'resident', 'lifecycle', 'storage', 'region', 'archive', 'gameplay', 'events', 'protocol', 'modhooks', 'replay', 'renewables', 'interactions', 'hopper', 'motion', 'portal', 'redstone', 'mobility', 'compatibility', 'stability', 'rules'):
        raise ValueError(case)
    work = Path(tempfile.mkdtemp(prefix='leaves-' + case + '-', dir=BASE)).resolve()
    print(work, hashlib.sha256(jar.read_bytes()).hexdigest(), flush=True)
    shutil.copyfile(jar, work / 'server.jar')
    (work / 'cache').mkdir()
    shutil.copyfile(CACHE, work / 'cache/mojang_26.4.1.jar')
    (work / 'server.properties').write_text('server-ip=127.0.0.1\nview-distance=3\nsimulation-distance=3\nlevel-type=minecraft:flat\n')
    (work / 'eula.txt').write_text('eula=true\n')
    java = [JAVA / 'java', '-Xms512M', '-Xmx2G', '-Dterminal.jline=false', '-Dterminal.ansi=false',
            '-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=1', '-Dstdout.encoding=UTF-8']
    subprocess.run([*java, '-Dpaperclip.patchonly=true', '-jar', 'server.jar'], cwd=work, check=True, timeout=120)
    install_probe(work, {'region': 'RegionProbe', 'stability': 'StabilityProbe', 'botactions': 'BotActionsProbe', 'botdamage': 'BotDamageProbe', 'bottab': 'BotTabProbe', 'compatibility': 'CompatibilityProbe', 'mobility': 'MobilityProbe', 'rules': 'RulesProbe', 'redstone': 'RedstoneProbe', 'portal': 'PortalProbe', 'motion': 'MotionProbe', 'hopper': 'HopperProbe', 'interactions': 'InteractionsProbe', 'renewables': 'RenewablesProbe', 'replay': 'ReplayProbe', 'modhooks': 'ModHooksProbe', 'protocol': 'ProtocolProbe', 'events': 'EventProbe', 'gameplay': 'GameplayProbe', 'wire': 'WireProbe', 'lifecycle': 'BotLifecycleProbe', 'storage': 'BotStorageProbe'}.get(case, 'BotProbe'))
    if case == 'compatibility':
        cache = work / 'cache/leaves/26.4.1/lang'
        cache.mkdir(parents=True)
        for mode, lang, data in [('local', 'zh_cn', b'{"probe.test":"local"}'), ('bad', 'de_de', b'{'), ('missing', 'zz_zz', None), ('default', 'en_us', None)]:
            target = cache / (lang + '.json')
            if data is not None:
                target.write_bytes(data)
            (work / 'leaves.yml').write_text(f'settings:\n  misc:\n    server-lang: {lang}\n    bstats-privacy-mode: {str(mode == "local").lower()}\n')
            run_server(work, java, mode)
            metrics = work / 'plugins/bStats/config.yml'
            assert metrics.exists() == (mode != 'local'), (mode, metrics)
            print('PROBE_OK metrics config', mode, metrics.exists())
            assert target.read_bytes() == data if data is not None else not target.exists()
    elif case == 'rules':
        (work / 'config').mkdir(exist_ok=True)
        for mode in ('false', 'true'):
            (work / 'leaves.yml').write_text(f'settings:\n  modify:\n    mc-technical-survival-mode: {mode}\n')
            (work / 'config/paper-global.yml').write_text(
                '_version: 32\nunsupported-settings:\n  allow-piston-duplication: false\n'
                '  skip-tripwire-hook-placement-validation: false\npacket-limiter:\n  all-packets:\n    action: KICK\n    interval: 7.0\n    max-packet-rate: 432.0\n')
            run_server(work, java, mode)
    elif case == 'wire':
        (work / 'leaves.yml').write_text('settings:\n  modify:\n    mc-technical-survival-mode: false\n')
        run_server(work, java, '')
    elif case == 'region':
        run_server(work, java, 'write')
        world = work / 'world'
        region = world / 'dimensions/minecraft/overworld/region'
        for x in (-1, 0):
            for z in (-1, 0):
                assert (region / f'r.{x}.{z}.mca').stat().st_size > 8192
        # Keep the original intact; restart against an independent copy.
        shutil.copytree(world, work / 'readback')
        with (work / 'server.properties').open('a') as properties:
            properties.write('\nlevel-name=readback\n')
        run_server(work, java, 'read')
        assert 'Preparing level "readback"' in (work / 'proberead.log').read_text(encoding='utf-8')
        # Never let an Anvil-only runtime silently create a competing region.
        failures = []
        for mode in ('linear-config', 'linear-file'):
            candidate = work / mode
            shutil.copytree(world, candidate)
            with (work / 'server.properties').open('a') as properties:
                properties.write(f'\nlevel-name={mode}\n')
            fmt = 'LINEAR' if mode == 'linear-config' else 'ANVIL'
            (work / 'leaves.yml').write_text(f'settings:\n  region:\n    format: {fmt}\n')
            config_before = (work / 'leaves.yml').read_bytes()
            folder = candidate / region.relative_to(world)
            marker = folder / 'r.-1.0.linear'
            if mode == 'linear-file':
                (folder / 'r.-1.0.mca').rename(marker)
            before = {f.name: hashlib.sha256(f.read_bytes()).digest() for f in folder.iterdir() if f.is_file()}
            log = work / (mode + '.log')
            with log.open('wb') as out:
                subprocess.run([*java, '-jar', 'server.jar', '--nogui', '--port', '0'], cwd=work,
                               input=b'stop\n', stdout=out, stderr=subprocess.STDOUT, timeout=150)
            text = log.read_text(encoding='utf-8', errors='replace')
            after = {f.name: hashlib.sha256(f.read_bytes()).digest() for f in folder.iterdir() if f.is_file()}
            if mode == 'linear-config':
                refused = ('Unsupported Linear region format in settings.region.format' in text
                           and (work / 'leaves.yml').read_bytes() == config_before)
            else:
                refused = any('Unsupported Linear region file:' in line and marker.name in line for line in text.splitlines())
            if not refused or 'Preparing level' in text or 'Done (' in text or before != after:
                failures.append(mode)
            print(mode, 'started=', 'Done (' in text, 'unchanged=', before == after, flush=True)
        assert not failures, failures
    elif case == 'archive':
        (work / 'leaves.yml').write_text('settings:\n  modify:\n    fakeplayer:\n      manual-save-and-load: true\n      resident-fakeplayer: true\n')
        run_server(work, java, 'archive')
    elif case == 'storage':
        for phase in ('save', 'paused', 'resume'):
            (work / 'leaves.yml').write_text('settings:\n  modify:\n    fakeplayer:\n      prefix: Z\n      suffix: X\n      manual-save-and-load: true\n      resident-fakeplayer: ' + str(phase != 'paused').lower() + '\n')
            run_server(work, java, phase)
            for folder, pattern in [('data', '*.dat'), ('stats', '*.json'), ('advancements', '*.json')]:
                assert all(f.name == 'ZKeepX.json' and folder == 'stats' for f in (work / 'world/players' / folder).glob(pattern))
    elif case == 'resident':
        for phase, enabled, resident in [('save', True, True), ('disabled', False, True), ('resume', True, True), ('empty', True, False), ('empty', True, True)]:
            config = work / 'leaves.yml'
            config.write_text(f'settings:\n  modify:\n    fakeplayer:\n      enable: {str(enabled).lower()}\n      resident-fakeplayer: {str(resident).lower()}\n      limit: 1\n')
            run_server(work, java, phase + str(int(resident)))
            assert ('      enable: ' + str(enabled).lower()) in config.read_text(encoding='utf-8')
            assert not list((work / 'world/players/data').glob('*.dat'))
    elif case == 'replay':
        import json
        import zlib
        run_server(work, java, '')
        for name in ('Camera02', 'Camera03'):
            with zipfile.ZipFile(work / 'replay' / (name + '.mcpr')) as archive:
                assert archive.testzip() is None
                data = archive.read('recording.tmcpr')
                assert data and zlib.crc32(data) == int(archive.read('recording.tmcpr.crc32'))
                assert json.loads(archive.read('metaData.json'))['fileFormat'] == 'MCPR'
        assert not list((work / 'replay').glob('*.part'))
        for folder, pattern in [('data', '*.dat'), ('stats', '*.json'), ('advancements', '*.json')]:
            assert not list((work / 'world/players' / folder).glob(pattern))
        print('PROBE_OK async remove and shutdown archive checks, no player saves')
    else:
        run_server(work, java, '')


def run_server(work, java, phase):
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
    log = work / ('probe' + phase + '.log')
    command = [*java, '-jar', 'server.jar', '--nogui', '--host', '127.0.0.1', '--port', str(port)]
    with subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as proc:
        timer = threading.Timer(240, proc.kill)
        timer.start()
        try:
            with log.open('wb') as out:
                for line in proc.stdout:
                    out.write(line)
                    if b'PROBE_' in line or b'ERROR' in line:
                        print(line.decode('utf-8', errors='replace').strip(), flush=True)
                    if b'Done (' in line:
                        proc.stdin.write(('probe ' + phase + '\n').encode())
                        proc.stdin.flush()
                    if b'PROBE_FINISH' in line or b'Unknown or incomplete command' in line:
                        proc.stdin.write(b'stop\n')
                        proc.stdin.flush()
            assert proc.wait() == 0, log
        finally:
            timer.cancel()
            if proc.poll() is None:
                proc.kill()
    text = log.read_text(encoding='utf-8', errors='replace')
    assert f'127.0.0.1:{port}' in text and 'Done (' in text and 'Stopping server' in text, log
    assert 'PROBE_FINISH PASS' in text and 'PROBE_FAIL' not in text, log


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('case', choices=['wire', 'bot', 'bottab', 'botdamage', 'botactions', 'resident', 'lifecycle', 'storage', 'region', 'archive', 'gameplay', 'events', 'protocol', 'modhooks', 'replay', 'renewables', 'interactions', 'hopper', 'motion', 'portal', 'redstone', 'mobility', 'compatibility', 'stability', 'rules', 'all'])
    parser.add_argument('--jar', type=Path, default=SERVER / 'build/libs/leaves-leavesclip-26.4.1-R0.1-SNAPSHOT.jar')
    args = parser.parse_args()
    for case in (('wire', 'bot', 'bottab', 'botdamage', 'botactions', 'resident', 'lifecycle', 'storage', 'region', 'archive', 'gameplay', 'events', 'protocol', 'modhooks', 'replay', 'renewables', 'interactions', 'hopper', 'motion', 'portal', 'redstone', 'mobility', 'compatibility', 'stability', 'rules') if args.case == 'all' else (args.case,)):
        run_case(args.jar, case)
