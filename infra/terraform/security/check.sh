#!/usr/bin/env bash
# Test of A2-6 (CYBER-587) on AWS: creates then deletes a test object, and waits for both events in the audit logs.
#   AWS_PROFILE=tiko bash infra/terraform/security/check.sh
# CloudTrail writes its logs about every 5 minutes: the test gives up after 20.
set -euo pipefail

region=${AWS_REGION:-eu-north-1}
project=${PROJECT:-tiko}
export AWS_PAGER=""
awstext() { aws "$@" --region "$region" --output text | tr -d '\r'; }

account=$(awstext sts get-caller-identity --query Account)
state_bucket="$project-tfstate-$account"
logs="s3://$project-audit-$account/AWSLogs/$account/CloudTrail/$region"

[ "$(awstext cloudtrail get-trail-status --name "$project-audit" --query IsLogging)" = True ] || {
  echo "the trail $project-audit is not recording" >&2
  exit 1
}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

key="audit-check/$(date -u +%Y%m%dT%H%M%SZ)"
first_day=$(date -u +%Y/%m/%d)
echo "creating then deleting the test object $key"
aws s3api put-object --region "$region" --bucket "$state_bucket" --key "$key" >/dev/null
aws s3api delete-object --region "$region" --bucket "$state_bucket" --key "$key" >/dev/null

deadline=$((SECONDS + ${TIMEOUT_SECONDS:-1200}))
while [ "$SECONDS" -lt "$deadline" ]; do
  for day in "$first_day" "$(date -u +%Y/%m/%d)"; do
    aws s3 sync --quiet --region "$region" "$logs/$day/" "$work"
  done
  # one event per line, then the names of the events about the test object
  events=$(find "$work" -name '*.json.gz' -exec gunzip -c {} + | sed 's/{"eventVersion"/\n&/g' | grep -F "$key" |
    grep -oE '"eventName":"(PutObject|DeleteObject)"' | sort -u || true)
  if [ "$(grep -c . <<<"$events")" = 2 ]; then
    echo "ok: the creation and the deletion are both in the audit logs"
    exit 0
  fi
  echo "not there yet, next try in ${POLL_SECONDS:-30} s"
  sleep "${POLL_SECONDS:-30}"
done
echo "failed: found only [${events//$'\n'/ }]" >&2
exit 1
