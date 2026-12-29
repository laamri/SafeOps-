import json
from pathlib import Path
import shutil
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[3]
IMAGE = 'tiko-cloud-us4-db-fixture:local'


class DatabaseBootstrapTests(unittest.TestCase):
    def test_actual_shell_scripts_preserve_passwords_after_endpoint_change(self):
        if not shutil.which('docker'):
            self.skipTest('Docker required for the real Bash/jq fixture')
        available = subprocess.run(['docker', 'image', 'inspect', IMAGE], capture_output=True)
        if available.returncode:
            self.skipTest('Build infra/secrets/tests/fixtures/Dockerfile as ' + IMAGE)
        command = ['docker', 'run', '--rm', '--network=none', '--read-only', '--user=1000:1000',
                   '--cap-drop=ALL', '--security-opt=no-new-privileges',
                   '--tmpfs', '/work:rw,exec,mode=0700,uid=1000,gid=1000',
                   '--mount', 'type=bind,source='+str(ROOT)+',target=/repo,readonly',
                   IMAGE, 'python3', '/repo/infra/secrets/tests/db_bootstrap_fixture.py']
        result = subprocess.run(command, capture_output=True, text=True, timeout=120)
        self.assertTrue(result.returncode == 0, 'Networkless fixture failed; stdout/stderr suppressed (test-only values)')
        self.assertEqual(result.stdout.count('PASS '), 6)


if __name__ == '__main__':
    unittest.main()
