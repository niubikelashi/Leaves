"""Read immutable Git objects only. Run with Python 3.10+ after replaying bec60fb."""
import io
import re
from itertools import islice
import subprocess
import tarfile
from collections import defaultdict
from functools import cache
from pathlib import Path

BASE = 'bec60fbd007f02d697f2c244c15fbbac446cce5c'
OLD = '53b6dbacfec642cfcee37aadd8de79e6242ae4a6'
GIT = r'E:\mc\tools\git\cmd\git.exe'
TREES = {
    'MC': ('leaves-server/src/minecraft/java', 'ab03baf427d9ba67c441014f1c588bef98d6741e'),
    'Paper': ('paper-server', '0aa25dc09436eacb05639aba850752d5e30868a3'),
    'API': ('paper-api', '6ce103be0dc71cfbb549c41047cf6722838c7b7d'),
}
SERVER = 'leaves-server/src/main/java/org/leavesmc/leaves/'
CONFIG = SERVER + 'LeavesConfig.java'
COMMAND = SERVER + 'command/'
API = 'leaves-api/src/main/java/org/leavesmc/leaves/'
BRIDGES = {
    'Bukkit': 'getBotManager getPhotographerManager getBytebufManager getLeavesConfig getFeatureManager',
    'Server': 'getBotManager getPhotographerManager getBytebufAllocator getLeavesConfig getFeatureManager',
    'Player': 'PacketAudience',
    'EntityResurrectEvent': 'EntityResurrectEvent isShrink setShrink',
    'EntityDeathEvent': 'EntityDeathEvent getRewardExp setRewardExp',
    'PlayerDeathEvent': 'forceUseEventDropStatus',
}


def git(root, *args):
    return subprocess.check_output([GIT if Path(GIT).exists() else 'git', '-C', root, *args])


def has_trees(root):
    try:
        for folder, tree in TREES.values():
            if not (root / folder / '.git').exists():
                return False
            git(root / folder, 'cat-file', '-e', tree)
    except subprocess.CalledProcessError:
        return False
    return True


@cache
def files(root, revision, *paths):
    data = git(root, 'archive', '--format=tar', revision, '--', *paths)
    with tarfile.open(fileobj=io.BytesIO(data)) as archive:
        return {f.name: archive.extractfile(f).read().decode('utf8') for f in archive
                if f.isfile() and f.name.endswith(('.java', '.patch'))}


def configs(source):
    # Follow actual category instances, not class names or the last path component.
    lines = source.splitlines()
    instances = dict(re.findall(r'\b(\w+Config) (\w+) = new \1\(\)', source))
    stack = []
    for n, line in enumerate(lines, 1):
        match = re.match(r'( *)@GlobalConfig(Category)?\((?:value = )?"([^"]+)"', line)
        if not match:
            continue
        indent, category, key = match.groups()
        while stack and stack[-1][0] >= len(indent):
            stack.pop()
        decl = lines[n].strip()
        if category:
            stack.append((len(indent), key, instances[decl.split()[3]]))
        else:
            field = decl.split('=')[0].split()[-1].rstrip(';')
            yield ('.'.join(['settings', *(s[1] for s in stack), key]),
                   '.'.join([*(s[2] for s in stack), field]), n + 1)


def commands(old, now):
    for path, src in sorted((old | now).items()):
        if not path.startswith(COMMAND) or not path.endswith('Command.java'):
            continue
        group = path[len(COMMAND):].split('/')[0]
        base = '/' + group
        if '/action/' in path:
            base += ' action <bot>'
        for n, line in enumerate(src.splitlines(), 1):
            literal = re.search(r'(?:super|new ReportTypeNode)\("([^"]+)"', line)
            if not literal or 'ArgumentType' in line:
                continue
            token = literal[1]
            if '/subcommands/' not in path:
                route = base
            elif '/action/' in path:
                route = base + (' stop all' if token == 'all' else ' ' + token)
            else:
                route = base + ' ' + Path(path).stem.removesuffix('Command').lower()
                if token == 'realtime' or ('CounterCommand' in path and n == 139):
                    route += ' <color>'
                if token != route.split()[-1]:
                    route += ' ' + token
            yield route, (path, n)


def inventory(root: Path) -> dict:
    src = files(root, BASE, 'docs/deferred-26.2', 'leaves-api', 'leaves-server')
    old = files(root, OLD, COMMAND)
    deferred, active = {}, {}
    for path in sorted(src):
        if not path.endswith('.patch'):
            continue
        if path.startswith('docs/'):
            deferred[path] = 'MC' if '/minecraft-' in path else 'Paper'
        elif '/features/' in path:
            active[path] = 'API' if path.startswith('leaves-api/') else ('MC' if '/minecraft-' in path else 'Paper')
    return {'deferred': deferred, 'active': active,
            'files': {p: 'Paper' for p in src if p.startswith('leaves-server/paper-patches/files/') and p.endswith('.patch')},
            'config': {key: field for key, field, _ in configs(src[CONFIG])},
            'metadata': {'config-version': 'CURRENT_CONFIG_VERSION'},
            'command': dict(commands(old, src)),
            'api': {p: Path(p).stem for p in sorted(src) if p.startswith(API) and p.endswith('.java')},
            'bridge': {f'{owner}.{name}': owner for owner, names in BRIDGES.items() for name in names.split()}}


# Explicit findings require more than a failed name search. Numbered probes are
# independent regression cases; several surface rows can describe one defect.
BOT = ('CraftServer.java:2887–2889 return null；Paper 0013:82–86,112 撤销 0003:79,133 的管理器和 CraftBot 映射',
       '缺失', 'REG-BOT 插件取管理器、创建并核对 Bukkit 实体映射与取消事件')
PHOTO = ('CraftServer.java:2895–2897 return null；服务端包无 Photographer 实现',
         '缺失', 'REG-PHOTO 插件取管理器，录制、停止并回放')
WIRE = ('TripWireHookBlock.java:102,198 无该配置读取；延期 MC 0014 缓存回写未接入',
        '缺失', 'REG-WIRE 双钩双线剪刀后等 10 刻再水冲，多轮计掉落，开关对照')
END = ('延期 MC 0116 的末地平台分支与普通刷线分测', '待验证', '末地生成平台，对照三种模式的线和钩掉落')
PROTOCOL = ('CraftServer.java:432,937 仅初始化和重载；MC 无 LeavesProtocolManager 调用，缺少旧 0004 的分发',
            '部分', 'REG-PROTO 连接客户端，查注册、收包、tick、加入、退出及重载')


def finding(key):
    if 'Fix-SculkCatalyst-exp-skip' in key or key.startswith(('EntityDeathEvent.', 'PlayerDeathEvent.')):
        return ('API 0007:53,84 保留接口；MC 0110:16、Paper 0014:24,32 延期，最终两树无 getRewardExp/forceUseEventDropStatus 调用',
                '部分', 'REG-EXP 修改死亡奖励经验，在幽匿催发体旁核对经验与蔓延')
    if '/event/bytebuf/' in key or '0094-Bytebuf' in key or key == 'settings.misc.leaves-packet-event':
        return ('bytebuf/internal/InternalBytebufHandler.java:42,76 有管线和事件；MC 0094:18 的 updatePlayer 未接入，Paper 仅分配与发送',
                '部分', 'REG-PACKET 玩家上线后插件监听、取消双向包；对照开关')
    if '0013-fix-compat-26-2-bot-' in key or '0003-Add-fakeplayer-api' in key:
        return BOT[0], '部分', BOT[2]
    if '0006-Player-operation-limiter' in key or key.endswith(('player-operation-limiter', 'PlayerOperationLimitEvent.java')):
        return ('MC 0034:184,375 添加挖掘和放置事件，0035:100–104,199–205 撤销；MC 最终无事件调用',
                '缺失', 'REG-OPLIMIT 插件监听同刻重复放置、挖掘；对照限流开关')
    if '0075-Wool-Hopper-Counter' in key or key.startswith('settings.modify.hopper-counter.'):
        return ('LeavesConfig.java:650–654 仅刷新命令；HopperBlockEntity 无旧 0075:48,62 的计数分支，命令已撤回',
                '缺失', 'REG-WOOL 漏斗对准两色羊毛，投入定量物品，切换速率并查询、清零')
    if 'EntityResurrectEvent' in key:
        return ('MC LivingEntity.java:1807 仍用双参构造；MC 无 isShrink() 读取，API 0002:44,53 有读写接口',
                '部分', 'REG-SHRINK 插件切换 setShrink，触发图腾并核对消耗')
    if '0002-Leaves-Server-Config-And-Command' in key or '0046-Initialize-Leaves-config' in key:
        return ('DedicatedServer.java:245 → LeavesConfig.java:88–93；已实测生成和重启保留，旧命令有缺口',
                '部分', 'REG-CONFIG tools/smoke_leaves.py 重启并追加 /bot、/leaves counter 检查')
    if '0002-Leaves-Protocol-Core' in key:
        return PROTOCOL
    if key.startswith('/bot') or key.startswith('/leaves counter'):
        name = 'BOT' if key.startswith('/bot') else 'COUNTER'
        return ('LeavesConfig.java:92 仅注册 LeavesCommand；LeavesCommand.java:19–25 无 counter；包内无对应命令类',
                '缺失', f'REG-{name}-CMD 以控制台、OP 和普通玩家执行 {key}，核对权限和状态变化')
    if key.startswith('settings.modify.fakeplayer.'):
        return BOT[0], '缺失', 'REG-BOT-CONFIG 创建假人，切换此项并重启，核对限制和持久化'
    if key.endswith('string-tripwire-hook-duplicate') or '0014-Configurable-MC-59471' in key:
        return WIRE
    if key.endswith('tripwire-behavior') or '0116-Tripwire-' in key:
        return END
    if key.endswith(('0003-Leaves-Fakeplayer.patch', '0007-Leaves-Fakeplayer.patch', '.getBotManager')) or '/bot/' in key:
        return BOT
    if key.endswith(('.getPhotographerManager', 'Replay-Mod-API.patch')) or '/photographer/' in key or '/replay/' in key:
        return PHOTO
    if '0004-Leaves-Protocol-Core' in key:
        return PROTOCOL


def clean(line):
    return line.split('//')[0].strip()


def references(root, src):
    refs = defaultdict(list)
    for path, text in src.items():
        if path.startswith(SERVER) and path != CONFIG:
            for n, line in enumerate(text.splitlines(), 1):
                if clean(line) and not line.lstrip().startswith(('import ', '*')):
                    refs[clean(line)].append(f'{path[len(SERVER):]}:{n}')
    for layer in ['MC', 'Paper']:
        folder, tree = TREES[layer]
        hits = git(root / folder, 'grep', '-n', '-E', 'leavesmc|LeavesConfig|LeavesProtocolManager', tree,
                   '--', '*.java' if layer == 'MC' else 'src/main/java/*.java')
        for hit in hits.decode().splitlines():
            _, path, n, line = hit.split(':', 3)
            if clean(line) and not line.lstrip().startswith(('import ', '*')):
                refs[clean(line)].append(f'{layer}/{path.removeprefix("src/main/java/")}:{n}')
    return refs


# Only the fixed baseline is indexed. A confirmed defect must not inherit a
# surviving hunk from an unrelated feature in the same patch.
ANCHORS = {
    'API0002': [(44, 'isShrink')], 'API0003': [(21, 'getBotManager')],
    'API0004': [(16, 'getPhotographerManager')], 'API0007': [(53, 'getRewardExp')],
    'Paper0002': [(14, 'LeavesProtocolManager.init')],
    'Paper0003': [(79, 'getBotManager'), (133, 'CraftBot')],
    'Paper0013': [(84, 'getBotManager'), (112, 'CraftBot')],
    'Paper0010': [(48, 'getPhotographerManager')], 'Paper0014': [(24, 'event.getRewardExp')],
    'MC0002': [(27, 'LeavesConfig.init')], 'MC0004': [(43, 'handleTick'), (136, 'handlePlayerJoin')],
    'MC0006': [(98, 'Operation.MINE'), (236, 'Operation.PLACE')],
    'MC0007': [(15, 'ServerBot')], 'MC0010': [(24, 'event.isShrink')],
    'MC0014': [(19, 'stringTripwireHookDuplicate')], 'MC0046': [(13, 'LeavesConfig.init')],
    'MC0071': [(140, 'ServerPhotographer')], 'MC0075': [(49, 'woolHopperCounter')],
    'MC0094': [(18, 'InternalBytebufHandler.updatePlayer')], 'MC0110': [(16, 'forceUseEventDropStatus')],
}


def confirmed_origin(key, layer, text):
    lines = text.splitlines()
    anchors = []
    for n, symbol in ANCHORS[layer + Path(key).name[:4]]:
        if symbol not in lines[n - 1] or lines[n - 1][:1] not in ('+', '-'):
            raise ValueError(f'Invalid semantic anchor: {key}:{n} {symbol}')
        target = next(line.rsplit('/', 1)[-1] for line in reversed(lines[:n]) if line.startswith('diff --git '))
        span = str(n)
        if symbol.startswith('Operation.'):
            start = next(i for i in range(n, 0, -1) if 'LeavesConfig.modify.playerOperationLimiter' in lines[i-1])
            span = f'{start}–{n}'
        anchors.append(f'{span} → {target} {symbol}')
    return key + ':' + '；'.join(anchors)


def patch_evidence(root, src, data):
    # Match concrete added lines against the *final* Git tree, not other hunks.
    targets = defaultdict(set)
    for key, layer in (data['active'] | data['deferred']).items():
        targets[layer].update(re.findall(r'^\+\+\+ b/(.*\.java)$', src[key], re.M))
    trees = {}
    for layer, paths in targets.items():
        folder, tree = TREES[layer]
        names = set(git(root / folder, 'ls-tree', '-r', '--name-only', tree).decode().splitlines())
        trees[layer] = files(root / folder, tree, *sorted(names & paths))
    for key, layer in (data['deferred'] | data['active']).items():
        issue = finding(key)
        if issue and issue[1] in ('缺失', '部分'):
            yield key, (confirmed_origin(key, layer, src[key]), issue[0])
            continue
        target = ''
        edits = []
        for n, line in enumerate(src[key].splitlines(), 1):
            if line.startswith('diff --git '):
                target = line.split(' b/')[-1]
            elif target and line.startswith(('+', '-')) and not line.startswith(('+++', '---')):
                code = clean(line[1:])
                if len(code) > 12 and not code.startswith(('*', 'import ', 'package ', '/*')):
                    edits.append((target, n, line[0], code))
        hits = []
        for path, n, sign, code in edits:
            if sign != '+' or path not in trees[layer] or not re.search(r'leaves|[.(=]', code, re.I):
                continue
            for i, line in enumerate(trees[layer][path].splitlines(), 1):
                if clean(line) == code:
                    hits.append((0 if 'leaves' in code.lower() else 1, n, path, i))
                    break
        if hits:
            _, n, path, i = min(hits)
            result = f'{layer}/{path}:{i} 同路径保留该新增行；非行为证明'
        else:
            path, n, _, _ = next((e for e in edits if e[2] == '+'), edits[0] if edits else (target, 1, '', ''))
            result = f'{layer}/{path or "构建脚本"} 未定位同路径有效新增行（可能删除、改写或迁移）'
        yield key, (f'{key}:{n} → {Path(path).name}', result)


def render(root):
    data = inventory(root)
    src = files(root, BASE, 'docs/deferred-26.2', 'leaves-api', 'leaves-server')
    refs = references(root, src)
    patches = dict(patch_evidence(root, src, data))
    lines = ['# Leaves 26.4.1 功能审计 · 固定基线', '',
             f'基线 `{BASE}`，历史命令 `{OLD}`。不是后续版本的通过清单。',
             '运行 `python -B tools/test_feature_audit.py` 检查归属；保有下列基线 Git 树时 `python -B tools/feature_audit.py` 可重建。',
             *[f'- {layer}/ = `{folder}`，tree `{tree}`' for layer, (folder, tree) in TREES.items()],
             '- 自有实现相对 `' + SERVER + '`。服务端 jar 26.4.1-DEV-bec60fb，SHA256 `4be0b72e45765035804c191c16978439e955aa017d4a13432e37a4175ee33699`，仅有 LeavesCommand 及五个子命令类，无 bot 包；无插件实服 bot list/create 均 Unknown。',
             '- 延期 MC 109、Paper 4；入队 API 9、Paper 15、MC 46。按完整路径区分重复 0044；不含构建脚本；另列 Paper 文件补丁 1 项。旧行为取原补丁标题和标出行。逐行匹配只给出定位样本，删除、上游替代、可达性及语义需按入口验证。',
             '- D=延期、A=入队，后缀 +/− 为该队列补丁中字段的增删，非最终状态。反射：LeavesConfig.java:88–93 → config/GlobalConfigManager.java:21,33,60–81 → config/VerifiedConfig.java:67。按类别实例和注解构造全路径；TransferConfig 是迁移别名。misc 对应 mics，minecraft-old 对应 oldMC，多个 enable、protocol 不能按尾名合并。校验器、别名和间接调用可能不在直接读点内。',
             '- 配置需保存、重启、检查读回及真实行为；协议项先复测 REG-PROTO。API 按公开类型（含其成员）及 Bukkit 扩展分组，事件需监听触发和取消，不能以接口存在代替实现。REG 编号按缺口归并，同组逐行执行。', '']

    def locate(pattern):
        return '；'.join(islice((loc for code, locations in refs.items() if re.search(pattern, code) for loc in locations), 5))

    def row(key, owner, origin, final, check):
        state = '待验证'
        issue = finding(key)
        if issue:
            final, state, check = issue
        lines.append(f'| `{key}` | {owner} | {origin} | {final} | {state} | {check} |')

    def section(name):
        lines.extend([f'## {name}', '', '| 路径 / 入口 | 归属 | 旧行为 / 定义 | 基线调用点或缺口 | 状态 | 验证入口 |',
                      '|---|---|---|---|---|---|'])

    for kind, title in [('deferred', '延期'), ('active', '入队')]:
        section(title)
        for key, layer in data[kind].items():
            origin, final = patches[key]
            probe = {'MC': '对照补丁分支触发目标方法，核对世界状态及 tick', 'Paper': '实服触发目标路径，核对事件及注册',
                     'API': '编译插件并核对运行时接口与实现'}[layer]
            row(key, title + '/' + layer, origin, final, probe + '：' + Path(key).stem)
        lines.append('')
    section('文件补丁（不计入功能队列）')
    for key, layer in data['files'].items():
        folder, tree = TREES[layer]
        path = key.split('/files/')[1].removesuffix('.patch')
        target = files(root / folder, tree, path)[path].splitlines()
        if not ('fetchDistanceFromGitHub(final String repo' in target[231]
                and 'formatted(repo, branch, hash)' in target[233]
                and 'fetchDistanceFromGitHub(repo,' in src[SERVER + 'util/LeavesVersionFetcher.java'].splitlines()[65]):
            raise ValueError(f'Unverified version lookup path: {key}')
        row(key, '文件/' + layer, key + ':8–17 fetchDistanceFromGitHub 支持指定仓库',
            'util/LeavesVersionFetcher.java:66 → PaperVersionFetcher.java:228–234，三参重载以 repo 查询提交距离',
            '模拟前两级查询失败，核对 /version 回退使用实际仓库、分支和提交')
    lines.append('')
    section('配置')
    row('config-version', '元数据', 'LeavesConfig.java:59', 'LeavesConfig.java:88', '升级旧配置并检查版本')
    indirect = {
        'modify.oldMC.villagerInfiniteDiscounts': 'LeavesConfig.java:266 → util/VillagerInfiniteDiscountHelper.java:7–15 直接改写 GossipType 上限；重复治愈验证',
        'modify.expOrbAbsorbMode': 'LeavesConfig.java:723 写 fastAbsorbPredicate；消费者原为延期 MC 0121:15，分生存和创造拾取',
        'mics.asyncKeepalive.timeoutSeconds': 'LeavesConfig.java:1043 getTimeoutMillis → 延期 MC 0140:57,103；模拟延迟核查断开时间',
        'region.format': 'LeavesConfig.java:1173 调用 IRegionFileFactory.initFirstRegion；非区块实际读写证明',
        'region.linear.flushThreads': 'LeavesConfig.java:1188 → LinearRegionFile.java:72，仅非虚拟线程池路径',
        'mics.yggdrasil.serviceList': 'LeavesConfig.java:1106–1114 私有字段与校验器；只审调用链，不改真实认证',
    }
    for key, field, n in configs(src[CONFIG]):
        origin = f'LeavesConfig.java:{n} {field}'
        links = []
        pattern = re.compile(r'\bLeavesConfig\.' + re.escape(field) + r'\b')
        for p in patches:
            if 'LeavesConfig.' + field not in src[p]:
                continue
            changes = sorted({line[0] for line in src[p].splitlines() if line.startswith(('+', '-')) and pattern.search(line)})
            if changes:
                queue = 'D' if p in data['deferred'] else 'A'
                links.append(queue + (data['deferred'].get(p) or data['active'][p]) + ':' + Path(p).stem.split('-')[0] + ''.join(changes))
        if links:
            origin += ' ← ' + ', '.join(links)
        final = indirect.get(field) or locate(pattern) or '未见完整字段链直读；核查校验器、局部别名及上游实现'
        if field.startswith('mics.autoUpdate.'):
            final = '旧字段无直读；util/LeavesUpdateHelper.java:18–19,28,36–37 使用独立 settings.update，不视为等效'
        probe = {'protocol': '客户端握手与收发', 'region': '临时世界写入、关服、重载比对',
                 'performance': '同种子负载对照 tick 与行为', 'update': '/leaves update check 与暂存校验'}.get(key.split('.')[1], '切换取值，实服对照')
        row(key, key.rsplit('.', 1)[0], origin, final, probe + ' ' + key.split('.')[-1])
    lines.append('')
    section('命令')
    for key, (path, n) in data['command'].items():
        origin = ('bec60fb' if path in src else '53b6dba') + ':' + path[len(SERVER):] + ':' + str(n)
        row(key, key.split()[0], origin, 'LeavesConfig.java:92 → command/RootNode.java:56 → LeavesCommand.java:19–25',
            '控制台、OP、普通玩家执行 ' + key + ' 并检查副作用')
    lines.append('')
    section('自有公开类型与 Bukkit 扩展')
    for key, name in data['api'].items():
        decl = re.search(r'\b(?:class|interface|enum|record) ' + name + r'\b', src[key])
        n = src[key].count('\n', 0, decl.start()) + 1
        final = locate(r'\b' + name + r'\b') or '未见直接类型引用，核查继承、工厂和事件分发'
        row(key, key[len(API):].rsplit('/', 1)[0], f'{key}:{n}', final, '插件调用/监听 ' + name)
    for key, owner in data['bridge'].items():
        name = key.split('.')[1]
        patch, n = next((p, n) for p, layer in data['active'].items() if layer == 'API'
                        for n, line in enumerate(src[p].splitlines(), 1) if line.startswith('+') and name in line
                        and 'return ' not in line and ('public ' in line or owner == 'Server')
                        and f'/{owner}.java' in src[p] and ('static ' in line) == (owner == 'Bukkit'))
        final = {'getLeavesConfig': 'CraftServer.java:2903', 'getFeatureManager': 'CraftServer.java:2880',
                 'getBytebufManager': 'CraftServer.java:2910', 'getBytebufAllocator': 'CraftServer.java:2910',
                 'PacketAudience': 'entity/CraftPlayer.java:3406'}.get(name, '核对 API 事件与 MC 构造/消费位置，不能仅依赖签名')
        row(key, 'Bukkit/' + owner, f'{patch}:{n}', final, '插件创建或触发 ' + key)
    return '\n'.join(lines) + '\n'


if __name__ == '__main__':
    root = Path(__file__).resolve().parents[1]
    if not has_trees(root):
        raise SystemExit('Replay bec60fb in an isolated clone first; missing fixed Git trees')
    (root / 'docs/feature-audit-26.4.1.md').write_text(render(root), encoding='utf8', newline='\n')
