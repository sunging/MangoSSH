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
        self.inventory = ['New#a', 'Slow#b', 'Slow#newMethod']
        self.assignment = self.root / 'classes.txt'
        self.assignment.write_text('# shard 1\nSlow\nDeleted\n')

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

    def test_class_selection_has_complement_for_new_classes_and_methods(self):
        selected = shards.shard_classes(self.inventory, self.assignment)
        self.assertEqual({'Slow'}, selected)
        shards.verify_shard(self.inventory, ['New#a'], selected, 0)
        shards.verify_shard(self.inventory, ['Slow#b', 'Slow#newMethod'], selected, 1)
        with self.assertRaisesRegex(ValueError, 'differs'):
            shards.verify_shard(self.inventory, ['Slow#b'], selected, 1)

    def test_discovery_rejects_bad_status_and_duplicates(self):
        for change in ({'ignored': 1}, {'failures': 1}, {'count': 0}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, 'unsuccessful'):
                shards.load_plan(self.journal(self.inventory, **change))
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            shards.load_plan(self.journal(['C#a', 'C#a']))

    def test_accepts_valid_union_in_any_discovery_order(self):
        self.write_shard(0, ['New#a'])
        self.write_shard(1, ['Slow#b', 'Slow#newMethod'], self.inventory[::-1])
        self.assertEqual(3, shards.verify_union(self.root))

    def test_rejects_missing_duplicate_or_cross_runner_disagreement(self):
        self.write_shard(0, ['New#a'])
        for actual in (['Slow#b'], ['Slow#b', 'Slow#newMethod', 'New#a']):
            with self.subTest(actual=actual), self.assertRaisesRegex(ValueError, 'union differs'):
                self.write_shard(1, actual)
                shards.verify_union(self.root)
        self.write_shard(1, ['Slow#b'], ['Slow#b', 'New#a'])
        with self.assertRaisesRegex(ValueError, 'discovery differs'):
            shards.verify_union(self.root)
        (self.root / 'shard-1.json').unlink()
        with self.assertRaises(FileNotFoundError):
            shards.verify_union(self.root)


if __name__ == '__main__':
    unittest.main()
