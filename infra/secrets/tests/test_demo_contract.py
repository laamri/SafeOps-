import importlib.util
import json
from pathlib import Path
import subprocess
from types import SimpleNamespace
import unittest
import yaml

ROOT=Path(__file__).resolve().parents[3]
APP=ROOT/'infra/gitops/apps/tiko'

def render(path):
    result=subprocess.run(['kubectl','kustomize',str(path)],capture_output=True,text=True,check=True)
    return [d for d in yaml.safe_load_all(result.stdout) if d]

def find(docs,kind,name):
    return next(d for d in docs if d['kind']==kind and d['metadata']['name']==name)

def environment(workload):
    return {e['name']:e for e in workload['spec']['template']['spec']['containers'][0].get('env',[])}

class DemoContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.prod=render(APP/'overlays/prod')
        cls.demo=render(APP/'overlays/eks-demo')
        cls.job=render(ROOT/'infra/gitops/platform/db-setup')
        spec=importlib.util.spec_from_file_location('initializer_contract',ROOT/'infra/secrets/initialize.py')
        cls.init=importlib.util.module_from_spec(spec);spec.loader.exec_module(cls.init)

    def test_demo_reuses_the_same_nineteen_bindings_and_has_no_plaintext_secret(self):
        source=find(self.prod,'ExternalSecret','tiko-secrets')['spec']['data']
        self.assertEqual(source,find(self.demo,'ExternalSecret','tiko-secrets')['spec']['data'])
        # DB_HOST (RDS address) replaces RABBITMQ_USER: the broker user is fixed to tiko in the manifests
        self.assertEqual(len(source),19)
        self.assertFalse(any(d['kind']=='Secret' for d in self.demo))
        required=set()
        def visit(value):
            if isinstance(value,dict):
                ref=value.get('secretKeyRef',{})
                if ref.get('name')=='tiko-secrets': required.add(ref['key'])
                for child in value.values():visit(child)
            elif isinstance(value,list):
                for child in value:visit(child)
        visit(self.demo)
        self.assertEqual(required,{e['secretKey'] for e in source})

    def test_all_thirty_five_properties_and_optional_empty_strings_are_preserved(self):
        i=self.init
        options=SimpleNamespace(payments='disabled',mail='disabled',broker='in-cluster')
        payloads=i.new_payloads(options)
        for name,payload in payloads.items():i.validate_payload(name,payload,options)
        self.assertEqual(sum(len(v) for v in payloads.values())+4*len(i.DB_PROPERTIES),35)
        for key in ('STRIPE_SECRET_KEY','STRIPE_WEBHOOK_SECRET'):
            self.assertIn(key,json.loads(json.dumps(payloads[i.APPLICATION])))
            self.assertEqual(payloads[i.APPLICATION][key],'')
        self.assertTrue(all(value=='' for value in payloads[i.SMTP].values()))
        self.assertTrue(all(e['remoteRef']['property'] for e in find(self.demo,'ExternalSecret','tiko-secrets')['spec']['data']))

    def test_disabled_smtp_and_fake_payments_do_not_change_production_modes(self):
        demo=find(self.demo,'ConfigMap','tiko-config')['data']
        prod=find(self.prod,'ConfigMap','tiko-config')['data']
        self.assertEqual(demo['PLATFORM_PAYMENTS_PROVIDER'],'fake')
        self.assertEqual((demo['TIKO_SMTP_HOST'],demo['TIKO_MAIL_FROM']),('',''))
        self.assertEqual(environment(find(self.demo,'Deployment','organization-service'))['PLATFORM_EMAIL_SIMULATED']['value'],'true')
        self.assertEqual(prod['PLATFORM_PAYMENTS_PROVIDER'],'stripe')
        self.assertEqual(prod['TIKO_SMTP_AUTH'],'true')
        self.assertEqual(environment(find(self.prod,'Deployment','organization-service'))['PLATFORM_EMAIL_SIMULATED']['value'],'false')

    def test_internal_broker_uses_matching_user_and_transport(self):
        broker=find(self.demo,'StatefulSet','rabbitmq')
        settings=find(self.demo,'ConfigMap','tiko-config')['data']
        self.assertEqual(settings['RABBITMQ_HOST'],'rabbitmq')
        self.assertEqual(settings['RABBITMQ_PORT'],'5672')
        self.assertEqual(environment(broker)['RABBITMQ_DEFAULT_USER']['value'],'tiko')
        self.assertFalse(broker['spec']['template']['spec']['automountServiceAccountToken'])
        for service in ('queue-service','appointment-service','notification-service'):
            self.assertEqual(environment(find(self.demo,'Deployment',service))['SPRING_RABBITMQ_SSL_ENABLED']['value'],'false')
            # prod uses the same in-cluster broker (no Amazon MQ): no TLS switch on either side
            self.assertNotIn('SPRING_RABBITMQ_SSL_ENABLED',environment(find(self.prod,'Deployment',service)))

    def test_all_cloud_database_consumers_verify_the_ca_and_hostname(self):
        for docs in (self.prod,self.demo):
            ca=next(d for d in docs if d['kind']=='ConfigMap' and d['metadata']['name'].startswith('rds-ca-'))
            self.assertNotIn('PRIVATE KEY',ca['data']['eu-north-1-bundle.pem'])
            for name in ('organization-service','queue-service','appointment-service','keycloak'):
                # the JDBC URL is built in each Deployment from DB_HOST (tiko-secrets)
                env=environment(find(docs,'Deployment',name))
                url=env['KC_DB_URL' if name=='keycloak' else 'SPRING_DATASOURCE_URL']['value']
                self.assertIn('$(DB_HOST)',url)
                self.assertIn('sslmode=verify-full&sslrootcert=/etc/tiko/rds/',url)
                pod=find(docs,'Deployment',name)['spec']['template']['spec']
                mount=next(v for v in pod['volumes'] if v['name']=='rds-ca')
                self.assertEqual(mount['configMap']['name'],ca['metadata']['name'])
        env=environment(find(self.job,'Job','db-setup'))
        self.assertEqual(env['PGSSLMODE']['value'],'verify-full')
        self.assertTrue(env['PGSSLROOTCERT']['value'].endswith('eu-north-1-bundle.pem'))

    def test_no_email_verification_bypass_is_introduced_for_demo(self):
        script=(APP/'base/keycloak/scripts/keycloak-bootstrap.sh').read_text()
        self.assertIn('"verifyEmail":true',script)
        gateway=ROOT/'backend/api-gateway/src/main/java/ma/ensa/apigateway/auth/web/JwtAuthenticationFilter.java'
        self.assertIn('EMAIL_UNVERIFIED',gateway.read_text())
