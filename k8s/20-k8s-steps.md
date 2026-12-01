# 20-k8s-steps.md — деплой `config-server` в minikube, по шагам

Порядок действий для запуска сервисов в minikube **без локального реестра**:
образы собираются Docker'ом на хосте и загружаются в кластер через `minikube image load`.
Подробности про сам minikube — в `k8s-how-to.md`.

## Предусловия

- minikube запущен: `minikube status` → Control Plane / host `Running`.
- Docker Desktop запущен (нужен для сборки образов): `docker info` не должен ругаться на сокет.
- JAR собран:

  ```bash
  ./mvnw -pl config-server -am clean install
  # результат: config-server/target/config-server-0.0.1-SNAPSHOT-exec.jar
  ```

## Шаг 1. Собрать образ

Имя образа и тег должны совпадать с тем, что написано в манифесте
(`config-server-deployment.yaml`, поле `image`).

```bash
# так же, как в docker-compose.yaml (build-arg JAR_FILE подставится сам)
docker compose build config-server

# проверка
docker images | grep selmag
```

## Шаг 2. Загрузить образ в minikube

Рантайм — containerd, `docker-env` не работает, поэтому образ копируется в кластер явно:

```bash
minikube image load selmag/config-server:26.1.1

# проверка: образ должен появиться в списке
minikube image ls | grep selmag
```

## Шаг 3. Применить манифест

```bash
kubectl apply -f k8s/config-server-deployment.yaml
```

## Шаг 4. Проверить, что pod поднялся

```bash
kubectl get pods -w
kubectl describe deployment/selmag-config-server-deployment
kubectl logs -f deployment/selmag-config-server-deployment
```

Pod в статусе `Running`, `READY 1/1`.

## Шаг 5. Проверить сам config-server

Service'а пока нет, поэтому пробрасываем порт прямо на deployment:

```bash
kubectl port-forward deployment/selmag-config-server-deployment 8888:8888
```

В другом терминале (эндпоинты закрыты HTTP Basic, креды из `application.yml`):

```bash
# список окружений/приложений
curl -u config:config-password http://localhost:8888/selmag-config-server

# конкретный профиль
curl -u config:config-password http://localhost:8888/selmag-config-server/cloudconfig
```

## Обновление образа после изменения кода

```bash
./mvnw -pl config-server -am clean install
docker compose build config-server
minikube image load selmag/config-server:26.1.1
kubectl rollout restart deployment/selmag-config-server-deployment
```

Тег при этом можно не менять: `imagePullPolicy: IfNotPresent` заставит kubelet взять
образ из локального стора. Если pod после перезагрузки образа всё равно показывает старую
версию — проверь `kubectl describe pod` и удали pod: `kubectl delete pod -l app=selmag-config-server`.

## Типичные проблемы

| Симптом | Причина | Что делать |
|---|---|---|
| `ImagePullBackOff`, в событиях `pull access denied ... docker.io/selmag/config-server` | образ не загружен в кластер, kubelet полез на Docker Hub | выполнить шаги 1–2, затем `kubectl rollout restart deployment/...` |
| `ImagePullBackOff`, `InvalidImageName` | в `image` остался невалидный префикс (например `??/`) | вписать `selmag/config-server:26.1.1` |
| Pod `CrashLoopBackOff`, в логах ошибка клонирования git | у pod'а нет доступа в интернет до `github.com` (профиль `git`) | проверить egress; либо перейти на профиль `standalone,native` + смонтировать конфиг из ConfigMap/volume |
| `401` на `curl` | не переданы HTTP Basic креды | `-u config:config-password` |
| Pod `Pending` | не хватает CPU/RAM в ВМ | `kubectl describe pod`, увеличить ресурсы minikube |
