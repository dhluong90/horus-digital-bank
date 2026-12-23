{{/*
Defaults for every service. A service chart sets only what differs, in its own values.yaml. The merged values are what the templates read.
*/}}
{{- define "horus-service.defaults" -}}
name: ""
image: { repository: "", tag: "", pullPolicy: IfNotPresent }
replicas: 2
# The service's own plain port: probes, the edge gateway or operator console. Not opened to service callers.
port: 8080
env: {}
# Secret names whose keys become environment variables (database password, client secrets).
envFromSecrets: []
resources:
  requests: { cpu: 250m, memory: 512Mi }
  limits: { cpu: "1", memory: 1Gi }
probes:
  readiness: { path: /actuator/health/readiness, initialDelaySeconds: 20, periodSeconds: 10, failureThreshold: 6 }
  liveness: { path: /actuator/health/liveness, initialDelaySeconds: 40, periodSeconds: 10, failureThreshold: 6 }
mtls:
  enabled: true
  # The HTTPS port of a service that receives calls. 0 for a caller only (it presents its certificate and opens no port).
  port: 0
  # Secret with keystore.p12, truststore.p12 and password, issued from the bank's PKI or cert-manager. Never the dev certificates.
  secretName: ""
  # CIDRs the service itself lets use its plain port besides loopback, when it opens the mTLS port (HORUS_MTLS_PLAIN_ALLOWED_SOURCES).
  # Empty means loopback only (fail closed), which also refuses the kubelet probes, so a chart with an mTLS port must set it: the
  # addresses the probes come from (the node network and, on some network plugins, each node's pod gateway) and the plain callers.
  # It is the second line behind the network policy, for a cluster whose network plugin does not enforce policies.
  plainAllowedSources: []
networkPolicy:
  enabled: true
  # Services allowed to call the mTLS port: the app.kubernetes.io/name of their pods. The same names go to the service as the
  # certificate names it accepts (HORUS_MTLS_ALLOWED_CALLERS), so the network and the application agree.
  allowedCallers: []
  # Pods allowed to reach the plain port (the edge gateway, the operator console).
  allowedPlainCallers: []
  extraIngress: []
  # Egress. DNS and Keycloak are allowed by the namespace baseline chart; list the rest here: name and port of each destination.
  egress: []
  extraEgress: []
podDisruptionBudget: { enabled: true, minAvailable: 1 }
securityContext:
  runAsNonRoot: true
  allowPrivilegeEscalation: false
  readOnlyRootFilesystem: true
  capabilities: { drop: [ALL] }
# Group that may read the 0440 secret mount; the image user is not root.
fsGroup: 10001
{{- end -}}

{{- define "horus-service.values" -}}
{{- $v := mergeOverwrite (fromYaml (include "horus-service.defaults" .)) (deepCopy .Values) -}}
{{- toYaml $v -}}
{{- end -}}

{{- define "horus-service.name" -}}
{{- $v := fromYaml (include "horus-service.values" .) -}}
{{- required "name is required in values.yaml" $v.name -}}
{{- end -}}

{{- define "horus-service.labels" -}}
app.kubernetes.io/name: {{ include "horus-service.name" . }}
app.kubernetes.io/part-of: horus-digital-bank
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end -}}

{{- define "horus-service.selector" -}}
app.kubernetes.io/name: {{ include "horus-service.name" . }}
{{- end -}}
