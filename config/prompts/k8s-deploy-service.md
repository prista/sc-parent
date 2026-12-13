# Промпт: выкатить сервис в minikube

> Подставь вместо `<SERVICE>` имя модуля (`customer-app`, `feedback-service`, ...) и
> уточни параметры в конце. Коммит не делать, если не попрошу.

## Контекст

В minikube (`vfkit`, containerd, ingress-nginx, node `192.168.64.2`) уже работают
`keycloak` (NodePort 30082, `KC_HOSTNAME=http://keycloak.selmag.192.168.64.2.nip.io:30082`),
`selmag-config-server`, `selmag-catalogue-service` и `selmag-manager-app`,
а также мониторинг: VictoriaMetrics с vmagent, Grafana, Loki и Tempo.
Эталонная реализация выката — `manager-app`: её манифесты, k8s-overlay и записи в
`k8s/k8s-how-to.md` надо повторить, а не изобретать заново.

## Задача

Выкатить `<SERVICE>` в этот кластер по принятой схеме и доказать работоспособность.

## Сначала прочитай (не пересказывай — это инструкция)

- `k8s/k8s-how-to.md` — пошаговый запуск кластера и сервисов;
- `CLAUDE.md`, раздел «Profile k8s (minikube)»;
- эталоны:
  - `k8s/services/manager-app-deployment.yaml` — Deployment + ClusterIP Service + Ingress + init-контейнеры;
  - `k8s/infrastructure/manager-db.yaml` — StatefulSet БД (headless Service, PVC, pg_isready);
  - `config/cloud/selmag-manager-app/k8s/selmag-manager-app-k8s.yml` — k8s-overlay;
- конфиг сервиса: `<module>/src/main/resources/application*.y*ml`,
  `config/cloud/selmag-<service>/`, `docker-compose.yaml` (образ, порт, БД).

Проверь состояние: `minikube status`, `minikube ip`, `kubectl get pods,svc,ingress -A`,
`docker info` (если Docker Desktop выключен — запусти его).

## Перед изменениями — согласуй

Ничего не создавай и не меняй, пока не перечислишь, что понял, и не задашь вопросы:

1. БД: отдельный StatefulSet по образцу catalogue/manager-db (или внешняя/не нужна)?
2. Keycloak: правим `realm-export.json` + перегенерация ConfigMap + `rollout restart` (эталон)
   или патч живого realm?
3. Нужен ли seed/init SQL?
4. Обновлять ли `k8s/k8s-how-to.md` и `CLAUDE.md`?

## Инварианты — повторять как в manager-app

- профиль `SPRING_PROFILES_ACTIVE=cloudconfig,k8s`;
  `SPRING_CLOUD_CONFIG_URI=http://config:config-password@selmag-config-server-svc:8888`;
- issuer-URI байт-в-байт = `KC_HOSTNAME`:
  `http://keycloak.selmag.<minikube-ip>.nip.io:30082/realms/selmag`;
- в k8s-overlay — только отличия от cloudconfig (datasource, оба issuer, tracing endpoint);
  креды, Keycloak-регистрация, SBA=false — из cloudconfig;
- Eureka в k8s не разворачивается: в Deployment задать `EUREKA_CLIENT_ENABLED=false` и
  `SPRING_CLOUD_LOADBALANCER_ENABLED=false`;
  межсервисные URI — прямые адреса k8s Service
  (`SELMAG_SERVICES_CATALOGUE_URI=http://selmag-<service>-svc:<port>`), **не** Eureka service-id;
- пробы только `tcpSocket` на порт приложения (`/actuator/**` закрыт `SCOPE_metrics`);
- tracing/OTLP export включить, если сервис трассируется:
  `management.tracing.export.enabled: true`, `management.tracing.export.otlp.enabled: true`,
  `management.opentelemetry.tracing.export.otlp.endpoint: http://selmag-tempo-svc:4318/v1/traces`,
  `transport: http`; sampling оставить из cloudconfig. Loki и Tempo уже в кластере;
  `LOKI=http://selmag-loki-svc:3100` задавать, если в сервисе есть Loki4j appender;
- init-контейнеры: `wait-for-db`; `wait-for-config-server` (curl `/selmag-<service>/cloudconfig,k8s`,
  grep по **значениям** — Config Server отвечает JSON); при OAuth-логине ещё `wait-for-keycloak`
  (`.well-known/openid-configuration`);
- образ `selmag/<service>:26.1.1`: `./mvnw -pl <module> -am clean package -DskipTests` →
  `docker compose build <service>` → `minikube image load` (реестра нет); после пересборки
  того же тега — `kubectl rollout restart` (иначе `IfNotPresent` оставит старый образ);
- при правке ConfigMap config-server — перегенерировать со **всеми** файлами (список в разделе 4
  `k8s/k8s-how-to.md`) и `rollout restart` (том обновляется асинхронно);
- при правке `realm-export.json` — перегенерировать `keycloak-realm-configmap.yaml`
  (`kubectl create configmap ... --dry-run=client -o yaml`) и `rollout restart` Keycloak
  (H2 эфемерна, realm переимпортируется);
- Keycloak-клиенту добавить `http://<service>.selmag.<minikube-ip>.nip.io/*` в `redirectUris`
  и web origin (если есть UI/login или Swagger UI);
- ingress host `<service>.selmag.<minikube-ip>.nip.io`; `replicas: 1`, если сессии in-memory.

## Сделай

Манифест(ы) в `k8s/`, k8s-overlay в `config/cloud/selmag-<service>/k8s/`, правки
realm/configmap при необходимости, обнови документацию. Собери образ, выкати и докажи:

- pod Running, config-server отдаёт k8s-значения, в логах нет попыток регистрации в Eureka;
- для UI — 302 на Keycloak с правильным `redirect_uri`, затем реальный вход через Playwright
  и успешный вызов зависимого сервиса (например, список товаров и создание/удаление товара);
- при наличии БД — Flyway history и схема.

## Ограничения

- Не менять бизнес-код, OAuth2-потоки, порты и `spring.application.name`.
- Не добавлять SBA или `keycloak.uri`, если сервис их не использует; `LOKI` — только
  при наличии `Loki4jAppender` в `logback.xml`.
- Не менять `docker-compose.yaml`, если образ и переменные уже подходят для k8s.
- Не коммитить.

## Параметры сервиса (проверь по коду, не угадывай)

| Параметр | Значение |
|---|---|
| Модуль / image | `<module>` / `selmag/<service>:26.1.1` |
| Порт | `<port>` |
| Blocking / reactive | `<...>` |
| БД | `<postgres/mongo/нет>` |
| Keycloak client | `<client-id>` (+ login / Swagger UI?) |
| UI / URL | `http://<service>.selmag.192.168.64.2.nip.io/...` |
| Зависит от | `<другие сервисы>` |

## Известные параметры оставшихся сервисов

- `customer-app`: порт 8083, reactive WebFlux, БД нет, Keycloak-клиент `customer-app`
  (`rootUrl http://localhost:8083`, redirect `/*`), вход `j.daniels`/`password`;
  вызывает `catalogue-service` и `feedback-service` (token relay), поэтому для избранного/отзывов
  нужен выкаченный `feedback-service`. Ingress host `customer.selmag.<ip>.nip.io`.
- `feedback-service`: порт 8084, reactive WebFlux, MongoDB (нужен StatefulSet/mongo по образцу
  `manager-db`), Keycloak-клиенты `feedback-service-metrics-client` (SBA, в k8s выключить)
  и `feedback-service-swagger-ui` (для Swagger UI добавить nip.io redirect URI). Ingress host
  `feedback.selmag.<ip>.nip.io`.
