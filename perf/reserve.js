// Carga controlada con k6 (resultados y entorno en docs/performance.md):
//   k6 run -e BASE_URL=http://localhost:8080 perf/reserve.js
//   docker run --rm --network smart-inventory_default -v "$PWD/perf:/perf" grafana/k6 run -e BASE_URL=http://app:8080 /perf/reserve.js
// Objetivo p95 (solo respuestas 2xx): consulta < 200 ms, reserva < 400 ms; errores < 1 %.
// Tasa de llegada constante (no VUs sin pausa): por defecto 8 req/s por escenario, por debajo del rate limit
// por cliente (10 req/s sostenido), para medir el trabajo real y no respuestas 429.
// La prueba de capacidad sube QUERY_RATE/RESERVE_RATE contra una instancia con el limite elevado.
// Precondicion: SKU con stock suficiente (SKU=SKU-PERF, ver docs/performance.md) para no medir 409.
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const SKU = __ENV.SKU || 'SKU-PERF';
const DURATION = __ENV.DURATION || '60s';
const rate = (name, def) => parseInt(__ENV[name] || def, 10);

export const options = {
  scenarios: {
    queries: {
      executor: 'constant-arrival-rate', rate: rate('QUERY_RATE', 8), timeUnit: '1s', duration: DURATION,
      preAllocatedVUs: 20, maxVUs: 200, exec: 'query',
    },
    commands: {
      executor: 'constant-arrival-rate', rate: rate('RESERVE_RATE', 8), timeUnit: '1s', duration: DURATION,
      preAllocatedVUs: 20, maxVUs: 200, exec: 'reserve',
    },
  },
  thresholds: {
    'http_req_duration{scenario:queries,expected_response:true}': ['p(95)<200'],
    'http_req_duration{scenario:commands,expected_response:true}': ['p(95)<400'],
    'http_req_failed': ['rate<0.01'],            // cualquier no-2xx (incluye 409/429) cuenta como falla
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function query() {
  const r = http.get(`${BASE}/api/v1/inventory?sku=${SKU}&size=10`,
    { headers: { 'X-Api-Key': __ENV.OPS_KEY || 'dev-ops-key' } });
  check(r, { 'consulta 200': (x) => x.status === 200 });
}

export function reserve() {
  const r = http.post(`${BASE}/api/v1/reservations`,
    JSON.stringify({ sku: SKU, location: 'BOD-UIO', quantity: 1, destination: 'PERF' }),
    { headers: {
      'X-Api-Key': __ENV.FULFILLMENT_KEY || 'dev-fulfillment-key',
      'Idempotency-Key': `perf-${__VU}-${__ITER}-${Date.now()}`,
      'Content-Type': 'application/json',
    } });
  check(r, { 'reserva 201': (x) => x.status === 201 });
}
