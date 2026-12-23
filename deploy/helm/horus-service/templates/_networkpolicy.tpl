{{- define "horus-service.networkpolicy" -}}
{{- $v := fromYaml (include "horus-service.values" .) -}}
{{- if $v.networkPolicy.enabled -}}
# Ingress and egress both default to deny for this service's pods; only what is listed is allowed. DNS and Keycloak come from the
# namespace baseline chart (deploy/helm/namespace-baseline). Probes come from the node and are not filtered by the usual CNIs.
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: {{ $v.name }}
  labels: {{- include "horus-service.labels" . | nindent 4 }}
spec:
  podSelector:
    matchLabels: {{- include "horus-service.selector" . | nindent 6 }}
  policyTypes: [Ingress, Egress]
  ingress:
    {{- if and $v.mtls.enabled (gt (int $v.mtls.port) 0) $v.networkPolicy.allowedCallers }}
    - from:
        {{- range $v.networkPolicy.allowedCallers }}
        - podSelector: { matchLabels: { app.kubernetes.io/name: {{ . }} } }
        {{- end }}
      ports:
        - { protocol: TCP, port: {{ $v.mtls.port }} }
    {{- end }}
    {{- if $v.networkPolicy.allowedPlainCallers }}
    - from:
        {{- range $v.networkPolicy.allowedPlainCallers }}
        - podSelector: { matchLabels: { app.kubernetes.io/name: {{ . }} } }
        {{- end }}
      ports:
        - { protocol: TCP, port: {{ $v.port }} }
    {{- end }}
    {{- with $v.networkPolicy.extraIngress }}
    {{- toYaml . | nindent 4 }}
    {{- end }}
  egress:
    {{- range $v.networkPolicy.egress }}
    - to:
        - podSelector: { matchLabels: { app.kubernetes.io/name: {{ .name }} } }
      ports:
        - { protocol: TCP, port: {{ .port }} }
    {{- end }}
    {{- with $v.networkPolicy.extraEgress }}
    {{- toYaml . | nindent 4 }}
    {{- end }}
{{- end -}}
{{- end -}}
