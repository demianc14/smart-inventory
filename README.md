# Smart Inventory (Deber 2, Desarrollo de Software Moderno)

> Basado en la solución de referencia del curso; ver `docs/sprints.md` para lo que se corrigió y agregó sobre ella.

Recorrido vertical: **consultar stock → reservar con FEFO (idempotente) → evento por Outbox → dashboard y reposición por consumidores idempotentes**, con CI/CD DevSecOps y observabilidad.

## Ejecutar

```bash
docker compose up -d --build          # postgres, rabbitmq, app, prometheus, grafana, jaeger
bash scripts/sat.sh                   # SAT automatizado (docs/sat.md), re-ejecutable
mvn verify                            # unitarias + contrato + integracion (Testcontainers, requiere Docker)
```

Si el puerto 8080 está ocupado: `APP_PORT=8081 docker compose up -d --build` y `BASE_URL=http://localhost:8081 bash scripts/sat.sh`.
Carga (k6 en Docker, ver `docs/performance.md`): `docker run --rm --network smart-inventory_default -v "$PWD/perf:/perf" grafana/k6:0.54.0 run -e BASE_URL=http://app:8080 /perf/reserve.js`.

Swagger UI: `http://localhost:8080/swagger-ui.html` · Prometheus `:9090` · RabbitMQ `:15672` (guest/guest) · Grafana `:3000` (admin/admin, panel *Smart Inventory · operación* ya provisionado) · Jaeger `:16686` (trazas).
Claves de **desarrollo** (`X-Api-Key`): `dev-ops-key`, `dev-fulfillment-key`, `dev-purchasing-key`. En staging se inyectan por variables de entorno del gestor de secretos; nunca se versionan.

```bash
curl -s -H 'X-Api-Key: dev-fulfillment-key' -H 'Idempotency-Key: demo-0001' -H 'Content-Type: application/json' \
  -d '{"sku":"SKU-1001","location":"BOD-UIO","quantity":35,"destination":"PEDIDO-1"}' localhost:8080/api/v1/reservations
```

## Mapa historia → implementación → prueba

| Historia | Endpoint / evento | Código | Prueba |
|---|---|---|---|
| US-01 | `GET /api/v1/inventory` | `InventoryController`, `InventoryQueryService` | SAT-1, contrato |
| US-02 | `POST /api/v1/reservations` | `ReservationService`, `FefoAllocationPolicy` | `FefoAllocationPolicyTest`, `ReservationFlowIT`, SAT-3..5 |
| US-03 | `GET/POST …/replenishment/suggestions` | `ReplenishmentConsumer`, `ReorderPointRule`, `ReplenishmentService` | `ReorderPointRuleTest`, SAT-7/8 |
| US-04 | `GET /api/v1/dashboard/inventory` | `DashboardConsumer`, `DashboardQueryService` | SAT-6, SAT-9 |

## Arquitectura (resumen)

`web` (filtros: correlación → autenticación/scope → rate limit; controladores; `problem+json`) → `application` (casos de uso transaccionales) → `domain` (FEFO, reposición: Java puro, sin Spring) · `ratelimit` (token bucket / ventana fija) · `messaging` (Outbox, publicador, consumidores, idempotencia).
Contratos en `contracts/`: `openapi.yaml` (HTTP), `asyncapi.yaml` (eventos) y `schemas/*.v1.schema.json` (sobre + payload de cada evento). Runbook en `docs/runbook.md`.

## Patrones y SOLID (dónde está cada uno)

| Patrón | Ubicación | Beneficio probado |
|---|---|---|
| Strategy | `AllocationPolicy`, `ReplenishmentRule`, `RateLimiter` | Prueba unitaria de FEFO sin BD; comparación de estrategias de rate limit |
| Ports & Adapters | `domain`/`application` no importan broker; `messaging` y JDBC son adaptadores | Dominio probado sin infraestructura |
| Outbox + consumidor idempotente | `OutboxWriter`, `OutboxPublisher`, `ProcessedEvents` | `ReservationFlowIT` (atomicidad), SAT-9 |
| Unit of Work | `@Transactional` en el caso de uso | Rollback completo ante `InsufficientStockException` |

Se omitió *Repository* como capa separada a propósito; el costo (casos de uso acoplados a `JdbcTemplate`) y cuándo extraerlo están en ADR-0004.

## Documentos

| Tema | Archivo |
|---|---|
| Contratos HTTP y de eventos | `contracts/openapi.yaml`, `contracts/asyncapi.yaml`, `contracts/schemas/` |
| Backlog, sprints, defectos, retrospectiva | `docs/sprints.md` |
| Guion SAT con resultados observados | `docs/sat.md` |
| DAST (ZAP) y triage de hallazgos | `docs/security-findings.md` |
| Rendimiento (p50/p95) | `docs/performance.md` |
| Comparación Actions / Jenkins / Argo CD | `docs/tool-comparison.md` |
| Decisiones | `docs/adr/` |
| Runbook | `docs/runbook.md` |
| Salidas reales de ejecución | `docs/evidence/` |

## Estado: qué se ejecutó y qué no (2026-11-28)

| Parte | Estado | Evidencia |
|---|---|---|
| `mvn verify`: 23 unitarias/contrato + 6 integración (PostgreSQL real; 50 reservas concurrentes) | **Ejecutado, en verde** | `docs/evidence/mvn-verify.txt` |
| `docker compose up` + SAT-0..9 | **Ejecutado, en verde** (5 corridas seguidas) | `docs/evidence/sat-run.txt`, `sat9-broker-down.txt` |
| DAST: ZAP baseline + API scan activo autenticado | **Ejecutado** en local; 3 hallazgos bajos corregidos, 3 aceptados | `docs/security-findings.md`, `docs/evidence/zap/` |
| Rendimiento k6 | **Ejecutado** en local | `docs/performance.md` |
| Logs JSON, métricas, trazas (HTTP, JDBC, AMQP), health, panel Grafana | **Verificado** en local | — |
| Workflow de GitHub Actions | **No ejecutado**: el repo aún no está en GitHub | — |
| Staging, smoke y rollback en la nube | **No ejecutado**: requiere crear el servicio (p. ej. Render) y los secretos `STAGING_*` del entorno `staging` | — |
| Tags/releases, PRs revisados | **Pendiente** | — |

## DAST
Baseline sobre `/v3/api-docs` y API scan activo **autenticado** (`ZAP_AUTH_HEADER=X-Api-Key`) sobre `contracts/openapi.yaml`, en local y en el job `dast-sat` del pipeline. Comandos, resultados y triage en `docs/security-findings.md`.

## Límites conocidos (para discutir en clase)
- Rate limit en memoria por instancia; no limita peticiones sin credenciales (401 antes del límite).
- Autenticación por API key con scopes: suficiente para el laboratorio; producción usaría OIDC/JWT.
- `outbox` y `idempotency_key` crecen: falta job de purga.
- Datos semilla con fechas de nov-2026.
