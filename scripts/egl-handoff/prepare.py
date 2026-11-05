"""Build a LOCAL Media3 1.9.4 EGL diagnostic artifact, or restore Gradle verbatim.

Never commit the patched AAR/APK. Run from the repository root, then restore before
any production build. This temporarily substitutes the dependency, not app source.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import zipfile


def digest(data):
    return hashlib.sha256(data).hexdigest()


def activate(config, output, artifact):
    output.mkdir(parents=True, exist_ok=True)
    state = output / 'state.json'
    if state.exists():
        raise RuntimeError('An experiment is active; restore it first')
    original = config.read_bytes()
    if b'media3-effect-handoff.aar' in original:
        raise RuntimeError('A local diagnostic artifact is already configured; restore that experiment first')
    addition = ('\n// TEMPORARY EGL handoff diagnostic. Run scripts/egl-handoff/prepare.py --restore.\n'
                'configurations.configureEach { exclude(group = "androidx.media3", module = "media3-effect") }\n'
                f'dependencies {{ implementation(files("{artifact}")) }}\n').encode()
    active = original + addition
    (output / 'build.gradle.kts.original').write_bytes(original)
    state.write_text(json.dumps({'original_sha256': digest(original),
                                 'active_sha256': digest(active)}, indent=2))
    config.write_bytes(active)


def restore(config, output):
    state_path = output / 'state.json'
    state = json.loads(state_path.read_text())
    original = (output / 'build.gradle.kts.original').read_bytes()
    if digest(original) != state['original_sha256']:
        raise RuntimeError('Backup changed; refusing restoration')
    if digest(config.read_bytes()) != state['active_sha256']:
        raise RuntimeError('Gradle config changed during experiment; preserve/reconcile those edits before restoring')
    config.write_bytes(original)
    state_path.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--restore', action='store_true')
    parser.add_argument('--sdk', type=Path)
    parser.add_argument('--jdk', type=Path)
    parser.add_argument('--cache', type=Path, default=Path('.build-home/caches/modules-2/files-2.1'))
    args = parser.parse_args()
    config = Path('app/build.gradle.kts')
    output = Path('.android-local/egl-handoff')
    if args.restore:
        restore(config, output)
        print('Restored original Gradle config byte-for-byte')
        return
    if args.sdk is None or args.jdk is None:
        parser.error('--sdk and --jdk are required for preparation')
    if (output / 'state.json').exists():
        parser.error('An experiment is already active; restore it first')
    if 'media3 = "1.9.4"' not in Path('gradle/libs.versions.toml').read_text():
        parser.error('This bytecode instrumentation is verified only for Media3 1.9.4')
    source = Path(__file__).resolve().parent
    aar = next((args.cache / 'androidx.media3/media3-effect/1.9.4').rglob('*.aar'))
    asm = next(p for p in (args.cache / 'org.ow2.asm/asm').rglob('*.jar')
               if not p.name.endswith(('-sources.jar', '-javadoc.jar')))
    android = args.sdk / 'platforms/android-37.0/android.jar'
    output.mkdir(parents=True, exist_ok=True)
    def run(*command):
        subprocess.run([str(c) for c in command], check=True)
    run(args.jdk / 'bin/javac.exe', '-cp', asm, '-d', output, source / 'HandoffPatch.java')
    run(args.jdk / 'bin/javac.exe', '-cp', android, '-d', output, source / 'HandoffDiagnostic.java')
    with zipfile.ZipFile(aar) as archive:
        with zipfile.ZipFile(io.BytesIO(archive.read('classes.jar'))) as classes:
            name = 'androidx/media3/effect/FinalShaderProgramWrapper.class'
            target = output / 'FinalShaderProgramWrapper.class'
            target.write_bytes(classes.read(name))
            run(args.jdk / 'bin/java.exe', '-cp', str(output) + ';' + str(asm), 'HandoffPatch', target)
            jar = io.BytesIO()
            with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as patched:
                for entry in classes.infolist():
                    patched.writestr(entry, target.read_bytes() if entry.filename == name else classes.read(entry.filename))
                patched.write(output / 'com/maastudio/app/HandoffDiagnostic.class',
                              'com/maastudio/app/HandoffDiagnostic.class')
        artifact = output / 'media3-effect-handoff.aar'
        with zipfile.ZipFile(artifact, 'w', zipfile.ZIP_DEFLATED) as patched:
            for entry in archive.infolist():
                patched.writestr(entry, jar.getvalue() if entry.filename == 'classes.jar' else archive.read(entry.filename))
    activate(config, output, '../' + artifact.as_posix())
    print('Diagnostic active; restore with python scripts/egl-handoff/prepare.py --restore')


if __name__ == '__main__':
    main()
