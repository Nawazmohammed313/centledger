# Kubernetes (centledger)

> **Local-only.** These manifests are for a local cluster (kind /
> minikube / Docker Desktop). There is no cloud deployment, no
> container-registry push, no Ingress, and no domain. The one-command
> local demo path is `docker compose up` from the repo root.

Scaling decisions: ADR-0009.

Stateless service, so the Deployment scales horizontally: 2 replicas by
default, HPA 2–6 on CPU 70% / memory 80%. State lives in Postgres
(ledger, outbox, webhook claims), Redis (idempotency cache, balance
cache) and Kafka — never in pod memory. The 2-replica default (rather
than 3) is deliberate: the outbox relay and the Stripe webhook claim
path are both safe with concurrent replicas, but the ledger hash chain
is a single-writer logical structure and 2 replicas is enough for the
API's read/write mix; scale the HPA, not the default, under load.

## Deploy (local cluster only)

```bash
docker build -t centledger:0.1.0 .
docker build -t centledger-invoice-parser:0.1.0 ./invoice-parser
kind load docker-image centledger:0.1.0 centledger-invoice-parser:0.1.0
# (or `minikube image load ...` for minikube; do NOT push to a registry)

kubectl create secret generic centledger-secrets \
  --from-literal=SPRING_DATASOURCE_PASSWORD='<from vault>' \
  --from-literal=STRIPE_TEST_SECRET_KEY='<test key>' \
  --from-literal=STRIPE_WEBHOOK_SECRET='<test secret>' \
  --from-literal=JWT_JWK_SET_URI='<idp jwks uri>'

# Postgres, Redis, Kafka run outside this manifest set (provided by
# the local cluster itself, or the local docker-compose stack for
# dev — see docs/reliability.md for the Patroni-style Postgres
# failover notes; no managed cloud service is used). The
# invoice-parser service is in k8s/parser.yaml
# (2 replicas, PDB minAvailable 1); the API reaches it at
# http://invoice-parser:8000 (CENTLEDGER_PARSER_BASE_URL in
# k8s/configmap.yaml, ADR-0008).
kubectl apply -f k8s/configmap.yaml -f k8s/app.yaml -f k8s/hpa.yaml -f k8s/parser.yaml
kubectl rollout status deployment/centledger-api
kubectl rollout status deployment/centledger-invoice-parser
```

## Scaling notes

- **Replicas vs Kafka partitions:** billing topics have 3 partitions,
  keyed by tenant id. The outbox relay claims rows with
  `FOR UPDATE SKIP LOCKED`, so adding relay replicas is safe — two
  replicas never publish the same row — but rows publish sequentially
  per relay run to preserve per-tenant ordering.
- **Probes:** liveness `/actuator/health/liveness`; readiness
  `/actuator/health/readiness` (DB, Redis, Kafka, plus outbox lag under
  threshold — a pod with a stuck relay stops receiving traffic).
- **Rolling updates:** `terminationGracePeriodSeconds: 45` plus
  `server.shutdown=graceful` lets in-flight requests finish; the
  PodDisruptionBudget (`minAvailable: 1`) keeps one replica up during
  voluntary disruptions. A webhook redelivery during a rollout is
  absorbed by the event-id claim.
- **Sampling:** tracing is sampled at 10% here (local dev runs 100%).
