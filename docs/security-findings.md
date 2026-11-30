# Hallazgos de seguridad (DAST) y su tratamiento

**Entorno:** stack local de `docker compose` (equivalente a staging: misma imagen, PostgreSQL, RabbitMQ), cuentas y datos de prueba (`dev-*-key`, datos semilla V2). Nunca contra producción.
**Herramienta:** OWASP ZAP `ghcr.io/zaproxy/zaproxy:stable`, fecha 2026-11-28.
**Reportes:** `docs/evidence/zap/` (HTML + JSON de cada corrida).

| Corrida | Comando (resumen) | Resultado |
|---|---|---|
| 1. Baseline (pasivo), antes de corregir | `zap-baseline.py -t http://app:8080/v3/api-docs -a` | 0 FAIL, 6 WARN (`baseline-before-fixes.txt`) |
| 2. Baseline, después de Z-01..Z-03 | igual | 0 FAIL, 2 WARN informativos (`baseline.*`) |
| 3. API scan activo autenticado (`fulfillment`) con rate limit normal | `zap-api-scan.py -t contracts/openapi.yaml -f openapi` + `ZAP_AUTH_HEADER=X-Api-Key` | 0 alertas, 122 reglas OK, pero **1 286 respuestas 429** (`api-scan-ratelimited.*`): el limitador frenó buena parte del ataque |
| 4. API scan activo autenticado, `fulfillment` y `ops`, instancia aparte con límite elevado solo para el escaneo | igual, contra `si-dast` (`APP_RATELIMIT_CAPACITY=100000`) | 0 alertas, 122 reglas OK por cuenta; **0 respuestas 5xx** en ~4 600 peticiones (200: 1 000, 400: 1 600, 403: 806, 404: 808, 422: 422) (`api-scan-fulfillment.*`, `api-scan-ops.*`) |

## Triage

| ID | Regla ZAP | Severidad | Evidencia (no sensible) | Decisión | Corrección / justificación | Verificación | Responsable |
|---|---|---|---|---|---|---|---|
| Z-01 | 90022 Application Error Disclosure, 10023 Debug Error Messages | Baja | `GET /`, `/robots.txt`, `/sitemap.xml` → 500 `INTERNAL_ERROR`; también `DELETE /api/v1/inventory` (405) y `POST` con `text/plain` (415) respondían 500 | **Corregir** | `GlobalExceptionHandler`: las excepciones de Spring MVC que implementan `ErrorResponse` con estado 4xx se responden con ese estado en `problem+json`. Un 500 falso además dispara la alerta `HighErrorRate` y contamina métricas | `ReservationFlowIT.clientErrorsAreNot500AndCarrySecurityHeaders`; corrida 2 sin la alerta | _completar_ |
| Z-02 | 10021 X-Content-Type-Options Header Missing | Baja | `/v3/api-docs` sin `nosniff` | **Corregir** | `SecurityHeadersFilter` añade `X-Content-Type-Options: nosniff` a toda respuesta (también 401/403/429) | Mismo test; corrida 2 | _completar_ |
| Z-03 | 90004 Cross-Origin-Resource-Policy Missing | Baja | `/v3/api-docs` | **Corregir** | `Cross-Origin-Resource-Policy: same-origin` en `SecurityHeadersFilter` | Mismo test; corrida 2 | _completar_ |
| Z-04 | 10049 Non-Storable / Storable and Cacheable Content | Informativa | Respuestas de `/api/**` no almacenables; `/v3/api-docs` almacenable | **Aceptar** | Es el comportamiento buscado: `/api/**` lleva `Cache-Control: no-store` (stock y reservas no deben quedar en cachés intermedias); la definición OpenAPI es pública y puede cachearse | — | _completar_ |
| Z-05 | 90005 Sec-Fetch-* Header is Missing | Informativa | Peticiones sin `Sec-Fetch-Dest/Mode/Site/User` | **Aceptar (no aplica)** | Son cabeceras que envían los navegadores; los clientes de esta API son sistemas (fulfillment, consola de operación) con API key. No hay sesión por cookie que proteger de CSRF | — | _completar_ |
| Z-06 | (observación de la corrida 3) | — | 1 286 de las peticiones del escaneo activo recibieron 429 | **Aceptar y documentar** | El rate limit funciona como protección ante abuso. Para no perder cobertura, el DAST se repite contra una instancia aparte con el límite elevado (corrida 4) | Corrida 4 | _completar_ |

## Controles verificados fuera de ZAP

| Control | Cómo se verificó | Resultado |
|---|---|---|
| Autorización vertical (scope) | SAT-2b: `ops-console` (sin `inventory:reserve`) intenta reservar | 403 `problem+json` |
| Autenticación | SAT-2a, corrida 4 | Sin `X-Api-Key` → 401; clave inválida → 401 |
| Abuso de rate limit | 40 peticiones seguidas con la misma clave | 20 × 200 (ráfaga del token bucket), 17 × 429 con `Retry-After: 1` y `X-RateLimit-*` |
| Inyección (SQL, comandos, XSS reflejado) | Reglas activas de ZAP (corrida 4) | Sin alertas; SQL siempre con parámetros (`JdbcTemplate` con `?`) |
| Exposición de errores | Z-01 + `GlobalExceptionHandler` | 500 genérico con `requestId`, sin stack trace ni SQL |
| Log injection | `CorrelationIdFilter` acepta `X-Request-Id` solo si cumple `[A-Za-z0-9._-]{8,64}` | Revisión de código |
| Secretos | Claves `dev-*` solo para desarrollo; staging usa variables de entorno del gestor; `gitleaks` en CI | Revisión + job `secrets-scan` |

## Riesgos aceptados y conocidos

- **CVE en dependencias (Trivy, CI 2026-11-30):** el pipeline detectó 5 HIGH (pgjdbc, actuator) y 7 CRITICAL en la imagen (Tomcat, spring-webmvc). Se corrigieron 10 subiendo versiones (Spring Boot 3.5.16, pgjdbc 42.7.15, Tomcat 10.1.62). Los 2 restantes, `CVE-2026-47884` (RCE vía `XsltView`) y `CVE-2026-47890` (SSE con vistas), solo tienen parche en Spring Framework 7 (Boot 4). Se aceptan en `.trivyignore` porque la app no usa `XsltView`, `ViewResolver`, plantillas, `SseEmitter` ni WebFlux. Responsable: Demian Cruz. Revisión: al migrar a Boot 4 o antes del 2027-03-01.

- **Autorización horizontal:** las API keys identifican sistemas, no usuarios finales; no hay recursos "de otro usuario" que aislar más allá del scope. Si se agregan usuarios (OIDC/JWT), habría que filtrar reservas por cliente.
- **Rate limit en memoria por instancia:** con N réplicas el límite efectivo es N × límite (ADR 0003).
- **Peticiones sin credenciales no se limitan** (el 401 ocurre antes del limitador); mitigación esperada en el borde (proxy/WAF).
