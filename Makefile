# One command to a running demo: `make demo`. Needs JDK 25, Maven 3.9, Node 22, Docker with Compose v2, curl, jq.
COMPOSE := docker compose -f deploy/compose.yml
# The PWA bundle is baked into the customer-bff image when channels/customer-web exists.
WEB := channels/customer-web
export PWA_DIST := $(if $(wildcard $(WEB)/package.json),$(WEB)/dist,deploy/static-empty)

.PHONY: build web jars demo demo-up demo-reset down smoke e2e test engines ci profile-check

engines:           ## install the Process Engine and Rule Engine into ~/.m2 (public release, no credentials)
	tools/install-engines.sh

build: engines     ## compile and run every unit test
	mvn -B -ntp verify

test: build profile-check
	cd libs/adapter-sdk/mock-servers/core && node --test
	cd libs/adapter-sdk/mock-servers/screening && node --test
	cd libs/adapter-sdk/mock-servers/fraud && node --test

profile-check:     ## validate the bank profile bundle
	tools/apply-profile.sh --check profiles/bank-a/profile.yaml

web:               ## build the PWA bundle (skipped while channels/customer-web does not exist)
	@if [ -f $(WEB)/package.json ]; then cd $(WEB) && npm ci --no-audit --no-fund && npm run build; else echo "no $(WEB), skipping"; fi

jars: engines
	mvn -B -ntp -q package -DskipTests

demo: jars web     ## build, start every container, wait until all are healthy, run the smoke calls
	tools/gen-dev-creditor-keys.sh
	tools/gen-dev-mtls-certs.sh
	$(COMPOSE) up -d --build --wait --wait-timeout 300
	$(COMPOSE) ps
	tools/smoke.sh

demo-up:           ## fresh clone to a running stack for the milestone scripts: jars, PWA, dev keys, compose up --build --wait, operator port, no smoke
	$(MAKE) jars web
	tools/gen-dev-creditor-keys.sh
	tools/gen-dev-mtls-certs.sh
	$(COMPOSE) -f deploy/compose.operator-port.yml up -d --build --wait --wait-timeout 300
	$(COMPOSE) -f deploy/compose.operator-port.yml ps

demo-reset:        ## drop every volume (databases, Redis, Keycloak) and start again from the seed data
	$(COMPOSE) down -v
	$(MAKE) demo

smoke:
	tools/smoke.sh

e2e:               ## Playwright suite of the PWA against the running stack
	cd $(WEB) && E2E_BASE_URL=http://localhost:8080 npm run e2e

down:              ## stop the stack; add -v to the compose call to drop every volume
	$(COMPOSE) down

ci:                ## run the CI checks locally (same jobs as .github/workflows, no GitHub Actions minutes)
	tools/ci-local.sh
