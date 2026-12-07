# k8s-how-to.md — запуск сервисов selmag в minikube

## 0. Инструменты

```bash
brew install minikube kubectl vfkit
minikube version && kubectl version --client && vfkit --version
```

Драйвер — `vfkit`, рантайм кластера — containerd, поэтому образы попадают в кластер только
через `minikube image load` (реестра нет). Docker нужен, чтобы собирать образы на хосте.

## 1. Запуск кластера

```bash
minikube start \
  --driver=vfkit \
  --cpus=6 \
  --memory=10240 \
  --disk-size=60g \
  --container-runtime=containerd \
  --kubernetes-version=v1.37.0
```

Чтобы не набирать флаги каждый раз (один раз):

```bash
minikube config set driver vfkit
minikube config set cpus 6
minikube config set memory 10240
minikube config set disk-size 60g
```

Проверка:

```bash
minikube status          # Control Plane / host / kubelet / apiserver → Running
kubectl get nodes -o wide
minikube ip              # например 192.168.64.2
minikube ssh -- free -h
```

Нужен ingress: `minikube addons enable ingress`.

## 2. Профили

| Сервис | Профиль |
|---|---|
| `config-server` | `standalone,native` |
| `eureka-server` | `standalone` |
| `catalogue-service`, `manager-app`, `api-gateway`, `customer-app`, `feedback-service` | `cloudconfig,k8s` |
| `keycloak` | — (`start-dev --import-realm`) |
| `admin-server` | в k8s не запускаем |

`cloudconfig` включает config-клиент и приносит базу, `k8s` — только отличия кластера
(datasource, оба issuer-URI, `keycloak.uri`, Eureka). Порядок важен: последний выигрывает.
У `manager-app` k8s-профиль дополнительно задаёт `server.forward-headers-strategy: framework`,
чтобы за ingress `redirect_uri` для OAuth строился от внешнего хоста.

## 3. Инфраструктура

```bash
docker pull postgres:17.4-alpine             && minikube image load postgres:17.4-alpine
docker pull mongo:8                          && minikube image load mongo:8
docker pull quay.io/keycloak/keycloak:26.1.3 && minikube image load quay.io/keycloak/keycloak:26.1.3
docker pull curlimages/curl:8.10.1           && minikube image load curlimages/curl:8.10.1
docker pull victoriametrics/victoria-metrics:v1.158.0 && minikube image load victoriametrics/victoria-metrics:v1.158.0
docker pull victoriametrics/vmagent:v1.158.0          && minikube image load victoriametrics/vmagent:v1.158.0
docker pull grafana/grafana:13.3.0                    && minikube image load grafana/grafana:13.3.0
docker pull grafana/loki:3.6.20                       && minikube image load grafana/loki:3.6.20
docker pull grafana/tempo:3.1.1                       && minikube image load grafana/tempo:3.1.1

kubectl apply -f k8s/infrastructure/keycloak-realm-configmap.yaml
kubectl apply -f k8s/infrastructure/keycloak.yaml
kubectl apply -f k8s/infrastructure/catalogue-db.yaml
kubectl apply -f k8s/infrastructure/manager-db.yaml
kubectl apply -f k8s/infrastructure/feedback-db.yaml
kubectl apply -f k8s/infrastructure/victoria-metrics.yaml

# секрет клиента victoria-metrics для vmagent: берём из realm export, в git не храним
VM_CLIENT_SECRET=$(python3 -c "import json; print(next(c['secret'] for c in json.load(open('config/keycloak/import/realm-export.json'))['clients'] if c['clientId'] == 'victoria-metrics'))")
kubectl create secret generic selmag-victoria-metrics-client \
  --from-literal=client-secret="$VM_CLIENT_SECRET" \
  --dry-run=client -o yaml | kubectl apply -f -
kubectl apply -f k8s/infrastructure/vmagent.yaml
kubectl apply -f k8s/infrastructure/loki.yaml
kubectl apply -f k8s/infrastructure/tempo.yaml

# Grafana: provisioning (datasource VM + Loki + Tempo + JVM-дашборд) генерируется из config/grafana
kubectl create configmap selmag-grafana-config \
  --from-file=datasources.yml=config/grafana/k8s/datasources.yml \
  --from-file=dashboards.yml=config/grafana/provisioning/dashboards/dashboards.yml \
  --from-file=jvm-micrometer.json=config/grafana/dashboards/jvm-micrometer.json \
  --dry-run=client -o yaml > k8s/infrastructure/grafana-configmap.yaml
kubectl apply -f k8s/infrastructure/grafana-configmap.yaml
kubectl apply -f k8s/infrastructure/grafana.yaml
```

Если менялся `config/keycloak/import/realm-export.json` (например, добавился redirect URI
для нового ingress), ConfigMap надо перегенерировать и перезапустить Keycloak: H2 эфемерна,
рестарт переимпортирует realm из ConfigMap.

```bash
kubectl create configmap selmag-keycloak-realm \
  --from-file=config/keycloak/import/realm-export.json \
  --dry-run=client -o yaml > k8s/infrastructure/keycloak-realm-configmap.yaml
kubectl apply -f k8s/infrastructure/keycloak-realm-configmap.yaml
kubectl rollout restart deployment/keycloak-deployment
kubectl rollout status deployment/keycloak-deployment
```

## 4. config-server

```bash
./mvnw -pl config-server -am clean package -DskipTests
docker compose build config-server
minikube image load selmag/config-server:26.1.1

kubectl create configmap selmag-config-server-config \
  --from-file=config/cloud/selmag-api-gateway/cloudconfig/selmag-api-gateway-cloudconfig.yml \
  --from-file=config/cloud/selmag-api-gateway/k8s/selmag-api-gateway-k8s.yml \
  --from-file=config/cloud/selmag-catalogue-service/cloudconfig/selmag-catalogue-service-cloudconfig.yml \
  --from-file=config/cloud/selmag-catalogue-service/k8s/selmag-catalogue-service-k8s.yml \
  --from-file=config/cloud/selmag-customer-app/cloudconfig/selmag-customer-app-cloudconfig.yml \
  --from-file=config/cloud/selmag-customer-app/k8s/selmag-customer-app-k8s.yml \
  --from-file=config/cloud/selmag-feedback-service/cloudconfig/selmag-feedback-service-cloudconfig.yml \
  --from-file=config/cloud/selmag-feedback-service/k8s/selmag-feedback-service-k8s.yml \
  --from-file=config/cloud/selmag-manager-app/cloudconfig/selmag-manager-app-cloudconfig.yml \
  --from-file=config/cloud/selmag-manager-app/k8s/selmag-manager-app-k8s.yml \
  --dry-run=client -o yaml > k8s/infrastructure/config-server-configmap.yaml

kubectl apply -f k8s/infrastructure/config-server-configmap.yaml
kubectl apply -f k8s/services/config-server-deployment.yaml
# том ConfigMap обновляется асинхронно — перезапуск гарантирует, что сервер отдаёт новый файл
kubectl rollout restart deployment/selmag-config-server-deployment
kubectl rollout status deployment/selmag-config-server-deployment
```

Правка любого файла из `config/cloud/**` (например, включение экспорта в Tempo) действует
только после перегенерации этой ConfigMap и рестарта config-server. Приложения читают
remote-конфиг при старте, поэтому после смены их k8s-профиля нужен ещё
`kubectl rollout restart deployment/selmag-<service>-deployment` для каждого затронутого
сервиса.

## 5. eureka-server

```bash
./mvnw -pl eureka-server -am clean package -DskipTests
docker compose build eureka-server
minikube image load selmag/eureka-server:26.1.1
kubectl apply -f k8s/services/eureka-server-deployment.yaml
```

## 6. catalogue-service

```bash
./mvnw -pl catalogue-service -am clean package -DskipTests
docker compose build catalogue-service
minikube image load selmag/catalogue-service:26.1.1
kubectl apply -f k8s/services/catalogue-service-deployment.yaml
```

## 7. manager-app

```bash
./mvnw -pl manager-app -am clean package -DskipTests
docker compose build manager-app
minikube image load selmag/manager-app:26.1.1
kubectl apply -f k8s/services/manager-app-deployment.yaml
kubectl rollout status deployment/selmag-manager-app-deployment
```

UI: `http://manager.selmag.192.168.64.2.nip.io/` (вход `j.dewar` / `password`).
Ingress-хост обязан быть в `redirectUris`/`webOrigins` клиента `manager-app` в
`realm-export.json` (см. раздел 3). `seed-data.sql` в кластере не запускается:
аутентификация делегирована Keycloak, Flyway сам создаёт схему `user_management`.

## 8. api-gateway

```bash
./mvnw -pl api-gateway -am clean package -DskipTests
docker compose build api-gateway
minikube image load selmag/api-gateway:26.1.1
kubectl apply -f k8s/services/api-gateway-deployment.yaml
kubectl rollout status deployment/selmag-api-gateway-deployment
```

Гейтвей — единственная публичная точка входа для REST; оба хоста ведут на него, а маршрут
выбирается `Host`-предикатом:

- `http://catalogue.api.selmag.192.168.64.2.nip.io/catalogue-api/products` — `catalogue-service`;
- `http://feedback.api.selmag.192.168.64.2.nip.io/api/v1/feedback-api/...` — `feedback-service`
  (после его выката, раздел 10; до этого гейтвей отвечает `503` — маршрут есть, инстансов в Eureka нет);
- Swagger UI: `http://catalogue.api.selmag.192.168.64.2.nip.io/swagger-ui/index.html`.

`manager-app` и `customer-app` через гейтвей не ходят — у них свои ingress и login.

## 9. customer-app

```bash
./mvnw -pl customer-app -am clean package -DskipTests
docker compose build customer-app
minikube image load selmag/customer-app:26.1.1
kubectl apply -f k8s/services/customer-app-deployment.yaml
kubectl rollout status deployment/selmag-customer-app-deployment
```

UI: `http://customer.selmag.192.168.64.2.nip.io/customer/products/list` (вход `j.daniels` /
`password`). Хост добавлен в `redirectUris`/`webOrigins` клиента `customer-app` в
`realm-export.json` (см. раздел 3): одного относительного `/*` недостаточно, потому что
Keycloak подставляет к нему `rootUrl` (`http://localhost:8083`). БД у сервиса нет, seed SQL
не нужен. `server.forward-headers-strategy: framework` в k8s-overlay нужен, чтобы за ingress
WebFlux строил `redirect_uri` от внешнего хоста (для реактивного стека это
`ForwardedHeaderTransformer`).

`customer-app` ходит в `feedback-service` за избранным и отзывами: страница товара и избранное
работают после выката `feedback-service` (раздел 10).

## 10. feedback-service

MongoDB поднимается из `k8s/infrastructure/feedback-db.yaml` (раздел 3).

```bash
./mvnw -pl feedback-service -am clean package -DskipTests
docker compose build feedback-service
minikube image load selmag/feedback-service:26.1.1
kubectl apply -f k8s/services/feedback-service-deployment.yaml
kubectl rollout status deployment/selmag-feedback-service-deployment
```

Swagger UI: `http://feedback.selmag.192.168.64.2.nip.io/swagger-ui/index.html` (Authorize —
вход `j.daniels` / `password`). Клиенту `feedback-service-swagger-ui` в `realm-export.json`
добавлены nip.io redirect URI (`/swagger-ui/*`, `/webjars/swagger-ui/*`) и web origin
(см. раздел 3). В k8s-overlay задан `keycloak.uri`: `@SecurityScheme` в приложении раньше
хардкодил localhost, теперь authorize/token URL приходят из этого свойства. REST доступен и
через `http://feedback.api.selmag.192.168.64.2.nip.io/api/v1/feedback-api/...` (маршрут
api-gateway оживает по регистрации в Eureka). SBA-клиент в k8s выключен (из cloudconfig),
поэтому `feedback-service-metrics-client` не используется. Метрики пода скрапит центральный
`vmagent` по аннотациям `prometheus.io/*` (раздел 11).

У гейтвея нет БД, в Eureka он **не регистрируется** (entrypoint), но читает реестр для `lb://`.
k8s-overlay `config/cloud/selmag-api-gateway/k8s/selmag-api-gateway-k8s.yml` переопределяет маршруты
на nip.io-хосты **без порта** (за ingress порт 80) и добавляет `PreserveHostHeader`: без него
SCG подменяет `Host` на адрес пода, springdoc строит из него server url, и Try-it-out в Swagger UI
уходит на cluster IP. Клиенту `catalogue-service-swagger-ui` в `realm-export.json` добавлен redirect URI
`http://catalogue.api.selmag.192.168.64.2.nip.io/swagger-ui/*`; после правки — перегенерация
ConfigMap Keycloak и `rollout restart` (раздел 3). Проверено: без токена — `401` от downstream,
вход `j.daniels` / `password` в Swagger UI через гейтвей → GET `200`, POST `201`, DELETE `204`.

## 11. Метрики: центральный vmagent → VictoriaMetrics (push)

Метрики всех пяти сервисов собирает один `vmagent` Deployment
(`k8s/infrastructure/vmagent.yaml`):

- находит поды через `kubernetes_sd_configs` (`role: pod`, namespace `default`); RBAC Role
  разрешает только `get/list/watch pods`;
- скрапит только поды с аннотациями `prometheus.io/scrape: "true"`, порт и путь берёт из
  `prometheus.io/port` и `prometheus.io/path` (проставлены в манифестах сервисов);
- получает OAuth2-токен клиентом `victoria-metrics` (scope `metrics`) — `/actuator/**`
  закрыт `SCOPE_metrics`;
- пишет в `selmag-victoria-metrics-svc:8428/api/v1/write` (VM —
  `k8s/infrastructure/victoria-metrics.yaml`, NodePort `30428`), буферизуя данные на диск
  (`-remoteWrite.tmpDataPath`), если VM недоступна.

Метки: `application` и `app` — из метки пода `app`, `pod` — имя пода, `namespace`;
`instance` — имя сервиса (не IP и не имя пода, чтобы пересоздание подов не плодило новые
значения в дашбордах). `pod` при rollout меняется — это неизбежно для pod-based discovery.

Проверка:

```bash
kubectl get pods -l app=selmag-vmagent          # 1/1 Running
kubectl port-forward svc/selmag-vmagent-svc 8429:8429 &
curl -s localhost:8429/targets                  # job=selmag_services (5/5 up)
curl -sG "http://$(minikube ip):30428/api/v1/query" \
  --data-urlencode 'query=up{job="selmag_services"}'
```

UI: `http://$(minikube ip):30428/vmui/`.

Важно: ConfigMap не подхватывается автоматически — после правки
`selmag-vmagent-config` нужен `kubectl rollout restart deployment/selmag-vmagent-deployment`.
Клиентский секрет — Secret `selmag-victoria-metrics-client` (создаётся командой из раздела 3,
в манифестах его нет), подставляется в promscrape.yaml через `%{VM_CLIENT_SECRET}`.

Ограничения демо:

- `emptyDir` у VM и vmagent — метрики и буфер теряются при удалении пода;
- Secret создаётся вручную из `realm-export.json`; в реальном проекте его выдаёт внешний
  secret store;
- альтернатива, если VM недоступна из подов, — sidecar `vmagent` в каждом поде
  (скрапит localhost и пушит сам), но тогда конфиг и контейнер дублируются на каждый сервис.

## 12. Grafana

Grafana 13.3.0 (та же версия, что в `docker-compose.yaml`) развёрнута из
`k8s/infrastructure/grafana.yaml`: PVC 1Gi, Deployment, ClusterIP Service и Ingress
`grafana.selmag.192.168.64.2.nip.io`.

- Вход: `admin` / `admin` — Grafana попросит сменить пароль; новый сохранится на PVC.
- Provisioning из ConfigMap `selmag-grafana-config` (генерируется командой из раздела 3):
  - datasource **VictoriaMetrics** — UID `prometheus` (на него ссылаются панели),
    URL `http://selmag-victoria-metrics-svc:8428`; k8s-вариант лежит в
    `config/grafana/k8s/datasources.yml`;
  - datasource **loki** — UID `loki` (на него ссылается панель логов),
    URL `http://selmag-loki-svc:3100`;
  - datasource **tempo** — UID `tempo` (трейсы), URL `http://selmag-tempo-svc:3200`;
  - JVM-дашборд `jvm-micrometer` в папке `selmag` — общий
    `config/grafana/dashboards/jvm-micrometer.json`;
  - provider — общий `config/grafana/provisioning/dashboards/dashboards.yml`.
- Панель `logs loki` работает, когда приложения шлют логи в Loki (раздел 13).
- Состояние (`grafana.db`) — на PVC `selmag-grafana-pvc`. `standard` в minikube — hostPath,
  `fsGroup` к нему не применяется, поэтому initContainer делает `chown 472:0`.

После правки provisioning-файлов перегенерируйте ConfigMap (команда в разделе 3) и
перезапустите Deployment — datasource'ы читаются только на старте:

```bash
kubectl apply -f k8s/infrastructure/grafana-configmap.yaml
kubectl rollout restart deployment/selmag-grafana-deployment
```

Проверка:

```bash
kubectl get pod -l app=selmag-grafana          # 1/1 Running
kubectl get pvc selmag-grafana-pvc             # Bound
curl -s http://grafana.selmag.192.168.64.2.nip.io/api/health
curl -s -u admin:admin http://grafana.selmag.192.168.64.2.nip.io/api/datasources/uid/prometheus/health
curl -s -u admin:admin http://grafana.selmag.192.168.64.2.nip.io/api/datasources/uid/loki/health
curl -s -u admin:admin http://grafana.selmag.192.168.64.2.nip.io/api/datasources/uid/tempo/health
curl -s -u admin:admin 'http://grafana.selmag.192.168.64.2.nip.io/api/search?query=JVM'
```

## 13. Loki

Логи приложений собирает Loki 3.6.20 (`k8s/infrastructure/loki.yaml`): ConfigMap
`selmag-loki-config`, PVC `selmag-loki-pvc` 1Gi, Deployment `selmag-loki-deployment`
и ClusterIP Service `selmag-loki-svc:3100`.

- Приложения шлют логи через `Loki4jAppender` из `logback.xml`, который включается
  переменной `LOKI`; в пяти манифестах `k8s/services/*-deployment.yaml` задано
  `LOKI=http://selmag-loki-svc:3100` (у `config-server`/`eureka-server` appender'а нет,
  `admin-server` в k8s не запускается).
- Метки потока: `app` (`selmag-…`, совпадает с переменной `application` дашборда),
  `host` (имя пода), `level`, `service_name`.
- Конфиг: filesystem storage в `/loki`, schema v13/TSDB, retention 7 дней (compactor),
  `auth_enabled: false`; наружу Loki не публикуем — только ClusterIP и port-forward.
- `standard` в minikube — hostPath, `fsGroup` не применяется, поэтому initContainer
  (образ `curlimages/curl`) делает `chown -R 10001:0 /loki`. В образе самого Loki нет
  `/bin/sh` (distroless), поэтому `kubectl exec ... sh` не сработает — отладка через HTTP.
- Loki4j батчит записи: по умолчанию отправка раз в 60 секунд (или 1000 строк),
  поэтому свежие логи появляются не мгновенно.

После правки `selmag-loki-config` нужен `kubectl rollout restart deployment/selmag-loki-deployment`.

Проверка:

```bash
kubectl get pod -l app=selmag-loki             # 1/1 Running
kubectl get pvc selmag-loki-pvc                # Bound
kubectl port-forward svc/selmag-loki-svc 3100:3100
# в другом терминале:
curl -s http://localhost:3100/ready
curl -s http://localhost:3100/loki/api/v1/labels
curl -sG http://localhost:3100/loki/api/v1/query_range \
  --data-urlencode 'query={app="selmag-manager-app"}' --data-urlencode 'limit=3'
```

В Grafana: JVM (Micrometer) → панель `logs loki`; `application` — например
`selmag-manager-app`.

## 14. Tempo

Трейсы собирает Tempo 3.1.1 (`k8s/infrastructure/tempo.yaml`): ConfigMap
`selmag-tempo-config`, PVC `selmag-tempo-pvc` 1Gi, Deployment `selmag-tempo-deployment`,
ClusterIP Service `selmag-tempo-svc` с портами `3200` (query API), `4317` (OTLP gRPC),
`4318` (OTLP HTTP).

- Конфиг: local storage в `/var/tempo` (`wal`/`blocks`), OTLP-приёмники на `0.0.0.0`,
  retention 7 дней (`backend_worker.compaction.block_retention` — ключ Tempo 3.x),
  reporting выключен, metrics generator нет.
- Экспорт включается в k8s-профилях четырёх сервисов
  (`config/cloud/selmag-{catalogue-service,manager-app,customer-app,feedback-service}/k8s/*.yml`):
  `management.tracing.export.enabled: true`, `management.tracing.export.otlp.enabled: true`,
  `management.opentelemetry.tracing.export.otlp.endpoint: http://selmag-tempo-svc:4318/v1/traces`,
  `transport: http`. Sampling остаётся `0.1` из cloudconfig — трейсы редкие, для проверки
  сгенерируйте несколько десятков запросов.
- `api-gateway` не трассируется (нет OTel-стартера), `admin-server` в k8s не запускается.
- `standard` — hostPath, `fsGroup` не применяется, UID образа `10001`, образ distroless:
  initContainer `curlimages/curl` делает `chown -R 10001:0 /var/tempo`; `kubectl exec ... sh`
  в Tempo не работает — только HTTP.
- После правки `config/cloud/**` — перегенерация `selmag-config-server-config` (раздел 4),
  рестарт config-server и перезапуск затронутых сервисов. После правки
  `selmag-tempo-config` — `kubectl rollout restart deployment/selmag-tempo-deployment`.
- Grafana → Explore → datasource `tempo`: Search по Service Name или TraceQL
  `{resource.service.name="selmag-manager-app"}`. Экспортёр батчит ~5 с, Tempo индексирует
  до минуты.

Проверка:

```bash
kubectl get pod -l app=selmag-tempo            # 1/1 Running
kubectl get pvc selmag-tempo-pvc               # Bound
kubectl port-forward svc/selmag-tempo-svc 3200:3200
# в другом терминале:
curl -s http://localhost:3200/ready
curl -s 'http://localhost:3200/api/search?limit=5'
curl -sG http://localhost:3200/api/search \
  --data-urlencode 'tags=service.name=selmag-manager-app'
```

Порядок: keycloak + БД → config-server → eureka-server → catalogue-service → manager-app → api-gateway → feedback-service → customer-app → VictoriaMetrics/vmagent → Loki → Tempo → Grafana.

