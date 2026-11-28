# Backlog, sprints y retrospectiva

> Contexto honesto: el proyecto parte de la solución de referencia publicada por el profesor (commit `47ffa99`). El trabajo propio fue ponerla a correr de punta a punta, encontrar y corregir defectos reales, y cerrar la brecha contra la rúbrica. Los sprints agrupan ese trabajo por objetivo; los commits son la evidencia.

## Backlog priorizado (trazabilidad)

| Prio | ID | Historia / requisito | Criterio de aceptación | Endpoint / evento | Datos | Pruebas | Evidencia |
|---|---|---|---|---|---|---|---|
| 1 | US-02 | Reservar con FEFO | Atómica; lotes por vencimiento; nunca sobreasignar; misma `Idempotency-Key` no duplica | `POST /api/v1/reservations` → `inventory.stock-reserved` | `batch.reserved`, `reservation`, `reservation_line`, `idempotency_key`, `outbox` | `FefoAllocationPolicyTest` (7), `ReservationFlowIT` (atomicidad, rollback, idempotencia, 50 hilos), SAT-3/3b/4/5 | `evidence/mvn-verify.txt`, `evidence/sat-run.txt` |
| 2 | US-01 | Consultar stock | Paginado; `physical`, `reserved`, `available`; inexistente documentado | `GET /api/v1/inventory` | lectura `batch` | `OpenApiContractTest`, SAT-1 | `evidence/sat-run.txt` |
| 3 | US-03 | Alerta de quiebre + sugerencia | Regla de punto de reorden; publica evento; re-entrega no duplica la sugerencia abierta; aprobación humana | `GET …/replenishment/suggestions`, `POST …/{id}/approve` → `replenishment.suggestion-opened`, `…-approved` | `replenishment_suggestion` (índice único parcial `OPEN`), `processed_event` | `ReorderPointRuleTest` (3), `ReservationFlowIT.producedEvents…`, SAT-7/8 | idem |
| 4 | US-04 | Dashboard por eventos | Vista actualizada por consumidor; identifica demora; `lastUpdatedAt` | `GET /api/v1/dashboard/inventory` ← `dashboard.q` | `dashboard_view` | SAT-6, SAT-9 | `evidence/sat9-broker-down.txt` |
| 5 | NFR-SEG | AuthN/AuthZ por scope, validación, sin secretos en logs | 401/403 `problem+json`; errores de cliente nunca 500 | todos | — | SAT-2, `clientErrorsAreNot500…`, ZAP | `security-findings.md` |
| 6 | NFR-RL | Rate limit con 2 estrategias | Token bucket vs ventana fija; 429 + `Retry-After` | filtro `RateLimitFilter` | — | `RateLimiterComparisonTest` (5) | ADR 0003, `security-findings.md` |
| 7 | NFR-INT | Saldo nunca negativo; comandos idempotentes | — | — | — | `concurrentReservationsNeverOversell`, integridad tras carga | `performance.md` |
| 8 | NFR-REN | p95 consulta < 200 ms, reserva < 400 ms | Medido con k6 | — | — | SAT-10 | `performance.md` |
| 9 | NFR-DISP | Caída del broker no pierde eventos | Reserva acepta con broker caído; Outbox drena al volver | — | `outbox` | SAT-9 | `evidence/sat9-broker-down.txt` |
| 10 | NFR-OBS | Logs JSON, métricas, trazas, health, alertas, runbook | — | `/actuator/*` | — | Verificación manual | Grafana, Jaeger, `runbook.md` |

## Sprints

| Sprint | Objetivo | Qué se hizo | Evidencia de cierre |
|---|---|---|---|
| 1 | Requisitos, arquitectura, contratos iniciales | Base: historias, OpenAPI v1, ADR 0001–0003, guion SAT, plan de pruebas. Contratos movidos a `contracts/`; AsyncAPI 3 y JSON Schema de los 3 eventos | `47ffa99`, `edde1cb`; `contracts/`, `docs/adr/`, `docs/sat.md` |
| 2 | API inventario/reserva, persistencia, eventos | `mvn verify` en verde tras corregir Testcontainers (Docker 29). Prueba de contrato de eventos contra los eventos reales de la Outbox | `26f9aaa`, `edde1cb`; 23 unitarias/contrato + 6 integración |
| 3 | CI/CD DevSecOps, staging, rate limit, resiliencia | SAT re-ejecutable (D-01), `/v3/api-docs` reparado (D-02), DAST con ZAP baseline + API scan autenticado, correcciones Z-01..Z-03, API scan en el pipeline | `a94ea2b`, `4f5f4ec`, `3d9a998`, `1efceb8`; `security-findings.md` |
| 4 | Observabilidad, carga, release | Jaeger + spans JDBC/AMQP, panel Grafana provisionado, scrape de métricas por cola (alertas de DLQ no podían dispararse), k6 con p50/p95 | `25dda9e`, `6e38bae`, `098d767`; `performance.md` |

Pendiente para cerrar los sprints 3 y 4 (requiere cuentas externas, ver README › Estado): ejecución del workflow en GitHub, despliegue a staging con smoke/rollback demostrado, tags `api-v1.0.0` y `v1.0.0`, PRs revisados.

## Defectos registrados

| ID | Dónde | Resumen | Commit |
|---|---|---|---|
| — | Build | Testcontainers 1.20.6 no habla con Docker Engine 29 (API 1.32 < 1.40): `ReservationFlowIT` no corría | `26f9aaa` |
| D-01 | SAT | Guion no re-ejecutable: agotaba datos semilla | `a94ea2b` |
| — | Observabilidad | Alertas `DeadLetterQueueNotEmpty` y `ConsumerQueueAging` usaban métricas que Prometheus no recolectaba | `25dda9e` |
| — | Observabilidad | Trazas solo con spans HTTP; exportador OTLP sin colector (errores en log) | `25dda9e`, `6e38bae` |
| D-02 | API docs | springdoc 2.6.0 incompatible con Spring 6.2: `/v3/api-docs` y Swagger UI → 500 | `4f5f4ec` |
| Z-01 | DAST | 404/405/415 respondían 500 | `3d9a998` |
| — | Perf | Script k6 medía 429/409 como éxito | `098d767` |

## Retrospectiva (borrador — revisar y reescribir con tu voz)

**Qué funcionó**
- Correr todo de punta a punta antes de agregar cosas: casi todos los defectos aparecieron al ejecutar (Testcontainers, springdoc, alertas sin datos), no al leer el código.
- Las pruebas de integración con PostgreSQL real (Testcontainers) dieron confianza en lo crítico: atomicidad, idempotencia y 50 reservas concurrentes sin sobreventa.

**Qué no funcionó**
- Que el código compile no garantiza que funcione: la capa Spring compilaba, pero `/v3/api-docs` fallaba en runtime y el DAST de CI habría escaneado una página de error.
- Un umbral de rendimiento que cuenta 429 como éxito da números bonitos y falsos.

**Qué cambiaría**
- Agregar al pipeline un smoke que recorra `/v3/api-docs` y una ruta inexistente (404) para atrapar regresiones como D-02 y Z-01.
- Quitar `rabbit` del grupo `readiness` (nota de SAT-9) y vigilar el broker con la alerta `OutboxBacklog`.
- Datos semilla con fechas relativas a `current_date`: el lote `L-B` vence el 2026-12-01 y después de esa fecha el resultado FEFO de la demo cambia.
