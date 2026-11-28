# Rendimiento (SAT-10)

## Objetivo
| Operación | Caso | Objetivo p95 | Error rate |
|---|---|---|---|
| Consulta | `GET /api/v1/inventory?sku=…&size=10` | < 200 ms | < 1 % |
| Comando | `POST /api/v1/reservations` (1 u., FEFO, bloqueo pesimista, Outbox) | < 400 ms | < 1 % |

Los umbrales de k6 se calculan **solo sobre respuestas 2xx** (`expected_response:true`); cualquier 409/429 cuenta como falla. Así no se mide la latencia de rechazos baratos.

## Entorno
- Apple M4 (10 núcleos), 16 GB; Docker (OrbStack) con 10 CPU / 8 GB para contenedores.
- `docker compose` local: app (imagen del `Dockerfile`, JRE 21), PostgreSQL 16, RabbitMQ 3.13, Jaeger (trazas al 100 %), Prometheus, Grafana.
- k6 `grafana/k6:0.54.0` en la misma red de Docker (sin pasar por el puerto publicado).
- Datos: SKU de prueba con un solo lote grande, para que la reserva no termine en 409 por falta de stock:
  ```sql
  insert into batch (sku, location, lot_code, expires_on, physical, reserved)
  values ('SKU-PERF','BOD-UIO','P-1', current_date + 365, 1000000, 0);
  ```
  Un solo lote es el **peor caso** para el bloqueo pesimista: todas las reservas compiten por la misma fila (`select … for update`).

## Resultados (2026-11-28)

| Corrida | Carga | Peticiones | Consulta p50 / p95 / p99 | Reserva p50 / p95 / p99 | Errores | Archivo |
|---|---|---|---|---|---|---|
| A. Dentro del límite por cliente | 8 consultas/s + 8 reservas/s, 60 s | 962 (16 req/s) | 5,2 / 9,3 / 13,2 ms | 10,3 / 19,6 / 25,9 ms | 0 % | `evidence/k6-within-limit.*` |
| B. Capacidad (límite elevado en instancia aparte) | 200 consultas/s + 100 reservas/s, 60 s | 18 000 (300 req/s) | 0,46 / 1,9 / 4,4 ms | 2,4 / 6,0 / 13,1 ms | 0 % | `evidence/k6-capacity.*` |

Ambas corridas cumplen los objetivos con mucho margen. Máximos observados: 102 ms (A) y 179 ms (B), aislados.

**Integridad después de la carga** (consulta SQL directa):
`batch.reserved = 6 481`, suma de `reservation_line` = 6 481, eventos `inventory.stock-reserved` en Outbox = 6 481, Outbox sin publicar = 0. Ninguna reserva perdida ni duplicada, y el saldo nunca superó lo físico.

## Lectura de los resultados
- La corrida A representa a **un** cliente que respeta su límite (10 req/s sostenido por API key). Con el límite normal, más carga desde la misma clave solo produce 429, que es lo esperado (ver `docs/security-findings.md`, Z-06).
- La corrida B mide capacidad del servicio: se levantó una segunda instancia de la misma imagen con `APP_RATELIMIT_CAPACITY=100000` y `APP_RATELIMIT_REFILLPERSECOND=100000`, que solo sirvió para esta medición.
- La latencia de B salió **menor** que la de A pese a tener 19 veces más carga. No lo investigué; las causas probables son que el JIT ya estaba caliente y que la CPU sube su frecuencia con carga sostenida. Para un informe formal, repetir cada corrida 3 veces y descartar los primeros 10 s.
- Límite de esta medición: todo corre en la misma máquina (generador de carga incluido), sin latencia de red real. En staging (Render/Codespaces) se esperan valores mayores.

## Cómo repetir
```bash
APP_PORT=8081 docker compose up -d --build
docker compose exec -T postgres psql -U inventory -c "insert into batch (sku, location, lot_code, expires_on, physical, reserved) values ('SKU-PERF','BOD-UIO','P-1', current_date + 365, 1000000, 0)"
docker run --rm --network smart-inventory_default -v "$PWD/perf:/perf" grafana/k6:0.54.0 run -e BASE_URL=http://app:8080 /perf/reserve.js
```
Para la corrida B, añadir `-e QUERY_RATE=200 -e RESERVE_RATE=100` y apuntar a una instancia con el límite elevado.
