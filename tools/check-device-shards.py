"""Verify each shard and their union against independently discovered runner plans."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

CLASS_PATTERN = re.compile(r'[A-Za-z_$][A-Za-z0-9_.$]*')
SHARD_COUNT = 3
TIMINGS = Path(__file__).with_name('device-test-times.txt')


def load_plan(journal):
    events = [json.loads(line) for line in journal.read_text().splitlines()]
    plans = [event for event in events if event['event'] == 'plan']
    ends = [event for event in events if event['event'] == 'run_finished']
    if len(plans) != 1 or len(ends) != 1:
        raise ValueError(f'{journal}: expected exactly one plan and completion')
    tests = plans[0]['tests']
    if not isinstance(tests, list) or not tests or any(
        not isinstance(test, str) or not CLASS_PATTERN.fullmatch(test.partition('#')[0])
        or not test.partition('#')[2] for test in tests
    ):
        raise ValueError(f'{journal}: invalid or empty test plan')
    if len(set(tests)) != len(tests):
        raise ValueError(f'{journal}: duplicate test identities')
    if ends[0]['failures'] or ends[0]['ignored'] or ends[0]['count'] != len(tests):
        raise ValueError(f'{journal}: incomplete or unsuccessful test plan')
    return tests


def class_times(path):
    weights = {}
    for line in path.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith('#'):
            seconds, name = line.split()
            if not CLASS_PATTERN.fullmatch(name) or name in weights or int(seconds) <= 0:
                raise ValueError(f'{path}: invalid or duplicate class time: {line}')
            weights[name] = int(seconds)
    if not weights:
        raise ValueError(f'{path}: empty class times')
    return weights


def shard_classes(tests, weights, suite):
    """Schedule whole classes longest first. Discovery order can vary by emulator."""
    counts = Counter(test.partition('#')[0] for test in tests)
    # Only the installed APK defines membership. Estimate two seconds per new test.
    costs = {name: weights.get(name, 2 * count) for name, count in counts.items()}
    groups = [set() for _ in range(SHARD_COUNT)]
    loads = [0] * SHARD_COUNT
    if suite == 'fdroid':
        loads[0] = 80  # termlib execution and its separate connected-test invocation
    for name in sorted(costs, key=lambda key: (-costs[key], key)):
        index = loads.index(min(loads))
        groups[index].add(name)
        loads[index] += costs[name]
    if not all(groups):
        raise ValueError('Expected every app shard to be non-empty')
    return groups


def verify_shard(inventory, execution, selected, shard):
    expected = {test for test in inventory if test.partition('#')[0] in selected}
    actual = set(execution)
    if actual != expected:
        raise ValueError(f'Shard {shard} differs from inventory: missing={sorted(expected - actual)}, '
                         f'extra={sorted(actual - expected)}')


def verify_union(report_dir):
    paths = [report_dir / f'shard-{index}.json' for index in range(SHARD_COUNT)]
    if set(report_dir.glob('shard-*.json')) != set(paths):
        raise ValueError('Missing or unexpected shard inventories')
    reports = [json.loads(path.read_text()) for path in paths]
    if [report['shard'] for report in reports] != list(range(SHARD_COUNT)):
        raise ValueError('Shard identities do not match their artifacts')
    inventory = Counter(reports[0]['inventory'])
    if not inventory or any(inventory != Counter(report['inventory']) for report in reports[1:]):
        raise ValueError('Unfiltered discovery differs across shards')
    if any(not report['executed'] for report in reports):
        raise ValueError('Empty app shard')
    executed = Counter(test for report in reports for test in report['executed'])
    if inventory != executed or any(count != 1 for count in executed.values()):
        raise ValueError(f'Shard union differs from inventory: missing={dict(inventory - executed)}, '
                         f'extra or repeated={dict(executed - inventory)}')
    return executed.total()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest='mode', required=True)
    for mode in ('select', 'record'):
        command = subcommands.add_parser(mode)
        command.add_argument('inventory', type=Path)
        command.add_argument('suite', choices=('github', 'fdroid'))
        command.add_argument('shard', type=int, choices=range(SHARD_COUNT))
    record = subcommands.choices['record']
    record.add_argument('execution', type=Path)
    record.add_argument('output', type=Path)
    check = subcommands.add_parser('check')
    check.add_argument('report_dir', type=Path)
    args = parser.parse_args()
    try:
        if args.mode == 'check':
            print(f'All {verify_union(args.report_dir)} app tests passed exactly once across {SHARD_COUNT} shards')
            return
        inventory = load_plan(args.inventory)
        selected = shard_classes(inventory, class_times(TIMINGS), args.suite)[args.shard]
        if args.mode == 'select':
            print(','.join(sorted(selected)))
            return
        execution = load_plan(args.execution)
        verify_shard(inventory, execution, selected, args.shard)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(dict(shard=args.shard, inventory=sorted(inventory),
                                             executed=sorted(execution))) + '\n')
        print(f'App shard {args.shard}: {len(execution)} passed tests matched the unfiltered inventory')
    except (OSError, KeyError, TypeError, ValueError) as error:
        raise SystemExit(f'Device shard verification failed: {error}') from None


if __name__ == '__main__':
    main()
