include versions.env

NS := monitoring
.DEFAULT_GOAL := status
.PHONY: install dashboards otel otel-inject exporters quarantine wazuh-agent status uninstall

install:
	kubectl create namespace $(NS) --dry-run=client -o yaml | kubectl apply -f -
	helm repo update
	helm upgrade --install mimir ./charts/mimir -n $(NS) --set image.tag=$(MIMIR_IMAGE_TAG)
	helm upgrade --install loki grafana-community/loki --version $(LOKI_CHART_VERSION) -n $(NS) -f values/loki.yaml
	helm upgrade --install tempo grafana-community/tempo --version $(TEMPO_CHART_VERSION) -n $(NS) -f values/tempo.yaml
	helm upgrade --install kube-state-metrics prometheus-community/kube-state-metrics --version $(KSM_CHART_VERSION) -n $(NS) -f values/kube-state-metrics.yaml
	helm upgrade --install node-exporter prometheus-community/prometheus-node-exporter --version $(NODE_EXPORTER_CHART_VERSION) -n $(NS) -f values/node-exporter.yaml
	helm upgrade --install grafana grafana-community/grafana --version $(GRAFANA_CHART_VERSION) -n $(NS) -f values/grafana.yaml
	helm upgrade --install alloy-node grafana/alloy --version $(ALLOY_CHART_VERSION) -n $(NS) -f values/alloy-node.yaml
	helm upgrade --install alloy-cluster grafana/alloy --version $(ALLOY_CHART_VERSION) -n $(NS) -f values/alloy-cluster.yaml
	helm upgrade --install falco falcosecurity/falco --version $(FALCO_CHART_VERSION) -n falco --create-namespace -f values/falco.yaml
	helm upgrade --install otel-operator open-telemetry/opentelemetry-operator --version $(OTEL_OPERATOR_CHART_VERSION) -n opentelemetry-operator-system --create-namespace -f values/otel-operator.yaml

dashboards:
	kubectl -n $(NS) create configmap dashboard-tiko-pods --from-file=tiko-pods.json=dashboards/tiko-pods.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-tiko-pods grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-falco-alerts --from-file=falco-alerts.json=dashboards/falco-alerts.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-falco-alerts grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-plateforme-vue-ensemble --from-file=plateforme-vue-ensemble.json=dashboards/plateforme-vue-ensemble.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-plateforme-vue-ensemble grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-securite-soc --from-file=securite-soc.json=dashboards/securite-soc.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-securite-soc grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-services-red --from-file=services-red.json=dashboards/services-red.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-services-red grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-sante-stack --from-file=sante-stack.json=dashboards/sante-stack.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-sante-stack grafana_dashboard=1 --overwrite
	kubectl -n $(NS) create configmap dashboard-sante-smartqueue --from-file=sante-smartqueue.json=dashboards/sante-smartqueue.json --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n $(NS) label configmap dashboard-sante-smartqueue grafana_dashboard=1 --overwrite

otel:
	kubectl apply -f otel/instrumentation.yaml

# metrics exporters for the data services of namespace tiko (they read the existing Secret tiko-env, created by Hiba)
exporters:
	kubectl apply -f exporters/postgres-exporter.yaml

# incident response: a pod labelled quarantine=true in namespace tiko loses all network traffic (see the file)
quarantine:
	kubectl apply -f security/quarantine-networkpolicy.yaml

# Wazuh agent on every node (FIM of /etc, /usr/bin, /usr/sbin; pod logs), enrolled with the Compose manager 172.20.0.3
wazuh-agent:
	kubectl apply -f security/wazuh-agent.yaml

# every pod created in namespace tiko gets the Java agent of Instrumentation tiko-java, without a list of services;
# a non-JVM pod opts out with the pod template annotation instrumentation.opentelemetry.io/inject-java: "false" (see k8s-local/apps.yaml).
# Only pods created afterwards are injected: restart the Java deployments once after the first run.
otel-inject:
	kubectl annotate namespace tiko instrumentation.opentelemetry.io/inject-java=tiko-java --overwrite

status:
	helm list -n $(NS)
	kubectl -n $(NS) get pods
	helm list -n falco
	kubectl -n falco get pods
	helm list -n opentelemetry-operator-system
	kubectl -n opentelemetry-operator-system get pods

uninstall:
	helm uninstall otel-operator -n opentelemetry-operator-system
	helm uninstall falco -n falco
	helm uninstall alloy-cluster alloy-node grafana node-exporter kube-state-metrics tempo loki mimir -n $(NS)