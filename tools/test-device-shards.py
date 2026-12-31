"""Unit coverage for weighted class selection and fail-closed shard aggregation."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('shards', Path(__file__).with_name('check-device-shards.py'))
shards = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shards)


class ShardTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.inventory = ['New#a', 'Slow#b', 'Slow#newMethod', 'Fast#c']
        self.assignment = self.root / 'times.txt'
        self.assignment.write_text('# seconds per class\n100 Slow\n40 Fast\n200 Deleted\n')

    def journal(self, tests, **changes):
        events = [
            dict(event='plan', tests=tests),
            dict(event='run_finished', count=len(tests), failures=0, ignored=0) | changes,
        ]
        path = self.root / 'journal.jsonl'
        path.write_text('\n'.join(map(json.dumps, events)))
        return path

    def write_shard(self, index, executed, inventory=None):
        if inventory is None:
            inventory = self.inventory
        (self.root / f'shard-{index}.json').write_text(json.dumps(dict(
            shard=index, executed=executed, inventory=inventory,
        )))

    def test_assigns_discovered_classes_only_and_keeps_new_methods_together(self):
        weights = shards.class_times(self.assignment)
        groups = shards.shard_classes(self.inventory, weights, 'github')
        self.assertEqual([{'Slow'}, {'Fast'}, {'New'}], groups)
        shards.verify_shard(self.inventory, ['New#a'], groups[2], 2)
        shards.verify_shard(self.inventory, ['Slow#b', 'Slow#newMethod'], groups[0], 0)
        with self.assertRaisesRegex(ValueError, 'differs'):
            shards.verify_shard(self.inventory, ['Slow#b'], groups[0], 0)

    def test_weights_are_deterministic_and_allow_for_termlib(self):
        tests = [f'{name}#a' for name in 'ABCDEF']
        weights = {name: 40 for name in 'ABCDEF'}
        groups = shards.shard_classes(tests, weights, 'github')
        self.assertEqual([{'A', 'D'}, {'B', 'E'}, {'C', 'F'}], groups)
        self.assertEqual(groups, shards.shard_classes(tests[::-1], weights, 'github'))
        self.assertEqual([{'E'}, {'A', 'C', 'F'}, {'B', 'D'}],
                         shards.shard_classes(tests, weights, 'fdroid'))

    def test_rejects_bad_weights_and_empty_groups(self):
        for text in ('# empty', '1 Bad/Name', '2 Slow\n1 Slow', '0 Fast', '-1 Slow', 'NaN Slow'):
            self.assignment.write_text(text)
            with self.subTest(text=text), self.assertRaises(ValueError):
                shards.class_times(self.assignment)
        with self.assertRaisesRegex(ValueError, 'non-empty'):
            shards.shard_classes(['Only#one'], {}, 'github')
        self.assertTrue(shards.class_times(shards.TIMINGS))

    def test_discovery_rejects_bad_status_and_duplicates(self):
        for change in ({'ignored': 1}, {'failures': 1}, {'count': 0}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, 'unsuccessful'):
                shards.load_plan(self.journal(self.inventory, **change))
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            shards.load_plan(self.journal(['C#a', 'C#a']))

    def test_accepts_valid_union_in_any_discovery_order(self):
        self.write_shard(0, ['Slow#b', 'Slow#newMethod'])
        self.write_shard(1, ['Fast#c'], self.inventory[::-1])
        self.write_shard(2, ['New#a'])
        self.assertEqual(4, shards.verify_union(self.root))

    def test_rejects_missing_duplicate_or_cross_runner_disagreement(self):
        self.write_shard(0, ['New#a'])
        self.write_shard(2, ['Fast#c'])
        for actual in (['Slow#b'], ['Slow#b', 'Slow#newMethod', 'New#a']):
            with self.subTest(actual=actual), self.assertRaisesRegex(ValueError, 'union differs'):
                self.write_shard(1, actual)
                shards.verify_union(self.root)
        self.write_shard(1, ['Slow#b'], ['Slow#b', 'New#a'])
        with self.assertRaisesRegex(ValueError, 'discovery differs'):
            shards.verify_union(self.root)
        self.write_shard(1, [])
        with self.assertRaisesRegex(ValueError, 'Empty'):
            shards.verify_union(self.root)
        self.write_shard(1, ['Slow#b', 'Slow#newMethod'])
        self.write_shard(3, ['Extra#a'])
        with self.assertRaisesRegex(ValueError, 'unexpected'):
            shards.verify_union(self.root)
        (self.root / 'shard-3.json').unlink()
        (self.root / 'shard-2.json').unlink()
        with self.assertRaisesRegex(ValueError, 'Missing'):
            shards.verify_union(self.root)


if __name__ == '__main__':
    unittest.main()
