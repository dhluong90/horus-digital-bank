# One command to a running demo: `make demo`. Needs JDK 25, Maven 3.9, Docker with Compose v2, curl, jq.
COMPOSE := docker compose -f deploy/compose.yml

.PHONY: build demo down smoke test engines

engines:           ## install the Process Engine and Rule Engine into ~/.m2 (public release, no credentials)
	tools/install-engines.sh

build: engines     ## compile and run every unit test
	mvn -B -ntp verify

test: build
	cd libs/adapter-sdk/mock-servers/core && node --test

demo: engines      ## build the jars, start every container, wait until all are healthy, run the smoke call
	mvn -B -ntp -q package -DskipTests
	$(COMPOSE) up -d --build --wait --wait-timeout 300
	$(COMPOSE) ps
	tools/smoke.sh

smoke:
	tools/smoke.sh

down:              ## stop the stack; add -v to the compose call to drop the data volume
	$(COMPOSE) down
