"""Only the new CLOUD-US4 proof/configuration is tested; no AWS or cluster calls."""
import base64
import contextlib
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import yaml

ROOT=Path(__file__).resolve().parents[3]
sys.path.insert(0,str(ROOT/'infra/secrets'))
spec=importlib.util.spec_from_file_location('proof',ROOT/'infra/secrets/verify_eso.py')
proof=importlib.util.module_from_spec(spec);spec.loader.exec_module(proof)
FOLDER=ROOT/'infra/gitops/platform/secrets-validation'
EXPECTED=yaml.safe_load((FOLDER/'injection-job.yaml').read_text())['spec']['template']['spec']['containers'][0]


class Kube:
    def __init__(self):
        self.secret={'data':{'TIKO_CONTEXT_KEY':base64.b64encode(b'a'*64).decode()},'metadata':{'uid':'fixture-uid'}}
        self.job=yaml.safe_load((FOLDER/'injection-job.yaml').read_text());self.job['status']={}
        self.pod_value=b'a'*64
        self.external=yaml.safe_load((FOLDER/'external-secret.yaml').read_text())
        self.external['status']={'conditions':[{'type':'Ready','status':'True'}]}
        self.external['spec']['data'][0]['remoteRef']['decodingStrategy']='None'  # API default
    def get(self,kind,name):
        if kind=='secret':return self.secret
        if kind=='job':return self.job
        if kind=='externalsecret':return self.external
        return {'status':{'conditions':[{'type':'Ready','status':'True'}]}}
    def run(self,*args):return 'CLOUD_US4_INJECTION_OK\n'
    def compare_pod(self,expected):
        proof.require(expected==self.pod_value,'Pod/source equality check failed; values suppressed.')
        self.job['status']={'succeeded':1}


class SM:
    def get_secret_value(self,**kwargs):
        return {'VersionId':'fixture-version','SecretString':json.dumps({'TIKO_CONTEXT_KEY':'a'*64})}


class MinimalValidationTests(unittest.TestCase):
    def setUp(self):
        self.snapshot=proof.persistent_snapshot({name:(('fixture-version',('AWSCURRENT',)),)
                                               if name==proof.APPLICATION else ()
                                               for name in proof.EXPECTED_ARNS})

    def test_default_plan_never_contacts_aws_or_kubernetes(self):
        with patch.object(proof,'clients',side_effect=AssertionError('AWS forbidden')),contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(proof.entrypoint([]),0)

    def test_manifest_only_contains_validation_resources_and_one_property(self):
        result=subprocess.run(['kubectl','kustomize',str(FOLDER)],capture_output=True,text=True,check=True)
        docs=list(yaml.safe_load_all(result.stdout))
        self.assertEqual({d['kind'] for d in docs},{'Namespace','ServiceAccount','NetworkPolicy','ExternalSecret','Job'})
        self.assertFalse(any(d['kind'] in ('Deployment','StatefulSet','Secret','Ingress','PersistentVolumeClaim') for d in docs))
        pod=next(d for d in docs if d['kind']=='Job')['spec']['template']['spec']
        self.assertFalse(pod['automountServiceAccountToken'])
        self.assertEqual(pod['serviceAccountName'],proof.NAME)
        policy=next(d for d in docs if d['kind']=='NetworkPolicy')
        self.assertNotIn('egress',policy['spec'])
        self.assertIn('@sha256:',pod['containers'][0]['image'])

    def test_snapshot_is_metadata_only_and_detects_version_change(self):
        self.assertNotIn('TIKO_CONTEXT_KEY',json.dumps(self.snapshot))
        proof.compare_snapshot(self.snapshot,copy.deepcopy(self.snapshot))
        changed=copy.deepcopy(self.snapshot);changed['secrets'][proof.APPLICATION]['versions']=[]
        with self.assertRaises(proof.InitializationError):proof.compare_snapshot(changed,self.snapshot)

    def test_exact_value_comparison_emits_only_boolean_proof(self):
        result=proof.verify(SM(),Kube(),self.snapshot,EXPECTED)
        self.assertTrue(result['sourceEqualsKubernetes'] and result['sourceEqualsPod'] and result['podInjectionSucceeded'])
        self.assertNotIn('a'*64,json.dumps(result))
        self.assertIn('nine actual services not proven',result['scope'])

    def test_different_value_or_mapping_fails_without_disclosure(self):
        for changed in ('value','mapping','job','pod','completed'):
            kube=Kube()
            if changed=='value':kube.secret['data']['TIKO_CONTEXT_KEY']=base64.b64encode(b'b'*64).decode()
            elif changed=='mapping':kube.external['spec']['data'][0]['remoteRef']['property']='WRONG'
            elif changed=='pod':kube.pod_value=b'b'*64
            elif changed=='completed':kube.job['status']={'succeeded':1}
            else:kube.job['spec']['template']['spec']['containers'][0]['env'][0]['value']='forbidden-inline'
            with self.subTest(changed=changed),self.assertRaises(proof.InitializationError):
                proof.verify(SM(),kube,self.snapshot,EXPECTED)

    def test_probe_rejects_missing_or_malformed_value_and_never_prints_it(self):
        bash=r'C:\Program Files\Git\bin\bash.exe' if os.name=='nt' else 'sh'
        script=EXPECTED['args'][0]
        for value,success in [('a'*64,True),('',False),('x'*64,False)]:
            result=subprocess.run([bash,'-ec',script],input=(value+'\n').encode(),env=dict(os.environ,TIKO_CONTEXT_KEY=value),capture_output=True)
            self.assertEqual(result.returncode==0,success)
            if value:self.assertNotIn(value.encode(),result.stdout+result.stderr)
        result=subprocess.run([bash,'-ec',script],input=b'b'*64+b'\n',env=dict(os.environ,TIKO_CONTEXT_KEY='a'*64),capture_output=True)
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(result.stdout+result.stderr,b'')

    def test_pod_value_uses_only_non_tty_stdin_and_fixed_response(self):
        kube=proof.Kubectl(Path('fixture-kubeconfig'),'fixture-context')
        with patch.object(proof.subprocess,'run',return_value=SimpleNamespace(returncode=0,stdout=b'CLOUD_US4_INJECTION_OK\n',stderr=b'')) as call:
            kube.compare_pod(b'a'*64)
        self.assertNotIn('a'*64,' '.join(call.call_args.args[0]))
        self.assertEqual(call.call_args.kwargs['input'],b'a'*64+b'\n')
        self.assertIn('--tty=false',call.call_args.args[0])
        with patch.object(proof.subprocess,'run',return_value=SimpleNamespace(returncode=1,stdout=b'fixture-sensitive-response',stderr=b'fixture-sensitive-response')):
            with self.assertRaisesRegex(proof.InitializationError,'raw output suppressed'):
                kube.compare_pod(b'a'*64)

    def test_raw_sensitive_read_errors_are_suppressed(self):
        errors=io.StringIO()
        with patch.object(proof,'main',side_effect=RuntimeError('fixture-sensitive-response')),contextlib.redirect_stderr(errors):
            self.assertEqual(proof.entrypoint([]),1)
        self.assertNotIn('fixture-sensitive-response',errors.getvalue())
