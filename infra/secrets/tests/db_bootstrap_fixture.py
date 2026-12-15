"""Execute the real bootstrap shell scripts against a local, networkless AWS fake.

Only random test fixtures exist, on container tmpfs. Never print payloads on failure.
"""
import copy
import json
import os
import re
from pathlib import Path
import secrets
import subprocess
import sys

WORK = Path('/work')
SCRIPTS = Path('/repo/infra/gitops/platform/db-setup/scripts')
BIN = WORK / 'bin'
BIN.mkdir(exist_ok=True)
FIXTURE = WORK / 'fixture.json'
ARGS = WORK / 'arguments.jsonl'
NAMES = ['platform', 'queue', 'appointments', 'keycloak']

AWS = r'''#!/usr/bin/python3
import json,sys
from pathlib import Path
p=Path('/work/fixture.json'); s=json.loads(p.read_text()); args=sys.argv[1:]
with open('/work/arguments.jsonl','a') as f: f.write(json.dumps(args)+'\n')
def arg(name): return args[args.index(name)+1]
def save(): p.write_text(json.dumps(s))
if args[:2]==['rds','describe-db-instances']:
 print(json.dumps({'Endpoint':{'Address':s['host'],'Port':5432},'MasterUserSecret':{'SecretArn':'master-fixture'}})); sys.exit(0)
name=arg('--secret-id')
if name=='master-fixture': print(json.dumps(s['master'])); sys.exit(0)
key=name.rsplit('/',1)[-1]
if key not in s['values'] or s.get('deny'):
 print('unit-test-sensitive-error-'+s['master']['password'],file=sys.stderr); sys.exit(1)
value=s['values'][key]
op=args[1]
if op=='describe-secret': print(json.dumps({'ARN':'fixture/'+key}))
elif op=='list-secret-version-ids':
 stages=[] if s.get('unlabeled') else ['AWSCURRENT']
 print('{}' if s.get('malformed_list') else json.dumps({'Versions':[] if value is None else [{'VersionId':'fixture-'+str(s['writes']),'VersionStages':stages}]}))
elif op=='get-secret-value': print(json.dumps(value))
elif op=='put-secret-value':
 path=arg('--secret-string'); assert path.startswith('file://')
 s['values'][key]=json.loads(Path(path[7:]).read_text()); s['writes']+=1; save(); print('{}')
else: raise SystemExit(1)
'''
JQ = r'''#!/usr/bin/python3
import os,sys,json
with open('/work/arguments.jsonl','a') as f: f.write(json.dumps(sys.argv[1:])+'\n')
os.execv('/usr/bin/jq',['jq',*sys.argv[1:]])
'''
PSQL = r'''#!/usr/bin/python3
import json,os,sys
from pathlib import Path
s=json.loads(Path('/work/fixture.json').read_text())
with open('/work/arguments.jsonl','a') as f: f.write(json.dumps(sys.argv[1:])+'\n')
if os.environ.get('TEST_PSQL_FAIL'):
 print(os.environ.get('PGPASSWORD','')+os.environ.get('APP_DB_PASSWORD',''),file=sys.stderr); sys.exit(1)
if 'APP_DB_USER' in os.environ:
 sql=sys.stdin.read()
 assert 'Unsafe credential bootstrap logging configuration' in sql
 assert sql.index("current_setting('log_statement')") < sql.index('ALTER ROLE')
 assert os.environ['PGSSLMODE']=='verify-full'
 assert Path(os.environ['PGSSLROOTCERT']).is_file()
 key=next(k for k,v in s['values'].items() if v['username']==os.environ['APP_DB_USER'])
 assert s['values'][key]['password']==os.environ['APP_DB_PASSWORD']
 assert s['master']['password']==os.environ['PGPASSWORD']
with open('/work/psql-checked','a') as f: f.write('checked\n')
'''
for name, source in [('aws', AWS), ('jq', JQ), ('psql', PSQL)]:
    path = BIN / name
    path.write_text(source)
    path.chmod(0o700)

environment = dict(os.environ, PATH=str(BIN)+':'+os.environ['PATH'], DB_INSTANCE='fixture',
                   PGSSLMODE='verify-full', PGSSLROOTCERT='/repo/infra/gitops/platform/rds-ca/eu-north-1-bundle.pem',
                   SECRET_PREFIX='tiko/db', DATABASES='platform:platform:platform queue:tiko:tiko '
                   'appointments:appointments:appointments keycloak:keycloak:keycloak')
state = {'host':'old-endpoint.fixture', 'master':{'username':'master-fixture', 'password':secrets.token_hex(32)},
         'values':dict.fromkeys(NAMES), 'writes':0}
FIXTURE.write_text(json.dumps(state))
outputs = []
probe = subprocess.run(['aws', 'rds', 'describe-db-instances'], env=environment, capture_output=True, text=True)
assert probe.returncode == 0, 'AWS fixture error classes: ' + ','.join(re.findall(r'\w*Error', probe.stderr))


def run(script='fetch-logins.sh', succeeds=True, extra=None):
    result = subprocess.run(['bash', str(SCRIPTS/script)], env=dict(environment, **(extra or {})),
                            capture_output=True, text=True, timeout=30)
    outputs.append(result.stdout + result.stderr)
    assert (result.returncode == 0) == succeeds, 'Unexpected bootstrap exit status; locations: ' + ','.join(
        re.findall(r'line [0-9]+', result.stderr))


def load():
    return json.loads(FIXTURE.read_text())


def save(value):
    FIXTURE.write_text(json.dumps(value))


run()
first = load()
passwords = [v['password'] for v in first['values'].values()]
assert first['writes'] == 4 and len(set(passwords)) == 4
assert all(set(v)=={'engine','host','port','dbname','username','password'} for v in first['values'].values())
assert all(len(p)==64 for p in passwords)
run('create-databases.sh')
assert len((WORK/'psql-checked').read_text().splitlines()) == 5
print('PASS first-run: four independent passwords, handoff to psql matches stored values')

run()
assert first == load()
print('PASS rerun: no new versions and no password changes')

changed = load()
changed['host'] = 'reconstructed-endpoint.fixture'
save(changed)
run()
reconstructed = load()
assert reconstructed['writes'] == 8
assert passwords == [v['password'] for v in reconstructed['values'].values()]
assert all(v['host']=='reconstructed-endpoint.fixture' for v in reconstructed['values'].values())
run('create-databases.sh')
print('PASS reconstruction: metadata refreshed, all passwords reused by psql')

for property_name, bad in [('password',''),('password',None),('username','unexpected-user')]:
    malformed=copy.deepcopy(reconstructed)
    malformed['values']['platform'][property_name]=bad
    save(malformed)
    run(succeeds=False)
    assert load()['writes']==8
print('PASS malformed existing credentials: no regeneration or writes')

for field in ['deny', 'unlabeled', 'malformed_list']:
    broken=copy.deepcopy(reconstructed); broken[field]=True; save(broken)
    run(succeeds=False)
    assert load()['writes']==8
print('PASS denied access, orphaned versions and malformed metadata: fail closed')

special=copy.deepcopy(reconstructed)
special['values']['platform']['password']=secrets.token_hex(32)+' \'"$HOME'
save(special)
run()
run('create-databases.sh')
assert load()['values']['platform']['password']==special['values']['platform']['password']
run('create-databases.sh', succeeds=False, extra={'TEST_PSQL_FAIL':'1'})
arguments=ARGS.read_text()
rendered='\n'.join(outputs)
all_passwords=passwords+[state['master']['password'],special['values']['platform']['password']]
assert all(value not in arguments and value not in rendered for value in all_passwords)
assert not (WORK/'login.json').exists()
print('PASS output and argument capture: no fixture credentials, even on failed SQL or quoted inputs')
