{{- define "horus-service.service" -}}
{{- $v := fromYaml (include "horus-service.values" .) -}}
apiVersion: v1
kind: Service
metadata:
  name: {{ $v.name }}
  labels: {{- include "horus-service.labels" . | nindent 4 }}
spec:
  selector: {{- include "horus-service.selector" . | nindent 4 }}
  ports:
    - { name: http, port: {{ $v.port }}, targetPort: http }
    {{- if and $v.mtls.enabled (gt (int $v.mtls.port) 0) }}
    - { name: mtls, port: {{ $v.mtls.port }}, targetPort: mtls }
    {{- end }}
{{- end -}}
