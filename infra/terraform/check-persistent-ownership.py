#!/usr/bin/env python3
"""Offline gate: disposable data code must never own the persistent secret set."""
import argparse
from pathlib import Path
import re
import sys


def inspect(root):
    root=Path(root)
    problems=[]
    files=list((root/'data').glob('*.tf'))
    if not files:
        return ['Data configuration missing; refuse an incomplete checkout.']
    forbidden={'aws_kms_key','aws_kms_alias','aws_secretsmanager_secret','aws_secretsmanager_secret_version'}
    for path in files:
        for kind in re.findall(r'(?m)^\s*resource\s+"([^"]+)"\s+"[^"]+"',path.read_text(encoding='utf-8')):
            if kind in forbidden:
                problems.append('Disposable data root contains persistent-resource ownership: '+path.name)
    main=root/'data/main.tf'
    if not main.exists() or 'data.terraform_remote_state.secrets.outputs' not in main.read_text(encoding='utf-8'):
        problems.append('Data must consume the persistent secrets state.')
    persistent=root/'secrets/main.tf'
    versions=root/'secrets/versions.tf'
    if not persistent.exists() or 'prevent_destroy = true' not in persistent.read_text(encoding='utf-8'):
        problems.append('Protected persistent resource configuration missing.')
    if not versions.exists() or 'secrets/terraform.tfstate' not in versions.read_text(encoding='utf-8'):
        problems.append('Independent persistent backend key missing.')
    if persistent.exists() and re.search(r'(?m)^\s*resource\s+"aws_secretsmanager_secret_version"',persistent.read_text(encoding='utf-8')):
        problems.append('Secret values must not be managed by Terraform.')
    session=root/'session.sh'
    if not session.exists():
        problems.append('Session ownership boundary missing.')
    else:
        text=session.read_text(encoding='utf-8')
        roots=re.search(r'(?m)^roots=\(([^)]*)\)',text)
        if not roots or set(roots[1].split()) != {'network','platform','data','edge','gitops'}:
            problems.append('Session roots must contain only the five temporary stacks.')
    return problems


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root',type=Path,default=Path(__file__).resolve().parent)
    problems=inspect(parser.parse_args().root)
    for problem in problems:
        print(problem,file=sys.stderr)
    if not problems:
        print('Persistent ownership source contract: PASS')
    return bool(problems)


if __name__=='__main__':
    sys.exit(main())
