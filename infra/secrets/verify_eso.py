#!/usr/bin/env python3
"""CLOUD-US4 read-only proof. Default plan is offline; never applies or destroys."""
import base64
import hmac
import json
from pathlib import Path
import subprocess
import sys

import initialize as core  # ACCOUNT and KEY_ID are known only at run time (backend.hcl, preflight)
from initialize import (REGION, APPLICATION, EXPECTED_ARNS, clients,
                        preflight, require, unique_json, InitializationError, QuietParser)

ROOT=Path(__file__).resolve().parents[2]
MANIFEST=ROOT/'infra/gitops/platform/secrets-validation/injection-job.yaml'
NAME='cloud-us4-validation'
JOB='cloud-us4-injection-check'


def persistent_snapshot(states):
    return {'account':core.ACCOUNT,'region':REGION,'kmsKeyId':core.KEY_ID,
            'secrets':{name:{'arn':EXPECTED_ARNS[name],
                             'versions':[[version,list(stages)] for version,stages in versions]}
                       for name,versions in states.items()}}


def compare_snapshot(current, baseline):
    require(current==baseline,'Persistent ARN/key/version metadata changed; stop and review without writes.')


class Kubectl:
    def __init__(self,path,context):
        self.prefix=['kubectl','--kubeconfig',str(path),'--context',context]

    def run(self,*args):
        # Responses can contain Secret data. They stay in this process's memory.
        result=subprocess.run([*self.prefix,*args],capture_output=True,text=True,timeout=45)
        require(result.returncode==0,'Kubernetes read failed; raw response suppressed.')
        return result.stdout

    def get(self,kind,name):
        return json.loads(self.run('-n','tiko','get',kind,name,'-o','json'))

    def compare_pod(self,expected):
        # TLS attach stream only: no value in argv, environment, files or log output.
        result=subprocess.run([*self.prefix,'-n','tiko','attach','job/'+JOB,
                               '--container=check','--stdin=true','--tty=false','--quiet=true',
                               '--pod-running-timeout=60s'],
                              input=expected+b'\n',capture_output=True,timeout=90)
        require(result.returncode==0 and result.stdout.strip()==b'CLOUD_US4_INJECTION_OK',
                'Pod/source equality check failed; raw output suppressed. Review before a new Job.')


def verify(sm,kube,snapshot,expected_container):
    external=kube.get('externalsecret',NAME)
    mappings=[(item['secretKey'],item['remoteRef']['key'],item['remoteRef']['property'])
              for item in external['spec']['data']]
    require(mappings==[('TIKO_CONTEXT_KEY',APPLICATION,'TIKO_CONTEXT_KEY')],
            'Validation ExternalSecret mapping differs from the reviewed one-property mapping.')
    require(external['spec']['target']['name']==NAME and
            external['spec']['secretStoreRef']=={'kind':'ClusterSecretStore','name':'aws-secrets-manager'},
            'Validation Secret target/store changed.')
    require(any(c.get('type')=='Ready' and c.get('status')=='True'
                for c in external.get('status',{}).get('conditions',[])),
            'Validation ExternalSecret is not Ready.')
    store=kube.get('clustersecretstore','aws-secrets-manager')
    require(any(c.get('type')=='Ready' and c.get('status')=='True'
                for c in store.get('status',{}).get('conditions',[])), 'Store is not Ready.')
    secret=kube.get('secret',NAME)
    require(set(secret.get('data',{}))=={'TIKO_CONTEXT_KEY'},'Unexpected validation Secret schema.')
    value=base64.b64decode(secret['data']['TIKO_CONTEXT_KEY'],validate=True)
    source=sm.get_secret_value(SecretId=EXPECTED_ARNS[APPLICATION],VersionStage='AWSCURRENT')
    key=unique_json(source['SecretString'])['TIKO_CONTEXT_KEY'].encode()
    require(len(key)==64 and all(c in b'0123456789abcdef' for c in key),
            'Unexpected context-key format; values suppressed.')
    require(hmac.compare_digest(value,key),'AWS/Kubernetes value comparison failed; values suppressed.')
    require([[source['VersionId'],['AWSCURRENT']]]==snapshot['secrets'][APPLICATION]['versions'],
            'Application version changed during verification.')
    job=kube.get('job',JOB)
    pod=job['spec']['template']['spec']
    require(pod.get('serviceAccountName')==NAME and pod.get('automountServiceAccountToken') is False,
            'Validation pod identity differs from the reviewed unprivileged identity.')
    container=pod['containers'][0]
    for field in ('image','command','args'):
        require(container[field]==expected_container[field], 'Validation command/image/injection changed.')
    require(container.get('stdin') is True and container.get('stdinOnce') is True and
            container.get('tty',False) is False,
            'Validation input must be a one-shot, non-TTY stream.')
    env=container.get('env',[])
    require(len(env)==1 and env[0]['name']=='TIKO_CONTEXT_KEY' and
            env[0].get('valueFrom',{}).get('secretKeyRef',{}).get('name')==NAME and
            env[0].get('valueFrom',{}).get('secretKeyRef',{}).get('key')=='TIKO_CONTEXT_KEY' and
            'value' not in env[0], 'Validation injection reference changed.')
    require(job.get('status',{}).get('succeeded',0)==0 and not job.get('status',{}).get('failed'),
            'Direct pod equality needs a fresh running Job; do not infer a repeat proof from old logs.')
    kube.compare_pod(key)
    kube.run('-n','tiko','wait','--for=condition=complete','job/'+JOB,'--timeout=45s')
    require(kube.get('job',JOB).get('status',{}).get('succeeded')==1,
            'Injection Job did not complete successfully.')
    require(kube.run('-n','tiko','logs','job/'+JOB).strip()=='CLOUD_US4_INJECTION_OK',
            'Unexpected validation log output; raw content suppressed.')
    return {'scope':'dedicated validation pod only; nine actual services not proven',
            'persistent':snapshot,'sourceVersionId':source['VersionId'],
            'kubernetesSecretUid':secret['metadata']['uid'],
            'sourceEqualsKubernetes':True,'sourceEqualsPod':True,'podInjectionSucceeded':True,
            'valuesAndValueHashesEmitted':False,'writes':0}


def main(argv=None):
    parser=QuietParser(description=__doc__)
    parser.add_argument('action',nargs='?',choices=('plan','snapshot','verify'),default='plan')
    parser.add_argument('--kubeconfig',type=Path)
    parser.add_argument('--context')
    parser.add_argument('--baseline',type=Path,help='Earlier metadata-only snapshot JSON')
    parser.add_argument('--confirm-read-verification',action='store_true')
    options=parser.parse_args(argv)
    if options.action=='plan':
        print(json.dumps({'awsCalls':0,'writes':0,'steps':['snapshot persistent metadata',
                          'approve minimal network/platform/ESO plans','sync one context property',
                          'verify exact equality and dedicated pod injection',
                          'approve temporary teardown','compare persistent metadata',
                          'approve reconstruction; repeat new pod proof'],
                          'excluded':['RDS','full app','Stripe','SMTP','external broker'],
                          'actualNineServiceRuntimeEvidence':'separate final check; not replaced by probe'}))
        return 0
    require(options.confirm_read_verification,'Explicit read-verification confirmation is required.')
    # Reuse exact resource/account/key/rotation/metadata checks; never initialize.
    sts,kms,sm=clients('tiko')
    snapshot=persistent_snapshot(preflight(sts,kms,sm))
    if options.baseline:
        compare_snapshot(snapshot,json.loads(options.baseline.read_text(encoding='utf-8-sig')))
    if options.action=='snapshot':
        print(json.dumps(snapshot,sort_keys=True))
        return 0
    require(options.kubeconfig is not None and bool(options.context),'An isolated kubeconfig/context is required.')
    kube=Kubectl(options.kubeconfig,options.context)
    import boto3
    from botocore.config import Config
    eks=boto3.Session(profile_name='tiko',region_name=REGION).client('eks',
        config=Config(ignore_configured_endpoint_urls=True),endpoint_url=f'https://eks.{REGION}.amazonaws.com')
    endpoint=eks.describe_cluster(name='tiko')['cluster']['endpoint']
    configured=kube.run('config','view','--minify','-o','jsonpath={.clusters[0].cluster.server}').strip()
    require(configured==endpoint,'Kubeconfig does not point to the intended TIKO EKS cluster.')
    import yaml
    expected=yaml.safe_load(MANIFEST.read_text(encoding='utf-8'))['spec']['template']['spec']['containers'][0]
    print(json.dumps(verify(sm,kube,snapshot,expected)))
    return 0


def entrypoint(argv=None):
    try:
        return main(argv)
    except InitializationError as error:
        print(str(error),file=sys.stderr)
    except (Exception,KeyboardInterrupt):
        print('Read-only proof stopped; sensitive responses suppressed. No mutation attempted.',file=sys.stderr)
    return 1


if __name__=='__main__':
    sys.exit(entrypoint())
