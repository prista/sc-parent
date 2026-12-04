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
| `catalogue-service` | `cloudconfig,k8s` |
| `manager-app`, `customer-app`, `feedback-service`, `api-gateway` | `standalone` (пока не выкачены в k8s) |
| `keycloak` | — (`start-dev --import-realm`) |
| `admin-server` | в k8s не запускаем |

`cloudconfig` включает config-клиент и приносит базу, `k8s` — только отличия кластера
(datasource, оба issuer-URI, `keycloak.uri`, Eureka). Порядок важен: последний выигрывает.

## 3. Инфраструктура

```bash
docker pull postgres:17.4-alpine             && minikube image load postgres:17.4-alpine
docker pull quay.io/keycloak/keycloak:26.1.3 && minikube image load quay.io/keycloak/keycloak:26.1.3
docker pull curlimages/curl:8.10.1           && minikube image load curlimages/curl:8.10.1

kubectl apply -f k8s/infrastructure/keycloak-realm-configmap.yaml
kubectl apply -f k8s/infrastructure/keycloak.yaml
kubectl apply -f k8s/infrastructure/catalogue-db.yaml
```

## 4. config-server

```bash
./mvnw -pl config-server -am clean package -DskipTests
docker compose build config-server
minikube image load selmag/config-server:26.1.1

kubectl create configmap selmag-config-server-config \
  --from-file=config/cloud/selmag-api-gateway/cloudconfig/selmag-api-gateway-cloudconfig.yml \
  --from-file=config/cloud/selmag-catalogue-service/cloudconfig/selmag-catalogue-service-cloudconfig.yml \
  --from-file=config/cloud/selmag-catalogue-service/k8s/selmag-catalogue-service-k8s.yml \
  --from-file=config/cloud/selmag-customer-app/cloudconfig/selmag-customer-app-cloudconfig.yml \
  --from-file=config/cloud/selmag-feedback-service/cloudconfig/selmag-feedback-service-cloudconfig.yml \
  --from-file=config/cloud/selmag-manager-app/cloudconfig/selmag-manager-app-cloudconfig.yml \
  --dry-run=client -o yaml > k8s/infrastructure/config-server-configmap.yaml

kubectl apply -f k8s/infrastructure/config-server-configmap.yaml
kubectl apply -f k8s/services/config-server-deployment.yaml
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

Порядок: keycloak + БД → config-server → eureka-server → catalogue-service.
