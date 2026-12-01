include versions.env

NS := monitoring
.DEFAULT_GOAL := status
.PHONY: install dashboards otel otel-inject status uninstall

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

otel:
	kubectl apply -f otel/instrumentation.yaml

otel-inject:
	kubectl -n tiko patch deployment api-gateway --patch-file otel/api-gateway-patch.yaml
	kubectl -n tiko patch deployment appointment-service --patch-file otel/api-gateway-patch.yaml
	kubectl -n tiko patch deployment profile-notification-service --patch-file otel/api-gateway-patch.yaml
	kubectl -n tiko patch deployment queue-service --patch-file otel/api-gateway-patch.yaml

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