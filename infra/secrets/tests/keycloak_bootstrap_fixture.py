"""Networkless test of the real cloud shell script; only ephemeral test values."""
import json
import os
from pathlib import Path
import secrets
import subprocess

WORK = Path('/work')
BIN = WORK/'bin'
BIN.mkdir()
HOME = WORK/'bootstrap'
HOME.mkdir()
values = [secrets.token_hex(32) for _ in range(4)]
state = {'realm': None, 'clients': {}, 'mappers': {}, 'roles': [], 'password': values[0]}
STATE = WORK/'server.json'
STATE.write_text(json.dumps(state))
stub = r'''#!/usr/bin/python3
import json,os,sys
from pathlib import Path
p=Path('/work/server.json'); state=json.loads(p.read_text()); args=sys.argv[1:]
with open('/work/arguments.jsonl','a') as f: f.write(json.dumps(args)+'\n')
assert '--no-config' in args and '--config' not in args and '--password' not in args
assert os.environ['KC_CLI_PASSWORD']==state['password']
def option(key): return args[args.index(key)+1]
operation,path=args[:2]
payload=json.load(sys.stdin) if '-f' in args else None
def finish(value=None):
 p.write_text(json.dumps(state))
 if value is not None: print(json.dumps(value))
 raise SystemExit(0)
if path=='serverinfo': finish({})
if path=='realms' and operation=='create': state['realm']=payload; finish()
if path.startswith('realms/'):
 if state['realm'] is None: raise SystemExit(1)
 if operation=='update': state['realm'].update(payload)
 finish(state['realm'] if operation=='get' else None)
if operation=='get' and path=='clients':
 client_id=option('-q').split('=',1)[1]
 print(client_id if client_id in state['clients'] else '')
 finish()
if path=='clients' and operation=='create': state['clients'][payload['clientId']]=payload; finish()
if operation=='add-roles':
 role=option('--rolename')
 if role not in state['roles']: state['roles'].append(role)
 finish()
client_id=path.split('/')[1]
if path.endswith('/client-secret'): finish({'value':state['clients'][client_id]['secret']})
if 'protocol-mappers/models' in path:
 if operation=='get':
  print('\n'.join(state['mappers'].get(client_id,[]))); finish()
 state['mappers'].setdefault(client_id,[]).append(payload['name']); finish()
if operation=='update':
 if os.environ.get('FAIL_KCADM'):
  print(state['password']+payload.get('secret',''),file=sys.stderr); raise SystemExit(1)
 state['clients'][client_id].update(payload); finish()
raise SystemExit(1)
'''
executable = BIN/'kcadm'
executable.write_text(stub)
executable.chmod(0o700)
env = dict(os.environ, KC_ADMIN='tiko-bootstrap', KC_ADMIN_PASSWORD=values[0],
           BACKEND_CLIENT_SECRET=values[1], PLATFORM_CLIENT_SECRET=values[2],
           TIKO_SMTP_USER='', TIKO_SMTP_PASSWORD='', TIKO_SMTP_HOST='', TIKO_MAIL_FROM='',
           KCADM=str(executable), HOME=str(HOME), TMPDIR=str(HOME),
           OUT_DIR=str(HOME/'must-not-exist'), PLATFORM_OUT_DIR=str(HOME/'must-not-exist-2'))
script='/repo/infra/gitops/apps/tiko/base/keycloak/scripts/keycloak-bootstrap.sh'
logs=[]
def run(extra=None, expected=True):
    result=subprocess.run(['bash', script], env=dict(env, **(extra or {})), cwd=HOME,
                          capture_output=True,text=True,timeout=40)
    logs.append(result.stdout+result.stderr)
    assert (result.returncode==0)==expected, 'Bootstrap status incorrect; raw output suppressed'

run()
first=json.loads(STATE.read_text())
assert first['clients']['tiko-backend']['secret']==values[1]
assert first['clients']['tiko-platform']['secret']==values[2]
assert first['clients']['frontend']['publicClient'] is True
assert set(first['roles'])=={'view-users','manage-users','query-groups','view-clients','manage-clients'}
assert first['realm']['adminEventsDetailsEnabled'] is False
run()
assert json.loads(STATE.read_text())==first
print('PASS realm/client bootstrap and retaining rerun, with unchanged role boundaries')

smtp=values[3]+'"+\\/'
run({'TIKO_SMTP_HOST':'smtp.fixture','TIKO_MAIL_FROM':'fixture@example.invalid',
     'TIKO_SMTP_PASSWORD':smtp,'TIKO_SMTP_USER':'smtp-fixture'})
assert json.loads(STATE.read_text())['realm']['smtpServer']['password']==smtp
run()
assert json.loads(STATE.read_text())['realm']['smtpServer']=={}
print('PASS SMTP JSON stdin escaping and explicit disabled-mail cleanup')

run({'FAIL_KCADM':'1'}, expected=False)
arguments=(WORK/'arguments.jsonl').read_text()
assert all(value not in arguments and value not in ''.join(logs) for value in values)
assert smtp not in arguments and smtp not in ''.join(logs)
assert not list(HOME.iterdir()), 'Cloud bootstrap must not create plaintext/cache files'
print('PASS no credentials in argv/output/errors and no bootstrap files')
