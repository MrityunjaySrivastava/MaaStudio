"""Owner-edit preservation checks for temporary dependency instrumentation."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('handoff_prepare', Path(__file__).parent / 'egl-handoff/prepare.py')
prepare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prepare)


class HandoffRestoreTest(unittest.TestCase):
    def test_activation_refuses_another_local_handoff_experiment(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            config = root / 'build.gradle.kts'
            original = b'implementation(files("../existing/media3-effect-handoff.aar"))\n'
            config.write_bytes(original)
            with self.assertRaises(RuntimeError):
                prepare.activate(config, root / 'evidence', '../diagnostic.aar')
            self.assertEqual(original, config.read_bytes())
            self.assertFalse((root / 'evidence/state.json').exists())

    def test_roundtrip_preserves_owner_bytes_and_rejects_double_activation(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            config = root / 'build.gradle.kts'
            owner = b'\xef\xbb\xbf// owner edits\r\ndependencies {}\r\n'
            config.write_bytes(owner)
            prepare.activate(config, root / 'evidence', '../diagnostic.aar')
            active = config.read_bytes()
            with self.assertRaises(RuntimeError):
                prepare.activate(config, root / 'evidence', '../diagnostic.aar')
            self.assertEqual(active, config.read_bytes())
            prepare.restore(config, root / 'evidence')
            self.assertEqual(owner, config.read_bytes())

    def test_restore_refuses_to_overwrite_concurrent_owner_edit(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            config = root / 'build.gradle.kts'
            config.write_bytes(b'// original\n')
            prepare.activate(config, root / 'evidence', '../diagnostic.aar')
            edited = config.read_bytes() + b'// new owner work\n'
            config.write_bytes(edited)
            with self.assertRaises(RuntimeError):
                prepare.restore(config, root / 'evidence')
            self.assertEqual(edited, config.read_bytes())


if __name__ == '__main__':
    unittest.main()
