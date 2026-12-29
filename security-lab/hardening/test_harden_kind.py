"""Offline checks of the Static Pod patch boundary and API-independent rollback guards."""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import yaml
import harden_kind as h


class PatchTests(unittest.TestCase):
    def manifest(self, flags=None):
        return yaml.safe_dump({'apiVersion': 'v1', 'kind': 'Pod', 'metadata': {'name': 'kube-apiserver'}, 'spec': {'hostNetwork': True, 'containers': [{'name': 'kube-apiserver', 'image': 'test:immutable', 'command': ['kube-apiserver'] + (flags or ['--secure-port=6443']), 'volumeMounts': [{'name': 'pki', 'mountPath': '/etc/kubernetes/pki', 'readOnly': True}]}]}}).encode()

    def test_changes_only_one_command_argument(self):
        raw = self.manifest()
        expected = copy.deepcopy(yaml.safe_load(raw))
        expected['spec']['containers'][0]['command'].insert(1, '--profiling=false')
        changed = h.disable_profiling(raw, 'kube-apiserver')
        self.assertEqual(yaml.safe_load(changed), expected)
        self.assertEqual(h.disable_profiling(changed, 'kube-apiserver'), changed)

    def test_existing_true_is_replaced(self):
        changed = h.disable_profiling(self.manifest(['--profiling=true', '--secure-port=6443']), 'kube-apiserver')
        self.assertEqual(yaml.safe_load(changed)['spec']['containers'][0]['command'], ['kube-apiserver', '--profiling=false', '--secure-port=6443'])

    def test_ambiguous_flags_are_rejected(self):
        for flags in [['--profiling=true', '--profiling=false'], ['--profiling', 'true'], ['--profiling-extra=x']]:
            with self.assertRaises(RuntimeError):
                h.disable_profiling(self.manifest(flags), 'kube-apiserver')

    def test_wrong_component_is_rejected(self):
        with self.assertRaises(RuntimeError):
            h.disable_profiling(self.manifest(), 'kube-scheduler')

    def test_rollback_refuses_replaced_node_without_api(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'backup.json').write_text(json.dumps({'identities': {'node': 'original'}, 'files': []}))
            with patch.object(h, 'node_identity', return_value='replacement'), patch.object(h, 'kube', side_effect=AssertionError('API must not be called')), patch.object(h, 'atomic_write') as write:
                with self.assertRaises(RuntimeError):
                    h.restore(root)
                write.assert_not_called()

    def test_rollback_refuses_corrupt_backup_before_writes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'original').write_bytes(b'corrupted')
            (root / 'backup.json').write_text(json.dumps({'identities': {'node': 'same'}, 'files': [{'backup': 'original', 'sha256': h.digest(b'expected')}]}))
            with patch.object(h, 'node_identity', return_value='same'), patch.object(h, 'kube', side_effect=AssertionError('API must not be called')), patch.object(h, 'atomic_write') as write:
                with self.assertRaises(RuntimeError):
                    h.restore(root)
                write.assert_not_called()

    def test_rollback_restores_bytes_and_modes_without_api(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            old, changed = b'original manifest', b'profiling disabled manifest'
            (root / 'original').write_bytes(old)
            item = {'node': 'same-node', 'path': '/etc/kubernetes/manifests/kube-scheduler.yaml',
                    'backup': 'original', 'sha256': h.digest(old), 'desiredSha256': h.digest(changed), 'mode': '600'}
            (root / 'backup.json').write_text(json.dumps({'identities': {'same-node': 'same-id'}, 'files': [item]}))
            with patch.object(h, 'node_identity', return_value='same-id'), patch.object(h, 'file_info', return_value=({'sha256': h.digest(changed)}, changed)), patch.object(h, 'kube', side_effect=AssertionError('API must not be called')), patch.object(h, 'atomic_write') as write, patch.object(h, 'docker') as docker:
                h.restore(root)
                write.assert_called_once_with('same-node', item['path'], old, '600')
                docker.assert_called_once_with('same-node', 'chmod', '600', item['path'])


if __name__ == '__main__':
    unittest.main()
