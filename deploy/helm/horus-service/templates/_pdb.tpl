{{- define "horus-service.pdb" -}}
{{- $v := fromYaml (include "horus-service.values" .) -}}
{{- if and $v.podDisruptionBudget.enabled (gt (int $v.replicas) 1) -}}
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata:
  name: {{ $v.name }}
  labels: {{- include "horus-service.labels" . | nindent 4 }}
spec:
  minAvailable: {{ $v.podDisruptionBudget.minAvailable }}
  selector:
    matchLabels: {{- include "horus-service.selector" . | nindent 6 }}
{{- end -}}
{{- end -}}
