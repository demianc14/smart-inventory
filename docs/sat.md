# Guion SAT (aceptación del sistema)

Precondición: `docker compose up -d --build` con datos semilla (V2). Automatizado en `scripts/sat.sh`.
Columnas *Observado* y *Responsable* las completa el equipo en cada ejecución (adjuntar salida del script).

**Última ejecución local:** 2026-11-28, `docker compose` (OrbStack, Docker 29), app en `APP_PORT=8081`. Salidas: `docs/evidence/sat-run.txt` (SAT-1..8) y `docs/evidence/sat9-broker-down.txt` (SAT-9).

| ID | Historia | Paso | Resultado esperado | Observado | Responsable |
|---|---|---|---|---|---|
| SAT-0 | NFR operación | `GET /v3/api-docs` | 200 (objetivo del baseline DAST) | 200 tras D-02 | _completar_ |
| SAT-1 | US-01 | `GET /api/v1/inventory?sku=SKU-1001` | 200; `physical`, `reserved` y `available` por lote | 200, lotes con `physical/reserved/available` | _completar_ |
| SAT-2 | NFR seguridad | Sin `X-Api-Key` / con scope insuficiente | 401 / 403 `problem+json` | 401 / 403 | _completar_ |
| SAT-3 | US-02 | `POST /reservations` `SAT_QTY` (def. 5) u. de SKU-1001 | 201; el primer lote asignado es el no vencido con saldo que vence antes; `L-OLD` (vencido) nunca | 201; `lines[0].lotCode` = lote no vencido que vence antes (SAT-3b); `L-OLD` nunca asignado | _completar_ |
| SAT-4 | US-02 | Repetir con la misma `Idempotency-Key` | 200, `Idempotent-Replay: true`, misma `reservationId`, `reserved` sin cambio | 200, misma `reservationId` | _completar_ |
| SAT-5 | US-02 | Reservar 99 999 u. | 409 `INSUFFICIENT_STOCK`; stock intacto | 409 `INSUFFICIENT_STOCK` | _completar_ |
| SAT-6 | US-04 | `GET /dashboard/inventory` (≤ 15 s) | Fila SKU-1001 con `lastUpdatedAt`, `processingDelayMs`, `stale=false` | Fila SKU-1001 presente en < 15 s | _completar_ |
| SAT-7 | US-03 | Reservar SKU-2002 hasta quedar bajo el punto de reorden 20 (10 u. en la 1.ª corrida, 1 u. después) y `GET /replenishment/suggestions?status=OPEN&sku=SKU-2002` | Una sola sugerencia abierta (disponible 15 < 20); repetir eventos no la duplica | 201; una sola sugerencia `OPEN` | _completar_ |
| SAT-8 | US-03 | `POST …/{id}/approve` dos veces | 200 la primera; 409 `INVALID_TRANSITION` la segunda | 200 y luego 409 | _completar_ |
| SAT-9 | NFR disponibilidad | Detener RabbitMQ, reservar, reiniciar RabbitMQ | La reserva responde 201; el evento sale al volver el broker (`outbox_pending` baja a 0) | Reserva 201 con broker caído; `outbox_pending` 1 → 0 ~6 s tras reiniciar. Readiness = 503 mientras el broker está caído (ver nota) | _completar_ |
| SAT-10 | NFR rendimiento | `k6 run perf/reserve.js` | p95 consulta < 200 ms, reserva < 400 ms | Consulta p95 9,3 ms; reserva p95 19,6 ms; 0 % errores (`docs/performance.md`) | _completar_ |

## Defectos encontrados y corregidos

| ID | Encontrado en | Síntoma | Causa | Corrección | Estado |
|---|---|---|---|---|---|
| D-01 | 3.ª ejecución seguida de `scripts/sat.sh` | SAT-7b "sugerencia: ninguna"; tras corregirlo, SAT-3 409 en la 4.ª corrida | El guion reservaba cantidades fijas (35 u. SKU-1001, 10 u. SKU-2002) y agotaba los datos semilla; además suponía que la sugerencia seguía abierta, pero SAT-8 la aprueba | SAT-3 usa `SAT_QTY` (def. 5) y valida la precondición de saldo; SAT-7 calcula la cantidad según el saldo actual; mensaje de reinicio si faltan datos. Se añadió SAT-3b (aserción FEFO real) | Corregido, 5 corridas seguidas en verde |
| D-02 | Preparación del DAST | `GET /v3/api-docs` y Swagger UI → 500 (`NoSuchMethodError ControllerAdviceBean.<init>`) | springdoc 2.6.0 es incompatible con Spring Framework 6.2 (Boot 3.4.5); el baseline de ZAP en CI habría escaneado una página de error | springdoc 2.8.6; SAT-0 lo vigila | Corregido |

Nota SAT-9: el grupo `readiness` incluye `rabbit`, así que con el broker caído la instancia se marca *no lista* (503) aunque la Outbox permitiría seguir aceptando reservas. En una plataforma que retire tráfico por readiness, una caída del broker dejaría el servicio sin reservas. Decisión pendiente: quitar `rabbit` de readiness y vigilarlo con la alerta `OutboxBacklog`.
