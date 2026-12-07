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

kubectl apply -f k8s/infrastructure/keycloak-realm-configmap.yaml
kubectl apply -f k8s/infrastructure/keycloak.yaml
kubectl apply -f k8s/infrastructure/catalogue-db.yaml
kubectl apply -f k8s/infrastructure/manager-db.yaml
kubectl apply -f k8s/infrastructure/feedback-db.yaml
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
поэтому `feedback-service-metrics-client` не используется.

У гейтвея нет БД, в Eureka он **не регистрируется** (entrypoint), но читает реестр для `lb://`.
k8s-overlay `config/cloud/selmag-api-gateway/k8s/selmag-api-gateway-k8s.yml` переопределяет маршруты
на nip.io-хосты **без порта** (за ingress порт 80) и добавляет `PreserveHostHeader`: без него
SCG подменяет `Host` на адрес пода, springdoc строит из него server url, и Try-it-out в Swagger UI
уходит на cluster IP. Клиенту `catalogue-service-swagger-ui` в `realm-export.json` добавлен redirect URI
`http://catalogue.api.selmag.192.168.64.2.nip.io/swagger-ui/*`; после правки — перегенерация
ConfigMap Keycloak и `rollout restart` (раздел 3). Проверено: без токена — `401` от downstream,
вход `j.daniels` / `password` в Swagger UI через гейтвей → GET `200`, POST `201`, DELETE `204`.

Порядок: keycloak + БД → config-server → eureka-server → catalogue-service → manager-app → api-gateway → feedback-service → customer-app.

