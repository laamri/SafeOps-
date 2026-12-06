#!/usr/bin/env bash
# Merges charts/mimir/alertmanager/inhibit-rules.yaml into the key fallback.yaml of the Secret holding the Mimir
# Alertmanager configuration. The Secret is read and rewritten in memory only (never written to disk, never
# printed): the Discord webhook it contains is left untouched. Idempotent: an existing top-level inhibit_rules
# block is replaced, not duplicated.
# Usage: observability/scripts/alertmanager-inhibit.sh            (check: prints what would change)
#        observability/scripts/alertmanager-inhibit.sh --remove   (rollback: removes the inhibit_rules block)
#        observability/scripts/alertmanager-inhibit.sh --apply   (writes the Secret; restart mimir-0 afterwards,
#                                                                   the fallback configuration is read at start-up)
set -euo pipefail
cd "$(dirname "$0")/.."
NS="${NAMESPACE:-monitoring}"
SECRET="${SECRET:-mimir-alertmanager-config}"
APPLY="${1:-}"
kubectl get secret -n "$NS" "$SECRET" -o json | node -e '
const fs = require("fs"), { spawnSync } = require("child_process");
const [inhibitFile, apply] = process.argv.slice(1);
let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
  const sec = JSON.parse(s);
  if (!sec.data || !sec.data["fallback.yaml"]) { console.error("ÉCHEC clé fallback.yaml absente"); process.exit(1); }
  const cur = Buffer.from(sec.data["fallback.yaml"], "base64").toString("utf8").replace(/\r/g, "");
  const add = fs.readFileSync(inhibitFile, "utf8").replace(/\r/g, "").split("\n").filter(l => !/^\s*#/.test(l)).join("\n").trim();
  // drop an existing top-level inhibit_rules block (from "inhibit_rules:" to the next top-level key)
  const lines = cur.split("\n"); const out = []; let skip = false;
  for (const l of lines) {
    if (/^inhibit_rules:/.test(l)) { skip = true; continue; }
    if (skip && /^\S/.test(l)) skip = false;
    if (!skip) out.push(l);
  }
  const base = out.join("\n").replace(/\n+$/, "") + "\n";
  const next = apply === "--remove" ? base : base + add + "\n";
  const keys = l => l.split("\n").filter(x => /^[a-z_]+:/.test(x)).map(x => x.split(":")[0]);
  console.log("clés actuelles  :", keys(cur).join(", "));
  console.log("clés après      :", keys(next).join(", "));
  console.log("règles d'\''inhibition ajoutées :", (add.match(/source_matchers/g) || []).length, "| identique à l'\''actuel :", next === cur);
  if (apply !== "--apply" && apply !== "--remove") { console.log("mode vérification : rien écrit (relancer avec --apply)"); return; }
  if (next === cur) { console.log("rien à changer"); return; }
  const obj = { apiVersion: "v1", kind: "Secret", type: sec.type,
    metadata: { name: sec.metadata.name, namespace: sec.metadata.namespace, labels: sec.metadata.labels, annotations: Object.fromEntries(Object.entries(sec.metadata.annotations || {}).filter(([k]) => k !== "kubectl.kubernetes.io/last-applied-configuration")) },
    data: { ...sec.data, "fallback.yaml": Buffer.from(next, "utf8").toString("base64") } };
  const r = spawnSync("kubectl", ["replace", "-f", "-"], { input: JSON.stringify(obj), encoding: "utf8" });
  process.stdout.write(r.stdout.replace(/[A-Za-z0-9+/=]{40,}/g, "****")); process.stderr.write(r.stderr.replace(/[A-Za-z0-9+/=]{40,}/g, "****"));
  process.exit(r.status);
});' "charts/mimir/alertmanager/inhibit-rules.yaml" "$APPLY"
