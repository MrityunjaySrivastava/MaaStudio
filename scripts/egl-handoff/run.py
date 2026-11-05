"""Run the existing all-frame fixture matrix with final EGL records in a QA user.

Install matching-key diagnostic/test APK updates first. This tool never installs,
uninstalls, wipes, switches users, changes settings, or uploads media.
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', required=True)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--user', type=int, required=True, help='Unlocked dedicated QA user; never Owner')
    parser.add_argument('--mode', choices=['control', 'read', 'flush', 'finish', 'pbo', 'delay'], required=True)
    parser.add_argument('--repeat', type=int, default=3)
    parser.add_argument('--fixture', choices=['all', 'timed', 'constant', 'single'], default='all')
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    if args.user <= 0 or args.repeat < 1:
        parser.error('A non-Owner QA user and at least one repetition are required')
    if args.out.exists():
        parser.error('Output already exists; choose a fresh path to preserve failure evidence')
    adb = [args.adb, '-s', args.serial]
    current = subprocess.check_output(adb + ['shell', 'am', 'get-current-user'], text=True).strip()
    if current != str(args.user):
        parser.error(f'Foreground user is {current}, not requested QA user {args.user}')
    qa = ['shell', 'run-as', 'com.maastudio.app', '--user', str(args.user)]
    subprocess.run(adb + qa + ['pwd'], check=True, capture_output=True)
    args.out.mkdir(parents=True)
    for mode in ['read', 'finish', 'flush', 'pbo', 'delay']:
        command = ['touch', f'cache/qa-handoff-{mode}.flag'] if args.mode == mode else ['rm', '-f', f'cache/qa-handoff-{mode}.flag']
        subprocess.run(adb + qa + command, check=True)
    results = []
    fixtures = ['timed', 'constant', 'single'] if args.fixture == 'all' else [args.fixture]
    for fixture in fixtures:
        for index in range(1, args.repeat + 1):
            out = args.out / f'{fixture}-{index:02d}'
            out.mkdir()
            subprocess.run(adb + qa + ['rm', '-f', 'cache/qa-handoff.txt'], check=True)
            command = [sys.executable, 'scripts/verify-title-exports.py', '--adb', args.adb,
                       '--serial', args.serial, '--user', str(args.user), '--repeat', '1',
                       '--fixture', fixture, '--source-frame-rate', '30', '--out', str(out)]
            run = subprocess.run(command, capture_output=True)
            (out / 'runner.txt').write_bytes(run.stdout + run.stderr)
            records = subprocess.run(adb + ['exec-out'] + qa[1:] + ['cat', 'cache/qa-handoff.txt'], capture_output=True)
            (out / 'handoff.txt').write_bytes(records.stdout)
            (out / 'handoff-stderr.txt').write_bytes(records.stderr)
            analysis_path = out / 'run-01/analysis.json'
            decoded = json.loads(analysis_path.read_text()) if analysis_path.exists() else None
            summary_path = out / 'summary.json'
            summary = json.loads(summary_path.read_text()) if summary_path.exists() else []
            valid_records = records.returncode == 0 and records.stdout.startswith(b'frame=')
            result = dict(fixture=fixture, run=index, exit=run.returncode,
                          encoded_passed=decoded is not None and decoded['passed'],
                          instrumentation_passed=bool(summary) and summary[0].get('instrumentation_passed', False),
                          valid_records=valid_records)
            results.append(result)
            (args.out / 'matrix.json').write_text(json.dumps(results, indent=2))
            print(json.dumps(result), flush=True)
            if decoded is None or not valid_records:
                print('Missing decoded result or EGL records; stop for diagnosis without retrying.', flush=True)
                return 2
    return int(any(not r['encoded_passed'] or not r['instrumentation_passed'] for r in results))


if __name__ == '__main__':
    raise SystemExit(main())
