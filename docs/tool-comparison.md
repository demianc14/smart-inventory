# GitHub Actions vs Jenkins (y dónde entra Argo CD)

**No compiten las tres en lo mismo.** GitHub Actions y Jenkins automatizan CI/CD: compilan, prueban, escanean y despliegan. Argo CD solo hace la entrega continua al estilo GitOps hacia Kubernetes: vigila un repositorio y sincroniza el clúster con él. Puede reemplazar el paso de despliegue, pero no el de build ni el de pruebas.

## Matriz aplicada a Smart Inventory

| Criterio | GitHub Actions | Jenkins | Argo CD |
|---|---|---|---|
| **Función en este proyecto** | Todo el pipeline de `.github/workflows/ci.yml`: gitleaks, `mvn verify` con Testcontainers, CodeQL, Trivy, imagen `sha-…` y SBOM, staging, smoke, rollback, ZAP | Lo mismo, escrito en un `Jenkinsfile` | Solo el despliegue: sincroniza un `Deployment` con el tag `sha-…` que deja el CI |
| **Facilidad de puesta en marcha** | Alta: un YAML en el repo y runners administrados. Las acciones (`gitleaks-action`, `codeql-action`, `trivy-action`, `zaproxy/action-baseline`) ya existen | Media-baja: hay que instalar el servidor, los plugins (Pipeline, Docker, credenciales) y agentes con Docker para Testcontainers | Baja sin clúster: exige Kubernetes, manifiestos o Helm, y operar Argo CD |
| **Trazabilidad** | Cada ejecución queda ligada al commit y al PR; los checks bloquean el merge con protección de rama; los artefactos (`test-reports`, `sbom-*`, `dast-report`) se guardan en la ejecución | Buena dentro de Jenkins, pero ligar el resultado al PR requiere plugins (GitHub Branch Source) | Excelente para despliegues: Git es la fuente de verdad, se ve qué versión está en el clúster y si hay *drift* |
| **Seguridad de credenciales** | *Secrets* por entorno (`staging`, `production-approval`) con revisores; `GITHUB_TOKEN` efímero con `permissions` mínimos por job; OIDC hacia nubes sin claves largas | Credentials store propio; el servidor es un objetivo de ataque (plugins desactualizados, ejecución de scripts) y hay que endurecerlo y parcharlo | Credenciales del clúster dentro del clúster (*pull*): el CI no necesita acceso a Kubernetes |
| **Dependencia de infraestructura** | Ninguna propia; depende de GitHub y de las cuotas de minutos del plan | Total: servidor, agentes, backups, actualizaciones | Clúster Kubernetes + Argo CD |
| **Costo operativo** | Bajo (gratis en repos públicos; cuota en privados) | Alto en horas de mantenimiento, aunque el software es gratis | Alto si no existe ya un clúster |
| **Adecuación a la escala educativa (4 sprints, equipo pequeño)** | **Alta**: el esfuerzo se va a pruebas y controles, no a operar la herramienta | Baja: operar Jenkins consume el tiempo que pide la rúbrica para DevSecOps | Baja: staging en Render/Docker no es Kubernetes |

## Cómo se vería cada una en este repo
- **Actions (implementado):** `ci.yml` con los jobs `secrets-scan`, `build-test`, `sast`, `sca`, `package`, `deploy-staging` (smoke + rollback al último tag bueno), `dast-sat` y `release`.
- **Jenkins (equivalente, no implementado):** un `Jenkinsfile` declarativo con `stages` equivalentes, `withCredentials` para las claves de staging y un agente con Docker; para el gate de PR habría que reportar el estado a GitHub.
- **Argo CD (solo si el destino fuera Kubernetes):** el job `deploy-staging` dejaría de llamar al deploy hook y pasaría a hacer commit del nuevo tag en un repo de manifiestos. Argo CD sincroniza y el rollback se hace revirtiendo ese commit.

## Decisión
**GitHub Actions como pipeline principal.** El repositorio ya está en GitHub, el gate de PR sale sin configuración extra y el entorno `staging` guarda los secretos. Además no hay servidor que mantener. Jenkins solo se justificaría si el curso exigiera CI propio *on-premise*. Argo CD, solo si staging se moviera a Kubernetes.

Fuentes: docs.github.com/actions · jenkins.io/doc · argo-cd.readthedocs.io · infografía del curso "Comparación GitHub Actions, Jenkins y Argo CD".
