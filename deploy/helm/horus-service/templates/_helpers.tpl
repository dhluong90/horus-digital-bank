{{- define "horus-service.name" -}}
{{- required "name is required (values/<service>.yaml)" .Values.name -}}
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
