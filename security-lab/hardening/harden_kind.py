"""Limited kind hardening. No cloud calls. Backups and rollback use Docker, not the API."""
import argparse
import copy
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

import yaml

ROOT = Path(__file__).resolve().parents[2]
EVIDENCE = ROOT / 'evidence/kube-bench'
CONTEXT = 'kind-tiko-security-lab'
CONTROL = 'tiko-security-lab-control-plane'
NODES = ['tiko-security-lab-worker', 'tiko-security-lab-worker2', CONTROL]
COMPONENTS = ['kube-scheduler', 'kube-controller-manager', 'kube-apiserver']
IMAGE = 'aquasec/kube-bench@sha256:6ec44f70a156bc2b622a421c6848b280bfd514fd28ae198d8e78ea1c943984ea'
SERVICE = '/etc/systemd/system/kubelet.service.d/10-kubeadm.conf'
CONFIG = '/var/lib/kubelet/config.yaml'


def command(args, data=None, timeout=25):
    p = subprocess.run(args, input=data, capture_output=True, timeout=timeout)
    if p.returncode:
        # Do not echo arguments, input, response bodies or native stderr: they may contain credentials.
        raise RuntimeError(f'{args[0]} {args[1] if len(args) > 1 else ""} failed (exit {p.returncode})')
    return p.stdout


def docker(node, *args, data=None):
    return command(['docker', 'exec', '-i', node, *args], data=data)


def kube(*args, timeout=15):
    return command(['kubectl', '--context', CONTEXT, '--request-timeout=8s', *args], timeout=timeout)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def save(path, obj):
    path.write_text(json.dumps(obj, indent=2) + '\n', encoding='utf-8')


def node_identity(node):
    obj = json.loads(command(['docker', 'inspect', node]))[0]
    if obj['Config']['Labels'].get('io.x-k8s.kind.cluster') != 'tiko-security-lab' or obj['Name'] != '/' + node or not obj['State']['Running']:
        raise RuntimeError('Unexpected kind container identity: ' + node)
    return obj['Id']


def file_info(node, path):
    fields = docker(node, 'stat', '-c', '%F|%a|%u|%g', path).decode().strip().split('|')
    resolved = docker(node, 'readlink', '-f', path).decode().strip()
    if fields[0] != 'regular file' or fields[2:4] != ['0', '0'] or resolved != path:
        raise RuntimeError('Expected root-owned, non-symlink regular file: ' + path)
    if fields[1] not in ('600', '640', '644'):
        raise RuntimeError('Unexpected file mode: ' + path)
    content = docker(node, 'cat', path)
    return {'mode': fields[1], 'uid': 0, 'gid': 0, 'sha256': digest(content)}, content


def properties(node):
    text = docker(node, 'systemctl', 'show', 'kubelet', '-p', 'FragmentPath', '-p', 'DropInPaths', '-p', 'MainPID', '-p', 'ActiveState', '-p', 'ExecMainStartTimestamp', '-p', 'NRestarts').decode()
    result = dict(line.split('=', 1) for line in text.splitlines())
    uid = docker(node, 'ps', '-p', result['MainPID'], '-o', 'uid=').decode().strip()
    args = docker(node, 'ps', '-p', result['MainPID'], '-o', 'args=').decode()
    if uid != '0' or result['ActiveState'] != 'active' or SERVICE not in result['DropInPaths'].split() or '--config=' + CONFIG not in args.split():
        raise RuntimeError('Unexpected kubelet identity or configuration: ' + node)
    return result


def snapshot():
    nodes = json.loads(kube('get', 'nodes', '-o', 'json'))['items']
    if {n['metadata']['name'] for n in nodes} != set(NODES):
        raise RuntimeError('Context does not identify the three expected lab nodes')
    for n in nodes:
        if n['status']['nodeInfo']['kubeletVersion'] != 'v1.35.8' or not n['spec'].get('providerID', '').endswith('/' + n['metadata']['name']):
            raise RuntimeError('Unexpected node version/provider identity')
    pods = json.loads(kube('get', 'pods', '-n', 'tiko', '-o', 'json'))['items']
    pvcs = json.loads(kube('get', 'pvc', '-n', 'tiko', '-o', 'json'))['items']
    seals = json.loads(kube('get', 'sealedsecrets', '-n', 'tiko', '-o', 'json'))['items']
    workloads = json.loads(kube('get', 'deployments,statefulsets,jobs', '-n', 'tiko', '-o', 'json'))['items']
    ready = lambda obj: any(c['type'] == 'Ready' and c['status'] == 'True' for c in obj['status'].get('conditions', []))
    if not all(ready(n) for n in nodes) or sum(ready(p) for p in pods) != 7 or any(p['status']['phase'] not in ('Running', 'Succeeded') for p in pods):
        raise RuntimeError('Cluster/application is not healthy')
    if len(pvcs) != 2 or not all(p['status']['phase'] == 'Bound' for p in pvcs) or len(seals) != 2 or not all(any(c['type'] == 'Synced' and c['status'] == 'True' for c in s['status'].get('conditions', [])) for s in seals):
        raise RuntimeError('Storage/SealedSecret health check failed')
    return {'nodesReady': 3, 'applicationPodsReady': 7,
            'pods': {p['metadata']['name']: {'uid': p['metadata']['uid'], 'restarts': sum(c['restartCount'] for c in p['status'].get('containerStatuses', []))} for p in pods},
            'pvcs': {p['metadata']['name']: {'uid': p['metadata']['uid'], 'phase': p['status']['phase']} for p in pvcs},
            'sealedSecretsSynced': True,
            'workloads': {w['kind'] + '/' + w['metadata']['name']: digest(json.dumps(w['spec'], sort_keys=True).encode()) for w in workloads}}


def disable_profiling(raw, component):
    """Constrained text edit; reject any semantic change outside the selected command."""
    before = yaml.safe_load(raw)
    containers = before['spec']['containers']
    selected = [c for c in containers if c['name'] == component]
    if before.get('kind') != 'Pod' or len(containers) != 1 or len(selected) != 1 or selected[0]['command'][0] != component:
        raise RuntimeError('Unexpected Static Pod structure')
    args = selected[0]['command']
    flags = [a for a in args if a.startswith('--profiling')]
    if any(a not in ('--profiling=true', '--profiling=false') for a in flags) or len(flags) > 1:
        raise RuntimeError('Ambiguous profiling option')
    if flags == ['--profiling=false']:
        return raw
    text = raw.decode('utf-8')
    if flags:
        text, count = re.subn(r'(?m)^(\s*- )--profiling=true\s*$', r'\1--profiling=false', text)
    else:
        text, count = re.subn(r'(?m)^(\s*)- ' + re.escape(component) + r'\s*$', r'\1- ' + component + r'\n\1- --profiling=false', text)
    if count != 1:
        raise RuntimeError('Cannot safely patch command')
    expected = copy.deepcopy(before)
    cmd = expected['spec']['containers'][0]['command']
    if flags:
        cmd[cmd.index('--profiling=true')] = '--profiling=false'
    else:
        cmd.insert(1, '--profiling=false')
    result = text.encode('utf-8')
    if yaml.safe_load(result) != expected:
        raise RuntimeError('Patch changes more than profiling')
    return result


def runtime(component):
    containers = json.loads(docker(CONTROL, 'crictl', 'ps', '-o', 'json'))['containers']
    matches = [c for c in containers if c['metadata']['name'] == component and c['state'] == 'CONTAINER_RUNNING']
    if len(matches) != 1:
        raise RuntimeError('Component is not running: ' + component)
    c = matches[0]
    inspect = json.loads(docker(CONTROL, 'crictl', 'inspect', c['id']))
    args = inspect['info']['runtimeSpec']['process']['args']
    return {'id': c['id'], 'createdAt': c['createdAt'], 'profilingDisabled': '--profiling=false' in args}


def wait_component(component, old_id=None, require_disabled=True):
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        try:
            r = runtime(component)
            if old_id and r['id'] == old_id:
                raise RuntimeError('Waiting for actual container replacement')
            if require_disabled and not r['profilingDisabled']:
                raise RuntimeError('Running process missing profiling flag')
            kube('get', '--raw', '/readyz')
            pod = json.loads(kube('get', 'pod', component + '-' + CONTROL, '-n', 'kube-system', '-o', 'json'))
            if not any(c['type'] == 'Ready' and c['status'] == 'True' for c in pod['status'].get('conditions', [])) or not any(s.get('containerID', '').endswith(r['id']) for s in pod['status'].get('containerStatuses', [])):
                raise RuntimeError('Mirror Pod not ready with the new runtime container')
            return r
        except (RuntimeError, subprocess.TimeoutExpired):
            time.sleep(3)
    raise RuntimeError('Component did not become healthy: ' + component)


def atomic_write(node, path, content, mode):
    # Stage outside manifests. Never leave duplicate/backup YAML files in the watched directory.
    stage = '/etc/kubernetes/.a5-4-staged-manifest'
    shell = 'umask 077; cat > "$1" && chown 0:0 "$1" && chmod "$3" "$1" && mv -f -- "$1" "$2"'
    docker(node, 'sh', '-c', shell, 'a5-4', stage, path, mode, data=content)


def protect_folder(path):
    path.mkdir(parents=True, exist_ok=False)
    identity = command(['whoami']).decode().strip()
    command(['icacls', str(path), '/inheritance:r', '/grant:r', identity + ':(OI)(CI)F', 'SYSTEM:(OI)(CI)F'])


def restore(directory):
    """API-independent rollback: verify every identity/hash before changing any file."""
    manifest = json.loads((directory / 'backup.json').read_text())
    for node, identity in manifest['identities'].items():
        if node_identity(node) != identity:
            raise RuntimeError('Rollback refused: node container was replaced')
    for item in manifest['files']:
        if digest((directory / item['backup']).read_bytes()) != item['sha256']:
            raise RuntimeError('Rollback backup integrity failure')
        current, _ = file_info(item['node'], item['path'])
        if current['sha256'] not in (item['sha256'], item['desiredSha256']):
            raise RuntimeError('Rollback refused: unexpected concurrent file edit')
    for item in reversed(manifest['files']):
        node, path = item['node'], item['path']
        current, _ = file_info(node, path)
        if path.startswith('/etc/kubernetes/manifests/') and current['sha256'] != item['sha256']:
            if current['sha256'] != item['desiredSha256']:
                raise RuntimeError('Rollback refused: unexpected concurrent manifest edit')
            atomic_write(node, path, (directory / item['backup']).read_bytes(), item['mode'])
        elif current['sha256'] != item['sha256']:
            raise RuntimeError('Rollback refused: file content drift')
        docker(node, 'chmod', item['mode'], path)
    save(directory / 'rollback-result.json', {'restoredUtc': dt.datetime.now(dt.timezone.utc).isoformat(), 'apiUsed': False})
    print('Original bytes and modes restored via Docker. Kubernetes API was not used.', flush=True)


def harden(mode, directory=None):
    if command(['git', '-C', str(ROOT), 'branch', '--show-current']).decode().strip() != 'axe5-sayf':
        raise RuntimeError('Expected branch axe5-sayf')
    original = snapshot()
    identities = {n: node_identity(n) for n in NODES}
    files, desired, kubelets = [], {}, {}
    for node in NODES:
        kubelets[node] = properties(node)
        for path in (SERVICE, CONFIG):
            info, content = file_info(node, path)
            files.append(dict(info, node=node, path=path, backup=str(len(files)) + '.original', desiredSha256=info['sha256']))
            desired[(node, path)] = content
    for component in COMPONENTS:
        path = '/etc/kubernetes/manifests/' + component + '.yaml'
        info, content = file_info(CONTROL, path)
        candidate = disable_profiling(content, component)
        runtime(component)
        # Client-only parsing does not mutate the API or expose manifest contents.
        command(['kubectl', '--context', CONTEXT, 'create', '--dry-run=client', '--validate=false', '-f', '-'], data=candidate)
        files.append(dict(info, node=CONTROL, path=path, backup=str(len(files)) + '.original', desiredSha256=digest(candidate)))
        desired[(CONTROL, path)] = candidate
    print('Verified explicit context, three kind identities, real root-owned paths and healthy Tiko.', flush=True)
    for item in files:
        print(item['node'] + ': ' + item['path'] + (' -> profiling=false' if 'manifests' in item['path'] else ' -> 0600') + (' (already satisfied)' if item['sha256'] == item['desiredSha256'] and ('manifests' in item['path'] or item['mode'] == '600') else ''), flush=True)
    if mode == 'plan':
        print('Simulation complete: no file, node or Kubernetes resource changed.', flush=True)
        return
    directory = directory or Path(os.environ['USERPROFILE']) / 'devsecops-private-backups/A5-4' / dt.datetime.now(dt.timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    directory = directory.resolve()
    if directory.is_relative_to(ROOT) or str(directory).startswith('\\\\'):
        raise RuntimeError('Backup directory must be local and outside the repository')
    protect_folder(directory)
    for item in files:
        current, content = file_info(item['node'], item['path'])
        if current['sha256'] != item['sha256'] or current['mode'] != item['mode']:
            raise RuntimeError('Pre-backup drift')
        (directory / item['backup']).write_bytes(content)
    manifest = {'identities': identities, 'files': files, 'clusterBefore': original, 'kubelets': kubelets, 'completedSteps': []}
    save(directory / 'backup.json', manifest)
    print('Protected backup and API-independent rollback input: ' + str(directory), flush=True)
    try:
        for node in NODES:
            if node_identity(node) != identities[node]:
                raise RuntimeError('Node identity changed')
            for path in (SERVICE, CONFIG):
                current, _ = file_info(node, path)
                if current['sha256'] != next(i['sha256'] for i in files if i['node'] == node and i['path'] == path):
                    raise RuntimeError('File drift')
                docker(node, 'chmod', '600', path)
                if file_info(node, path)[0]['mode'] != '600':
                    raise RuntimeError('Permission change failed')
            if properties(node) != kubelets[node] or snapshot() != original:
                raise RuntimeError('Kubelet/app preservation failed')
            print(node + ': kubelet permissions verified; no kubelet restart.', flush=True)
        for component in COMPONENTS:
            if node_identity(CONTROL) != identities[CONTROL]:
                raise RuntimeError('Control-plane identity changed')
            snapshot()
            item = next(i for i in files if i['path'].endswith('/' + component + '.yaml'))
            current, _ = file_info(CONTROL, item['path'])
            if current['sha256'] != item['sha256']:
                raise RuntimeError('Concurrent manifest change')
            old = runtime(component)
            changed = item['sha256'] != item['desiredSha256']
            if changed:
                atomic_write(CONTROL, item['path'], desired[(CONTROL, item['path'])], item['mode'])
            new = wait_component(component, old['id'] if changed else None)
            if snapshot() != original:
                raise RuntimeError('Application or volume changed during restart')
            manifest['completedSteps'].append({'component': component, 'changed': changed, 'before': old, 'after': new})
            save(directory / 'backup.json', manifest)
            print(component + ': profiling disabled; actual container replacement=' + str(changed) + '; API ready; Tiko healthy.', flush=True)
        for item in files:
            meta, _ = file_info(item['node'], item['path'])
            if meta['sha256'] != item['desiredSha256']:
                raise RuntimeError('Final file checksum mismatch')
        manifest['clusterAfter'] = snapshot()
        manifest['success'] = True
        save(directory / 'backup.json', manifest)
        EVIDENCE.mkdir(parents=True, exist_ok=True)
        save(EVIDENCE / 'hardening-result.json', {'backupDirectory': str(directory), 'steps': manifest['completedSteps'], 'clusterBefore': original, 'clusterAfter': manifest['clusterAfter'], 'success': True})
        print('Hardening complete. No audit logging, etcd, certificates or application credentials changed.', flush=True)
    except BaseException:
        print('Hardening stopped; restoring saved files/modes through Docker.', flush=True)
        restore(directory)
        raise


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=['plan', 'apply', 'rollback'])
    parser.add_argument('--backup-directory', type=Path)
    args = parser.parse_args()
    if args.mode == 'rollback':
        if not args.backup_directory:
            parser.error('rollback requires --backup-directory')
        restore(args.backup_directory.resolve())
    else:
        harden(args.mode, args.backup_directory)
