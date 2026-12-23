{{- define "horus-service.deployment" -}}
{{- $v := fromYaml (include "horus-service.values" .) -}}
{{- $listener := gt (int $v.mtls.port) 0 -}}
apiVersion: apps/v1
kind: Deployment
metadata:
  name: {{ $v.name }}
  labels: {{- include "horus-service.labels" . | nindent 4 }}
spec:
  replicas: {{ $v.replicas }}
  selector:
    matchLabels: {{- include "horus-service.selector" . | nindent 6 }}
  template:
    metadata:
      labels: {{- include "horus-service.labels" . | nindent 8 }}
    spec:
      securityContext:
        runAsNonRoot: true
        fsGroup: {{ $v.fsGroup }}
        seccompProfile: { type: RuntimeDefault }
      containers:
        - name: {{ $v.name }}
          image: "{{ required "image.repository is required" $v.image.repository }}:{{ required "image.tag is required" $v.image.tag }}"
          imagePullPolicy: {{ $v.image.pullPolicy }}
          securityContext: {{- toYaml $v.securityContext | nindent 12 }}
          ports:
            - { name: http, containerPort: {{ $v.port }} }
            {{- if and $v.mtls.enabled $listener }}
            - { name: mtls, containerPort: {{ $v.mtls.port }} }
            {{- end }}
          env:
            - { name: PORT, value: {{ $v.port | quote }} }
            {{- if $v.mtls.enabled }}
            # Paths only. The store password is a file in the mounted secret, so it is in no environment variable, JVM option or log.
            - { name: HORUS_MTLS_ENABLED, value: "true" }
            - { name: HORUS_MTLS_KEY_STORE, value: /run/horus/tls/keystore.p12 }
            - { name: HORUS_MTLS_TRUST_STORE, value: /run/horus/tls/truststore.p12 }
            - { name: HORUS_MTLS_PASSWORD_FILE, value: /run/horus/tls/password }
            {{- if $listener }}
            - { name: HORUS_MTLS_PORT, value: {{ $v.mtls.port | quote }} }
            # Fail closed: an empty list refuses every call.
            - { name: HORUS_MTLS_ALLOWED_CALLERS, value: {{ join "," $v.networkPolicy.allowedCallers | quote }} }
            # Plain port: loopback plus these CIDRs. Empty would refuse the probes, so the chart insists on an explicit list.
            {{- if not $v.mtls.plainAllowedSources }}
            {{- fail (printf "%s: mtls.plainAllowedSources is required when mtls.port is set (the node network for the probes, see _defaults.tpl)" $v.name) }}
            {{- end }}
            - { name: HORUS_MTLS_PLAIN_ALLOWED_SOURCES, value: {{ join "," $v.mtls.plainAllowedSources | quote }} }
            {{- end }}
            {{- end }}
            {{- range $k, $val := $v.env }}
            - { name: {{ $k }}, value: {{ $val | quote }} }
            {{- end }}
          {{- with $v.envFromSecrets }}
          envFrom:
            {{- range . }}
            - secretRef: { name: {{ . }} }
            {{- end }}
          {{- end }}
          readinessProbe:
            httpGet: { path: {{ $v.probes.readiness.path }}, port: http }
            initialDelaySeconds: {{ $v.probes.readiness.initialDelaySeconds }}
            periodSeconds: {{ $v.probes.readiness.periodSeconds }}
            failureThreshold: {{ $v.probes.readiness.failureThreshold }}
          livenessProbe:
            httpGet: { path: {{ $v.probes.liveness.path }}, port: http }
            initialDelaySeconds: {{ $v.probes.liveness.initialDelaySeconds }}
            periodSeconds: {{ $v.probes.liveness.periodSeconds }}
            failureThreshold: {{ $v.probes.liveness.failureThreshold }}
          resources: {{- toYaml $v.resources | nindent 12 }}
          volumeMounts:
            - { name: tmp, mountPath: /tmp }
            {{- if $v.mtls.enabled }}
            - { name: tls, mountPath: /run/horus/tls, readOnly: true }
            {{- end }}
      volumes:
        - { name: tmp, emptyDir: {} }
        {{- if $v.mtls.enabled }}
        - name: tls
          secret: { secretName: {{ required "mtls.secretName is required when mtls is on" $v.mtls.secretName }}, defaultMode: 0440 }
        {{- end }}
{{- end -}}
