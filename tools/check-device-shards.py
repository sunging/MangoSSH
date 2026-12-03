"""Verify each shard and their union against independently discovered runner plans."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

CLASS_PATTERN = re.compile(r'[A-Za-z_$][A-Za-z0-9_.$]*')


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


def classes(tests):
    return {test.partition('#')[0] for test in tests}


def shard_classes(tests, class_file):
    listed = [line.strip() for line in class_file.read_text().splitlines()]
    selected = {line for line in listed if line and not line.startswith('#')}
    if not selected or any(not CLASS_PATTERN.fullmatch(name) for name in selected):
        raise ValueError(f'{class_file}: invalid or empty class list')
    selected &= classes(tests)
    if not selected or selected == classes(tests):
        raise ValueError('Expected two non-empty shards')
    return selected


def verify_shard(inventory, execution, selected, shard):
    expected = {test for test in inventory if (test.partition('#')[0] in selected) == (shard == 1)}
    actual = set(execution)
    if actual != expected:
        raise ValueError(f'Shard {shard} differs from inventory: missing={sorted(expected - actual)}, '
                         f'extra={sorted(actual - expected)}')


def verify_union(report_dir):
    reports = [json.loads((report_dir / f'shard-{index}.json').read_text()) for index in range(2)]
    if [report['shard'] for report in reports] != [0, 1]:
        raise ValueError('Shard identities do not match their artifacts')
    inventory = Counter(reports[0]['inventory'])
    if not inventory or inventory != Counter(reports[1]['inventory']):
        raise ValueError('Unfiltered discovery differs across shards')
    executed = Counter(test for report in reports for test in report['executed'])
    if inventory != executed or any(count != 1 for count in executed.values()):
        raise ValueError(f'Shard union differs from inventory: missing={dict(inventory - executed)}, '
                         f'extra or repeated={dict(executed - inventory)}')
    return executed.total()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest='mode', required=True)
    select = subcommands.add_parser('select')
    select.add_argument('inventory', type=Path)
    select.add_argument('class_file', type=Path)
    record = subcommands.add_parser('record')
    record.add_argument('inventory', type=Path)
    record.add_argument('class_file', type=Path)
    record.add_argument('execution', type=Path)
    record.add_argument('shard', type=int, choices=(0, 1))
    record.add_argument('output', type=Path)
    check = subcommands.add_parser('check')
    check.add_argument('report_dir', type=Path)
    args = parser.parse_args()
    try:
        if args.mode == 'check':
            print(f'All {verify_union(args.report_dir)} app tests passed exactly once across both shards')
            return
        inventory = load_plan(args.inventory)
        selected = shard_classes(inventory, args.class_file)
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
