from pathlib import Path
import shutil
import subprocess
import unittest


class KeycloakBootstrapTests(unittest.TestCase):
    def test_real_shell_uses_stdin_and_memory_only_authentication(self):
        root=Path(__file__).resolve().parents[3]
        image='tiko-cloud-us4-db-fixture:local'
        if not shutil.which('docker') or subprocess.run(['docker','image','inspect',image],capture_output=True).returncode:
            self.skipTest('Build infra/secrets/tests/fixtures/Dockerfile before this test')
        result=subprocess.run(['docker','run','--rm','--network=none','--read-only','--user=1000:1000',
                               '--cap-drop=ALL','--security-opt=no-new-privileges',
                               '--tmpfs','/work:rw,exec,mode=0700,uid=1000,gid=1000',
                               '--mount','type=bind,source='+str(root)+',target=/repo,readonly',image,
                               'python3','/repo/infra/secrets/tests/keycloak_bootstrap_fixture.py'],
                              capture_output=True,text=True,timeout=120)
        self.assertTrue(result.returncode==0, 'Keycloak fixture failed; sensitive test-only output suppressed')
        self.assertEqual(result.stdout.count('PASS '),3)
