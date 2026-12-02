# k8s-how-to.md — запуск сервисов selmag в minikube

Сейчас в кластере: `keycloak`, `config-server`, `eureka-server`.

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

Образ внешний (`quay.io/keycloak/keycloak:26.1.3`), собирать нечего. Realm лежит в ConfigMap,
который генерируется из экспорта:

```bash
kubectl create configmap selmag-keycloak-realm \
  --from-file=realm-export.json=config/keycloak/import/realm-export.json \
  --dry-run=client -o yaml > k8s/infrastructure/keycloak-realm-configmap.yaml

kubectl apply -f k8s/infrastructure/
```

После изменения `realm-export.json`: перегенерировать ConfigMap, `kubectl apply`, затем
`kubectl delete pod -l app=keycloak` (импорт идёт только при старте на пустой БД).

Issuer зафиксирован в `KC_HOSTNAME`: `http://keycloak.selmag.<ip>.nip.io:30082/realms/selmag`.
Этот же URL прописан в env остальных сервисов.

## 6. Адреса

`<ip>` = `minikube ip` (сейчас `192.168.64.2`). Ingress-контроллер слушает порт 80 на IP ноды,
поэтому хосты — без порта.

| Компонент | URL | Доступ |
|---|---|---|
| `config-server` | `http://config.selmag.<ip>.nip.io/` | `config` / `config-password` |
| `eureka-server` | `http://eureka.selmag.<ip>.nip.io/` | без авторизации |
| `keycloak` | `http://keycloak.selmag.<ip>.nip.io:30082/` | `admin` / `admin` |

## 7. Если что-то не так

| Симптом | Что делать |
|---|---|
| `ErrImagePull` / `ImagePullBackOff` | образ не загружен: `minikube image load ...`, затем `kubectl rollout restart deployment/...` |
| Ingress отдаёт `404` от nginx | `Host` не совпадает с `host` в манифесте; сверить `minikube ip` |
| `kubectl`: `connection refused` | кластер не запущен: `minikube start`; при `kubeconfig: Misconfigured` — `minikube update-context` |
| Сервис отвергает JWT / не стартует из-за issuer | `issuer-uri` в env должен совпадать с `KC_HOSTNAME` |

Пауза: `minikube stop` (память возвращается macOS), продолжить — `minikube start`.
`minikube delete` удаляет деплойменты, образы и данные кластера.
