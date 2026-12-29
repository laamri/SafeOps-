import importlib.util
from pathlib import Path
import shutil
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('ownership',ROOT/'check-persistent-ownership.py')
guard=importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


class PersistentOwnershipTests(unittest.TestCase):
    def test_current_configuration_passes(self):
        self.assertFalse(guard.inspect(ROOT))

    def test_legacy_creates_are_rejected_before_terraform_can_run(self):
        for kind in ['aws_kms_key','aws_kms_alias','aws_secretsmanager_secret','aws_secretsmanager_secret_version']:
            with self.subTest(kind=kind),tempfile.TemporaryDirectory() as folder:
                path=Path(folder)
                shutil.copytree(ROOT/'data',path/'data',ignore=shutil.ignore_patterns('.terraform','*.tfstate*','*.hcl'))
                (path/'data/legacy.tf').write_text('resource "'+kind+'" "legacy" {}\n')
                self.assertTrue(any('ownership' in x for x in guard.inspect(path)))

    def test_persistent_root_cannot_be_added_to_disposable_sessions(self):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)
            (path/'data').mkdir()
            (path/'data/main.tf').write_text('data.terraform_remote_state.secrets.outputs')
            (path/'session.sh').write_text('roots=(network platform gitops data secrets)')
            self.assertTrue(any('Session roots' in x for x in guard.inspect(path)))
