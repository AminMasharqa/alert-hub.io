# Phase 9 — Kubernetes / Minikube Deployment

**Goal.** All 10 services + backing infra run on Minikube behind an ingress at `alerthub.local`. Fresh cluster to green pods in one script.

**Depends on.** Phase 8 (central logging must work locally first).
**Blocks.** Phase 10 (E2E runs against Minikube).
**Reference.** `ARCHITECTURE.md` §6.

---

## Scope

1. Multi-stage `Dockerfile` per §6.1.2 for all 10 services (identical template; layer extraction; non-root; healthcheck).
2. `.dockerignore` per §6.1.2.
3. Manifests under `k8s/` matching §6.2 numbering:
   - `00-namespace.yaml`
   - `01-configmap.yaml`
   - `02-secrets.template.yaml` (never committed with real values)
   - `03-loader-pvc.yaml`
   - `04-mysql-init-configmap.yaml`
   - `05-mysql.yaml` (StatefulSet, headless service)
   - `06-topics-job.yaml`
   - `07-mongodb.yaml`
   - `08-kafka.yaml` (or Bitnami Helm)
   - `10-…19-<service>.yaml` — 10 Deployments + Services
   - `20-ingress.yaml`
   - `30-hpa-processor.yaml` (optional)
4. Secret creation script `scripts/create-secrets.sh` per §6.2.3 (`openssl` for JWT keys, `openssl rand` for DB passwords).
5. Fixture seeding script `scripts/seed-loader-data.sh` (`minikube mount` or `kubectl cp`).
6. Deployment script `scripts/deploy-minikube.sh` executing Phases 3–9 of §6.3.

---

## Deliverables

```
services/*/Dockerfile                    (same template applied per service)
.dockerignore
k8s/00-namespace.yaml
k8s/01-configmap.yaml
k8s/02-secrets.template.yaml
k8s/03-loader-pvc.yaml
k8s/04-mysql-init-configmap.yaml
k8s/05-mysql.yaml
k8s/06-topics-job.yaml
k8s/07-mongodb.yaml
k8s/08-kafka.yaml
k8s/10-user.yaml
k8s/11-security.yaml
k8s/12-loader.yaml
k8s/13-metric.yaml
k8s/14-action.yaml
k8s/15-processor.yaml
k8s/16-sender-email.yaml
k8s/17-sender-sms.yaml
k8s/18-evaluation.yaml
k8s/19-logger.yaml
k8s/20-ingress.yaml
k8s/30-hpa-processor.yaml
scripts/create-secrets.sh
scripts/seed-loader-data.sh
scripts/deploy-minikube.sh
scripts/teardown-minikube.sh
docs/runbooks/deploy.md
```

---

## Design notes

- **Layer extraction.** Spring Boot `layertools` split so third-party deps (change monthly) sit below application classes (change hourly). Rebuild transfer ≈ 2 MB, not 60 MB.
- **`runAsNonRoot: true`, `readOnlyRootFilesystem: true`, `capabilities: drop: [ALL]`** on every pod.
- **`startupProbe`** protects `livenessProbe` from killing a still-warming JVM (top cause of `CrashLoopBackOff`).
- **`readinessProbe` → Spring readiness group** — includes Kafka + datasource indicators. A processor pod that lost Kafka is removed from the Service instead of accepting requests it can't serve.
- **`preStop: sleep 10`** — drain in-flight Kafka polls before termination.
- **Schema-per-service (ADR-01).** MySQL init ConfigMap creates 4 empty databases + grants; each service's Flyway owns its DDL.
- **HPA capped at 6 replicas** for Processor to match `alerthub.jobs` partition count. Extra replicas in a consumer group sit idle.
- **Secrets: template only in git.** Real values via `kubectl create secret` from `scripts/create-secrets.sh`.
- **Image tags** = git SHA + optional phase tag; `latest` on `main`.

---

## Deployment order (from §6.3 Phases 4–9)

```bash
# 1. Prereqs verified: docker >=24, minikube >=1.33, kubectl >=1.29, java 21, mvn 3.9
# 2. Start Minikube
minikube start --cpus=4 --memory=8192 --disk-size=30g --driver=docker
minikube addons enable ingress metrics-server

# 3. Build images into Minikube's daemon (skip Docker Hub for dev)
eval $(minikube docker-env)
scripts/build-images.sh v0.9.0

# 4. Namespace, config, secrets
kubectl apply -f k8s/00-namespace.yaml
kubectl apply -f k8s/01-configmap.yaml
kubectl apply -f k8s/04-mysql-init-configmap.yaml
scripts/create-secrets.sh

# 5. Backing services
kubectl apply -f k8s/03-loader-pvc.yaml k8s/05-mysql.yaml k8s/07-mongodb.yaml k8s/08-kafka.yaml
kubectl -n alerthub rollout status statefulset/mysql --timeout=300s
kubectl -n alerthub rollout status statefulset/mongodb --timeout=300s
kubectl -n alerthub rollout status statefulset/kafka --timeout=300s
kubectl apply -f k8s/06-topics-job.yaml
kubectl -n alerthub wait --for=condition=complete job/kafka-topic-bootstrap --timeout=180s

# 6. Microservices in dependency order
for f in k8s/10-user.yaml k8s/11-security.yaml k8s/12-loader.yaml k8s/13-metric.yaml \
         k8s/14-action.yaml k8s/15-processor.yaml k8s/16-sender-email.yaml \
         k8s/17-sender-sms.yaml k8s/18-evaluation.yaml k8s/19-logger.yaml; do
  kubectl apply -f "$f"
done
for d in user security loader metric action processor sender-email sender-sms evaluation logger; do
  kubectl -n alerthub rollout status "deployment/$d-service" --timeout=180s
done

# 7. Ingress
kubectl apply -f k8s/20-ingress.yaml
echo "$(minikube ip)  alerthub.local" | sudo tee -a /etc/hosts

# 8. Seed provider data
scripts/seed-loader-data.sh ./data
```

---

## Manual smoke

```bash
# All pods green
kubectl -n alerthub get pods -o wide

# Ingress reachable
curl -s http://alerthub.local/api/v1/loader/scans/watermark \
  -H "Authorization: Bearer $(scripts/login.sh admin admin1234)" | jq .

# Prometheus scrape annotation present (spot check)
kubectl -n alerthub get pod -l app=processor-service -o yaml | grep prometheus.io/scrape
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Dockerfile builds a working image for every service
- [ ] `.dockerignore` excludes `target/`, `.git`, docs, envs
- [ ] All manifests apply cleanly to a fresh Minikube
- [ ] `create-secrets.sh` generates JWT keys + DB passwords with no committed real values
- [ ] MySQL, Mongo, Kafka StatefulSets reach `Ready`
- [ ] Topic bootstrap job completes; 7 topics + DLTs exist
- [ ] All 10 Deployments reach `Ready` with 2+ replicas (except Loader/Evaluation = 1)
- [ ] Ingress serves `alerthub.local` and routes each `/api/v1/*` prefix correctly
- [ ] Loader PVC contains fixture data; scan endpoint works
- [ ] `preStop` drain + `startupProbe` prevents CrashLoopBackOff on cold start
- [ ] `scripts/deploy-minikube.sh` produces a green cluster from empty in one run
- [ ] `scripts/teardown-minikube.sh` cleans up
- [ ] Runbook `docs/runbooks/deploy.md` written
- [ ] PROGRESS Phase 9 checked; tag `v0.9.0`; HANDOFF prepared for Phase 10
