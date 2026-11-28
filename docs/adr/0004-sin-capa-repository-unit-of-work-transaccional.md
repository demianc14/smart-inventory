# ADR-0004 · Unit of Work con `@Transactional`, sin capa *Repository* separada

**Estado:** aceptada (revisable) · **Historias:** US-02, US-03

**Contexto.** La rúbrica sugiere Repository / Unit of Work. Los casos de uso usan SQL explícito con `JdbcTemplate`: alrededor de 23 llamadas en 9 clases (`ReservationService` concentra 7, entre ellas el `SELECT … FOR UPDATE` de ADR-0002).

**Decisión.** La **Unit of Work** es la transacción del caso de uso (`@Transactional` en `ReservationService.reserve`, `ReplenishmentService.approve` y en los consumidores). Dentro de esa frontera se escriben el cambio de dominio, la clave de idempotencia y el evento de Outbox (`OutboxWriter` exige `Propagation.MANDATORY`). **No** se agrega una interfaz *Repository* por tabla.

**Por qué.** El SQL es la parte importante de la lógica: el orden de bloqueo `expires_on, id`, `on conflict … where status = 'OPEN'` y el `CHECK (reserved <= physical)`. Esconderlo detrás de un repositorio genérico no lo simplifica, y la regla de negocio que conviene probar sin BD (FEFO, punto de reorden) ya está aislada en `domain` mediante Strategy.

**Costos aceptados.**
- `application` depende de `JdbcTemplate` (infraestructura). Es una violación parcial de DIP: los casos de uso no se pueden probar con un doble en memoria; se prueban con PostgreSQL real (`ReservationFlowIT`, Testcontainers).
- El SQL de un mismo agregado (p. ej. `batch`) está repartido entre servicios.

**Cuándo revertir.** Si aparece un segundo almacenamiento, otro agregado con reglas propias, o si las pruebas de los casos de uso con Testcontainers se vuelven lentas: extraer `BatchRepository` (`lockAssignable`, `addReserved`) y `SuggestionRepository` como puertos en `application`, con adaptadores JDBC.

**Prueba del beneficio de la UoW.** `ReservationFlowIT.rejectedReservationRollsBackEverything`: ante `InsufficientStockException` se revierten la reserva, la clave de idempotencia y el evento de Outbox; el cliente puede reintentar con la misma clave.
