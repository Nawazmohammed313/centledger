# centledger — one-command developer workflow.
# Requires: Docker + Compose, Java 21, Maven 3.9+, Node 20+, Python 3.12.
# Local-only: `docker compose` is the demo path; `k8s/` is the Kubernetes
# definition for a local cluster. There is no live cloud deployment.
# Every target delegates to the real command — this file adds no behaviour.
# See CONTRIBUTING.md for the branching and CI rules.

.PHONY: up up-ui down logs seed demo test test-integration lint format test-frontend test-parser lint-parser clean help

help: ## Show this help
	@grep -E '^[a-z-]+:.*?## ' $(MAKEFILE_LIST) | sort | awk 'BEGIN {FS = ":.*?## "}; {printf "  %-16s %s\n", $$1, $$2}'

up: ## Start Postgres, Redis, Kafka, api, invoice-parser, Prometheus, Grafana
	docker compose up --build -d

up-ui: ## Start everything plus the Next.js dashboard (http://localhost:3001)
	docker compose --profile ui up --build -d

down: ## Stop the stack (keeps data volumes)
	docker compose down

logs: ## Follow the api logs
	docker compose logs -f api

seed: ## Load synthetic demo data (requires the stack to be up; see README for DATABASE_URL)
	psql "$$DATABASE_URL" -f scripts/seed.sql

demo: ## Run the 2-minute demo (parser needs no auth; API calls need a JWT — see README)
	./scripts/demo-curls.sh

test: ## Backend unit tests + coverage report (JaCoCo)
	./mvnw -B clean verify

test-integration: ## Integration tests (Testcontainers; needs Docker)
	./mvnw -B verify -Pintegration

test-parser: ## Invoice-parser tests (Python)
	cd invoice-parser && python -m pytest -q

lint: ## Format check (Java) — fails on drift; fix with `make format`
	./mvnw -B spotless:check

lint-parser: ## Lint + format check (Python, Ruff)
	cd invoice-parser && ruff check app tests && ruff format --check app tests

format: ## Apply formatting (Java + frontend + parser)
	./mvnw -B spotless:apply
	cd frontend && npm run format
	cd invoice-parser && ruff format app tests

test-frontend: ## Frontend lint, format check, typecheck, tests
	cd frontend && npm run lint && npm run format:check && npm run typecheck && npm test

clean: ## Stop the stack and remove build output
	docker compose down
	./mvnw -B clean
	rm -rf frontend/.next
