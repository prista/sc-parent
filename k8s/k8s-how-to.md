# k8s-how-to.md — запуск сервисов selmag в minikube

Сейчас в кластере: `keycloak`, PostgreSQL (`StatefulSet`, БД `catalogue`), `config-server`,
`eureka-server`, `catalogue-service`.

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

> macOS 15+: если `minikube start` падает с `no route to host` — включите терминал/IDE в
> System Settings → Privacy & Security → **Local Network**.

## 2. Как выкатить любой сервис

1. собрать JAR и образ: `./mvnw -pl <module> -am clean package -DskipTests` + `docker compose build <service>`;
2. загрузить образ в кластер: `minikube image load selmag/<service>:26.1.1`;
3. применить манифест: `kubectl apply -f k8s/services/<service>-deployment.yaml`.

Без шага 2 под уйдёт в `ErrImagePull` (kubelet полезет на Docker Hub). `minikube image load`
принимает один образ за вызов.

Профили Spring заданы в манифестах:

| Сервис | Профиль |
|---|---|
| `config-server` | `git` — клонирует `https://github.com/prista/sc26-config.git` |
| `eureka-server` | `standalone` (единственный профиль) |
| `catalogue-service` | `cloud` — Eureka-клиент, `EUREKA_CLIENT_SERVICEURL_DEFAULTZONE=http://selmag-eureka-server-svc:8761/eureka/` |
| остальные сервисы | `standalone` |
| `keycloak` | Spring-профилей нет, запуск `start-dev --import-realm` |

## 3. config-server

```bash
./mvnw -pl config-server -am clean package -DskipTests
docker compose build config-server
minikube image load selmag/config-server:26.1.1
kubectl apply -f k8s/services/config-server-deployment.yaml
kubectl get pods -l app=selmag-config-server
```

Проверка (креды `config` / `config-password`):

```bash
curl -u config:config-password http://config.selmag.<ip>.nip.io/application/default
curl -u config:config-password http://config.selmag.<ip>.nip.io/selmag-catalogue-service/cloudconfig
```

`/selmag-config-server` → `404`: такого приложения в репозитории `sc26-config` нет.

## 4. eureka-server

```bash
./mvnw -pl eureka-server -am clean package -DskipTests
docker compose build eureka-server
minikube image load selmag/eureka-server:26.1.1
kubectl apply -f k8s/services/eureka-server-deployment.yaml
```

Дашборд: `http://eureka.selmag.<ip>.nip.io/`.

## 5. keycloak

Образ внешний (`quay.io/keycloak/keycloak:26.1.3`), собирать нечего. Чтобы не зависеть от
сети кластера, образ можно предварительно загрузить:

```bash
docker pull quay.io/keycloak/keycloak:26.1.3
minikube image load quay.io/keycloak/keycloak:26.1.3
```

Realm лежит в ConfigMap, который генерируется из экспорта:

```bash
kubectl create configmap selmag-keycloak-realm \
  --from-file=realm-export.json=config/keycloak/import/realm-export.json \
  --dry-run=client -o yaml > k8s/infrastructure/keycloak-realm-configmap.yaml

kubectl apply -f k8s/infrastructure/
```

После изменения `realm-export.json`: перегенерировать ConfigMap, `kubectl apply`, затем
`kubectl delete pod -l app=keycloak` (импорт идёт только при старте на пустой БД).

Realm остаётся одним общим файлом для localhost и k8s. Для k8s у клиента
`catalogue-service-swagger-ui` дополнительно зарегистрирован redirect URI
`http://catalogue.selmag.<ip>.nip.io/swagger-ui/*` — без него Swagger-логин через ingress
получил бы `400 Invalid parameter: redirect_uri`. `webOrigins: ["+"]` выводит origin из
валидных redirect URI, поэтому CORS для token endpoint работает автоматически.

Issuer зафиксирован в `KC_HOSTNAME`: `http://keycloak.selmag.<ip>.nip.io:30082/realms/selmag`.
Этот же URL прописан в env остальных сервисов. Проверка готовности realm (у Deployment нет
readiness-пробы):

```bash
until curl -fsS -o /dev/null \
  http://keycloak.selmag.<ip>.nip.io:30082/realms/selmag/.well-known/openid-configuration; do sleep 3; done
curl -fsS http://keycloak.selmag.<ip>.nip.io:30082/realms/selmag/.well-known/openid-configuration | jq -r .issuer
```

## 6. PostgreSQL для catalogue-service

```bash
docker pull postgres:17.4-alpine
minikube image load postgres:17.4-alpine
kubectl apply -f k8s/infrastructure/catalogue-db.yaml
kubectl rollout status statefulset/selmag-catalogue-db --timeout=120s
```

`StatefulSet selmag-catalogue-db` + headless `Service selmag-catalogue-db-svc` +
`volumeClaimTemplates`. Под называется `selmag-catalogue-db-0`, его PVC — 
`data-selmag-catalogue-db-0` (1Gi, storageClass `standard`): данные сохраняются между
перезапусками. Креды `catalogue` / `catalogue`, как в docker-compose.

## 7. catalogue-service

```bash
./mvnw -pl catalogue-service -am clean package -DskipTests
docker compose build catalogue-service
minikube image load selmag/catalogue-service:26.1.1
kubectl apply -f k8s/services/catalogue-service-deployment.yaml
kubectl rollout status deployment/selmag-catalogue-service-deployment --timeout=300s
```

Ключевые env (см. манифест): `SPRING_PROFILES_ACTIVE=cloud`, datasource на
`selmag-catalogue-db-svc:5432`, оба issuer-URI на `KC_HOSTNAME`, Eureka на
`http://selmag-eureka-server-svc:8761/eureka/`, SBA выключен, OTLP-экспорт tracing выключен
(`MANAGEMENT_TRACING_ENABLED` + `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENABLED`),
`KEYCLOAK_URI` — для OpenAPI/Swagger. Пробы — `tcpSocket: 8081`, потому что `/actuator/**`
требует `SCOPE_metrics` и анонимные HTTP-пробы получают 401.

Проверка API (токен берём у `catalogue-service-metrics-client`, у него в optional scopes есть
`view_catalogue` и `edit_catalogue`):

```bash
CAT=http://catalogue.selmag.<ip>.nip.io
KC=http://keycloak.selmag.<ip>.nip.io:30082/realms/selmag

curl -s -o /dev/null -w '%{http_code}\n' $CAT/catalogue-api/products    # 401

TOKEN=$(curl -s -X POST "$KC/protocol/openid-connect/token" \
  -d grant_type=client_credentials -d client_id=catalogue-service-metrics-client \
  -d client_secret=XzsC20nVY1uDO1xDAE1o7QsqkRqRyban -d scope=view_catalogue | jq -r .access_token)
curl -s -H "Authorization: Bearer $TOKEN" $CAT/catalogue-api/products  # []

TOKEN=$(curl -s -X POST "$KC/protocol/openid-connect/token" \
  -d grant_type=client_credentials -d client_id=catalogue-service-metrics-client \
  -d client_secret=XzsC20nVY1uDO1xDAE1o7QsqkRqRyban -d scope=edit_catalogue | jq -r .access_token)
curl -si -X POST $CAT/catalogue-api/products \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"title":"K8s product","details":"created in minikube"}'          # 201 + Location
```

Swagger: `http://catalogue.selmag.<ip>.nip.io/swagger-ui/index.html` (без port-forward).
URL-ы Keycloak в схеме берутся из `keycloak.uri`/`KEYCLOAK_URI` (`OpenApiConfig`), поэтому
Authorize ведёт на `keycloak.selmag.<ip>.nip.io:30082`, а возврат — на ingress.

Проверка регистрации в Eureka:

```bash
curl -s -H 'Accept: application/json' http://eureka.selmag.<ip>.nip.io/eureka/apps \
  | jq -r '.applications.application[].name'
```

## 8. Адреса

`<ip>` = `minikube ip` (сейчас `192.168.64.2`). Ingress-контроллер слушает порт 80 на IP ноды,
поэтому хосты — без порта.

| Компонент | URL | Доступ |
|---|---|---|
| `config-server` | `http://config.selmag.<ip>.nip.io/` | `config` / `config-password` |
| `eureka-server` | `http://eureka.selmag.<ip>.nip.io/` | без авторизации |
| `keycloak` | `http://keycloak.selmag.<ip>.nip.io:30082/` | `admin` / `admin` |
| `catalogue-service` | `http://catalogue.selmag.<ip>.nip.io/` | JWT (`view_catalogue` / `edit_catalogue`) |
| `catalogue-service` Swagger | `http://catalogue.selmag.<ip>.nip.io/swagger-ui/index.html` | Keycloak login |
| `catalogue-db` | `selmag-catalogue-db-svc:5432` | только внутри кластера |

## 9. Если что-то не так

| Симптом | Что делать |
|---|---|
| `ErrImagePull` / `ImagePullBackOff` | образ не загружен: `minikube image load ...`, затем `kubectl rollout restart deployment/...` |
| Ingress отдаёт `404` от nginx | `Host` не совпадает с `host` в манифесте; сверить `minikube ip` |
| `kubectl`: `connection refused` | кластер не запущен: `minikube start`; при `kubeconfig: Misconfigured` — `minikube update-context` |
| Сервис отвергает JWT / не стартует из-за issuer | `issuer-uri` в env должен совпадать с `KC_HOSTNAME`; проверить, что под резолвит и достаёт `.well-known/openid-configuration` по этому URL |
| Под `catalogue-service` не проходит readiness | пробы только `tcpSocket`; `/actuator/**` закрыт `SCOPE_metrics` и вернёт 401 |
| Swagger: `400 Invalid parameter: redirect_uri` | в realm нет redirect URI для ingress-хоста; добавить, перегенерировать ConfigMap, пересоздать под Keycloak |
| Изменения `realm-export.json` не применяются | импорт только на пустой БД: `kubectl delete pod -l app=keycloak` |
| Сервис падает на Flyway / БД недоступна | дождаться `selmag-catalogue-db-svc`; в манифесте есть initContainer `wait-for-db` |

Пауза: `minikube stop` (память возвращается macOS), продолжить — `minikube start`.
`minikube delete` удаляет деплойменты, образы и данные кластера.
