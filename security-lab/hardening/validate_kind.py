"""Repeat the recorded A5-4 targets, preserve raw reports, test Tiko, then remove only own Jobs."""
import datetime as dt
import json
import re
import time
from urllib.parse import urlencode

import harden_kind as h

TARGETS = [('control-plane', h.CONTROL, 'master,controlplane,etcd,node,policies'),
           ('worker1', h.NODES[0], 'node'), ('worker2', h.NODES[1], 'node')]
HOST_PATHS = ['/etc/kubernetes', '/var/lib/kubelet', '/var/lib/etcd', '/var/lib/cni',
              '/var/lib/kube-scheduler', '/var/lib/kube-controller-manager', '/etc/systemd',
              '/lib/systemd', '/srv/kubernetes', '/etc/cni/net.d', '/opt/cni/bin', '/usr/bin']


def parse_report(text):
    clean = re.sub(r'\x1b\[[0-9;]*m', '', text)
    totals = clean.split('== Summary total ==')[-1]
    counts = {s: int(re.search(r'^(\d+) checks ' + s + r'$', totals, re.M).group(1)) for s in ['PASS', 'FAIL', 'WARN', 'INFO']}
    controls = {
        control: status for status, control in re.findall(r'^\[(PASS|FAIL|WARN|INFO)\]\s+(\d+(?:\.\d+){1,2})\s', clean, re.M)
    }
    # Exclude INFO section headings, which are not individual control results.
    controls = {key: value for key, value in controls.items() if value != 'INFO'}
    for state in ('PASS', 'FAIL', 'WARN'):
        if counts[state] != list(controls.values()).count(state):
            raise RuntimeError('Report totals do not match individual controls')
    return counts, controls


def functional_tests():
    result = {'cluster': h.snapshot()}
    health = [('gateway', 'frontend', 'api-gateway:8888'), ('queue', 'api-gateway', 'queue-service:8081'),
              ('appointment', 'api-gateway', 'appointment-service:8082'), ('profile', 'api-gateway', 'profile-notification-service:8083')]
    for label, source, address in health:
        raw = h.kube('exec', '-n', 'tiko', 'deployment/' + source, '--', 'wget', '-q', '-T', '8', '-O', '-', 'http://' + address + '/actuator/health')
        if json.loads(raw)['status'] != 'UP':
            raise RuntimeError('Service health failed: ' + label)
        result[label] = 'UP'
    # Credentials/token stay in memory and stdin, never command arguments, evidence or exceptions.
    client = h.kube('exec', '-n', 'tiko', 'deployment/api-gateway', '--', 'printenv', 'PROVIDER_CLIENT_ID').decode().strip()
    secret = h.kube('exec', '-n', 'tiko', 'deployment/api-gateway', '--', 'printenv', 'PROVIDER_CLIENT_SECRET').decode().strip()
    payload = urlencode({'grant_type': 'client_credentials', 'client_id': client, 'client_secret': secret}).encode()
    token_reply = h.command(['kubectl', '--context', h.CONTEXT, '--request-timeout=15s', 'exec', '-i', '-n', 'tiko', 'deployment/api-gateway', '--',
                             'wget', '-q', '-T', '8', '-O', '-', '--header=Content-Type: application/x-www-form-urlencoded', '--post-file=/dev/stdin',
                             'http://keycloak:8080/realms/tiko/protocol/openid-connect/token'], data=payload)
    token = json.loads(token_reply)['access_token']
    del secret, payload, token_reply
    cases = [('/', False, 200), ('/api/establishments', False, 401), ('/api/tickets/me', False, 401),
             ('/api/appointments/me', False, 401), ('/api/notifications', False, 401),
             ('/api/establishments', True, 200), ('/api/appointments/me', True, 200), ('/api/notifications', True, 200)]
    result['http'] = []
    for path, authenticated, expected in cases:
        config = 'url = "http://127.0.0.1:8080' + path + '"\nsilent\nshow-error\noutput = "/dev/null"\nwrite-out = "%{http_code}"\nmax-time = 12\n'
        if authenticated:
            config += 'header = "Authorization: Bearer ' + token + '"\n'
        raw = h.command(['kubectl', '--context', h.CONTEXT, '--request-timeout=15s', 'exec', '-i', '-n', 'tiko', 'deployment/frontend', '--', 'curl', '--config', '-'], data=config.encode())
        status = int(raw.decode().strip())
        result['http'].append({'path': path, 'authenticated': authenticated, 'expected': expected, 'actual': status, 'passed': status == expected})
        if status != expected:
            raise RuntimeError('Unexpected HTTP status for ' + path)
    del token, config
    return result


def audit():
    run_id = dt.datetime.now(dt.timezone.utc).strftime('%Y%m%d%H%M%S')
    folder = h.EVIDENCE / ('after-' + run_id)
    folder.mkdir(exist_ok=False)
    before = h.snapshot()
    for node in h.NODES:
        h.node_identity(node)
    original = json.loads((h.EVIDENCE / 'baseline-summary-2026-12-11.json').read_text())
    recorded_pods = json.loads((h.EVIDENCE / 'baseline-audit-pods-2026-12-11.json').read_text())
    for result in original['results']:
        label = result['job'].removeprefix('kube-bench-')
        if h.digest((h.EVIDENCE / (label + '-before.txt')).read_bytes()) != result['reportSha256']:
            raise RuntimeError('Original baseline report was modified')
    h.kube('get', 'namespace', 'security-audit')
    created, collected = [], []
    try:
        for label, node, targets in TARGETS:
            old = next(p['spec']['containers'][0] for p in recorded_pods if p['spec']['nodeName'] == node)
            args = ['run', '--benchmark', 'cis-2.0', '--targets', targets]
            if old['command'] != ['kube-bench'] or old['args'] != args or old['image'] != h.IMAGE:
                raise RuntimeError('Audit parameters differ from the recorded baseline')
            volumes, mounts = [], []
            for i, path in enumerate(HOST_PATHS):
                exists = h.docker(node, 'sh', '-c', 'if [ -d "$1" ]; then echo yes; fi', 'a5-4', path).decode().strip()
                if exists:
                    volumes.append({'name': 'host-' + str(i), 'hostPath': {'path': path, 'type': 'Directory'}})
                    mounts.append({'name': 'host-' + str(i), 'mountPath': '/usr/local/mount-from-host/bin' if path == '/usr/bin' else path, 'readOnly': True})
            labels = {'app.kubernetes.io/name': 'kube-bench', 'audit.tiko.local/run': run_id}
            name = 'a5-4-post-' + label + '-' + run_id
            job = {'apiVersion': 'batch/v1', 'kind': 'Job', 'metadata': {'name': name, 'namespace': 'security-audit', 'labels': labels},
                   'spec': {'backoffLimit': 0, 'activeDeadlineSeconds': 600, 'template': {'metadata': {'labels': labels}, 'spec': {
                       'hostPID': True, 'restartPolicy': 'Never', 'automountServiceAccountToken': False,
                       'nodeSelector': {'kubernetes.io/hostname': node},
                       'tolerations': [{'key': 'node-role.kubernetes.io/control-plane', 'operator': 'Exists', 'effect': 'NoSchedule'}],
                       'containers': [{'name': 'kube-bench', 'image': h.IMAGE, 'imagePullPolicy': 'IfNotPresent', 'command': ['kube-bench'], 'args': args,
                                       'securityContext': {'runAsUser': 0, 'privileged': False, 'allowPrivilegeEscalation': False, 'capabilities': {'drop': ['ALL'], 'add': ['DAC_OVERRIDE']}},
                                       'volumeMounts': mounts, 'resources': {'requests': {'cpu': '100m', 'memory': '128Mi'}, 'limits': {'cpu': '500m', 'memory': '512Mi'}}}], 'volumes': volumes}}}}
            data = json.dumps(job).encode()
            h.save(folder / (label + '-job.json'), job)
            base = ['kubectl', '--context', h.CONTEXT, '--request-timeout=15s', 'create']
            h.command(base + ['--dry-run=server', '-f', '-'], data=data)
            obj = json.loads(h.command(base + ['-f', '-', '-o', 'json'], data=data))
            created.append({'name': name, 'uid': obj['metadata']['uid'], 'label': label, 'node': node})
        deadline = time.monotonic() + 600
        while True:
            jobs = json.loads(h.kube('get', 'jobs', '-n', 'security-audit', '-l', 'audit.tiko.local/run=' + run_id, '-o', 'json'))['items']
            if any(j['status'].get('failed', 0) for j in jobs):
                raise RuntimeError('An audit process failed; inspect saved diagnostics')
            if len(jobs) == 3 and all(j['status'].get('succeeded', 0) == 1 for j in jobs):
                break
            if time.monotonic() > deadline:
                raise RuntimeError('Audit deadline exceeded')
            time.sleep(5)
        pods = json.loads(h.kube('get', 'pods', '-n', 'security-audit', '-l', 'audit.tiko.local/run=' + run_id, '-o', 'json'))['items']
        h.save(folder / 'audit-pods.json', pods)
        comparison = []
        for item in created:
            raw = h.kube('logs', 'job/' + item['name'], '-n', 'security-audit')
            (folder / (item['label'] + '-after.txt')).write_bytes(raw)
            collected.append(item['name'])
            pod = next(p for p in pods if p['metadata']['labels']['job-name'] == item['name'])
            if pod['spec']['nodeName'] != item['node'] or pod['status']['phase'] != 'Succeeded' or not pod['status']['containerStatuses'][0]['imageID'].endswith(h.IMAGE.split('@')[1]):
                raise RuntimeError('Runtime image, placement or process status mismatch')
            counts, controls = parse_report(raw.decode())
            previous, previous_controls = parse_report((h.EVIDENCE / (item['label'] + '-before.txt')).read_text())
            if controls.keys() != previous_controls.keys():
                raise RuntimeError('Control set differs from baseline')
            comparison.append({'node': item['node'], 'label': item['label'], 'before': previous, 'after': counts,
                               'transitions': {k: {'before': previous_controls[k], 'after': v} for k, v in controls.items() if v != previous_controls[k]},
                               'remainingFail': [k for k, v in controls.items() if v == 'FAIL'], 'reportSha256': h.digest(raw)})
        health = functional_tests()
        after = h.snapshot()
        if before != after:
            raise RuntimeError('Application preservation failed during post audit')
        h.save(folder / 'functional-tests.json', health)
        h.save(folder / 'comparison.json', {'context': h.CONTEXT, 'image': h.IMAGE, 'benchmark': 'cis-2.0', 'results': comparison, 'applicationUnchangedDuringAudit': True})
        print(json.dumps(comparison, indent=2), flush=True)
        print('Functional checks passed: 3 nodes, 7 application Pods, 4 services UP, 8 HTTP cases, PVCs Bound, SealedSecrets Synced.', flush=True)
        print('Evidence: ' + str(folder), flush=True)
    finally:
        # Preserve available diagnostics before removing only Jobs created by this invocation.
        cleanup = []
        for item in created:
            if item['name'] not in collected:
                try:
                    (folder / (item['label'] + '-diagnostic.txt')).write_bytes(h.kube('logs', 'job/' + item['name'], '-n', 'security-audit'))
                except RuntimeError:
                    pass
            obj = json.loads(h.kube('get', 'job', item['name'], '-n', 'security-audit', '-o', 'json'))
            h.save(folder / (item['label'] + '-final-job.json'), obj)
            if obj['metadata']['uid'] != item['uid']:
                raise RuntimeError('Audit Job identity changed; refusing cleanup')
            h.kube('delete', 'job', item['name'], '-n', 'security-audit', '--wait=true')
            cleanup.append(item['name'])
        h.save(folder / 'cleanup.json', {'deletedJobs': cleanup})


if __name__ == '__main__':
    audit()
