"""Baseline coverage, independent of later additions to the patch queues."""
from collections import Counter
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
TABLE = ROOT / 'docs/feature-audit-26.4.1.md'


class AuditTest(unittest.TestCase):
    def test_version_file_patch(self):
        import feature_audit as audit
        key = 'leaves-server/paper-patches/files/src/main/java/com/destroystokyo/paper/PaperVersionFetcher.java.patch'
        self.assertEqual(audit.inventory(ROOT).get('files'), {key: 'Paper'})
        row = self.patch_row(key)
        for evidence in ['fetchDistanceFromGitHub', 'PaperVersionFetcher.java:228', 'LeavesVersionFetcher.java:66']:
            self.assertIn(evidence, row)

    def patch_row(self, key):
        rows = [line for line in TABLE.read_text(encoding='utf8').splitlines() if line.startswith(f'| `{key}` |')]
        self.assertEqual(len(rows), 1, key)
        return rows[0]

    def test_limiter_semantics(self):
        row = self.patch_row('leaves-server/minecraft-patches/features/0006-Player-operation-limiter.patch')
        for evidence in ['94–98', 'ServerPlayerGameMode.java', 'MINE', '230–236', 'BlockItem.java', 'PLACE', '0035:', '撤销']:
            self.assertIn(evidence, row)
        self.assertNotIn('NeutralMob.java', row)

    def test_inventory(self):
        self.assertTrue(TABLE.is_file(), 'missing baseline audit table')
        import feature_audit as audit
        data = audit.inventory(ROOT)
        self.assertEqual(audit.BASE, 'bec60fbd007f02d697f2c244c15fbbac446cce5c')
        deferred = data['deferred']
        self.assertEqual(len(deferred), 113)
        self.assertEqual(Counter(deferred.values()), {'MC': 109, 'Paper': 4})
        self.assertEqual(Counter(data['active'].values()), {'API': 9, 'Paper': 15, 'MC': 46})
        # The 56th tracked file in this package is .editorconfig, not a Java type.
        self.assertEqual(len(data['api']), 55)
        self.assertEqual(len(data['bridge']), 18)
        self.assertEqual(len(data['command']), 29)
        self.assertEqual(len(data['config']), 179)
        self.assertEqual(len(set(data['config'].values())), 179)
        for path, field in [('modify.fakeplayer.enable', 'modify.fakeplayer.enable'),
                            ('modify.hopper-counter.enable', 'modify.hopperCounter.enable'),
                            ('protocol.servux.litematics.enable', 'protocol.servux.litematics.enable'),
                            ('region.linear.flush-max-threads', 'region.linear.flushThreads')]:
            self.assertEqual(data['config']['settings.' + path], field)
        self.assertTrue({'/bot create', '/bot action <bot> start', '/leaves counter',
                         '/leaves update check', '/leaves report bug-report'} <= set(data['command']))
        text = TABLE.read_text(encoding='utf-8')
        rows = {}
        for line in text.splitlines():
            if not line.startswith('| `'):
                continue
            key, owner, origin, final, state, check = [s.strip() for s in line[1:-1].split('|')]
            key = key.strip('`')
            self.assertNotIn(key, rows)
            self.assertTrue(all((owner, origin, final, state, check)), key)
            self.assertRegex(origin, r':\d+', key)
            self.assertIn(state, ['待验证', '缺失', '部分', '已工作', '上游等效', '已不适用'])
            if state in ('缺失', '部分'):
                self.assertIn('REG-', check, key)
            rows[key] = (final, state, check)
        self.assertEqual(set(rows), set().union(*data.values()))
        bot = rows['leaves-server/paper-patches/features/0003-Leaves-Fakeplayer.patch']
        self.assertIn('0013', bot[0])
        self.assertIn('撤销', bot[0])
        self.assertEqual(bot[1], '缺失')
        self.assertEqual(rows['/bot list'][1], '缺失')
        self.assertIn('return null', rows['Server.getPhotographerManager'][0])
        self.assertIn('双钩', rows['settings.modify.minecraft-old.tripwire-and-hook-behavior.string-tripwire-hook-duplicate'][2])
        if audit.has_trees(ROOT):
            self.assertEqual(text, audit.render(ROOT))


if __name__ == '__main__':
    unittest.main()
