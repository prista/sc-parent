# k8s-how-to.md — запуск сервисов selmag в minikube

Единая инструкция: как поднять кластер, собрать образ сервиса, загрузить его в кластер,
задеплоить и проверить — на примере `config-server`.

## Что важно знать заранее

- **Драйвер — `vfkit`** (Apple Virtualization.framework). Требует macOS 14+ и minikube 1.36+.
  Docker Desktop для самого minikube не нужен, но нужен, чтобы **собирать образы** на хосте.
- **Рантайм кластера — containerd**, поэтому `eval $(minikube docker-env)` не работает:
  образы попадают в кластер только через `minikube image load` (локальный реестр не используем).
- **С `vfkit` IP ноды доступен с macOS напрямую.** `minikube ip` (обычно `192.168.64.x`) —
  обычный маршрутизируемый адрес, поэтому `NodePort`-сервисы открываются из браузера/curl
  как `http://<ip>:<nodePort>` — без `port-forward` и без туннелей.
  Для сравнения: с драйвером `docker` на macOS/Windows IP ноды живёт внутри Docker-ВМ и с хоста
  **недоступен** — там для `NodePort` нужен `minikube service <svc> --url`, а для `LoadBalancer`
  — `minikube tunnel`. На Linux с `docker` драйвером IP ноды тоже доступен напрямую.
- Все манифесты в `k8s/` не задают `namespace` → ресурсы создаются в `default`
  (или в том, что выбран в текущем kube-контексте).

## 0. Установка инструментов (один раз)

```bash
brew install minikube kubectl vfkit
```

- `minikube` (1.36+) — сам кластер;
- `kubectl` — CLI для работы с кластером;
- `vfkit` — гипервизор на Apple Virtualization.framework, на нём работает драйвер `vfkit`.

Проверка:

```bash
minikube version
kubectl version --client
vfkit --version
```

`vmnet-helper` нужен **только** для сети `vmnet-shared` (multi-node, доступ между кластерами).
Для одного узла с сетью `nat` (по умолчанию) он не требуется.

## 1. Запуск кластера (один раз)

Если раньше профиль создавался с другим драйвером — сначала удалить его
(см. раздел «Удаление кластера»), затем:

```bash
minikube start \
  --driver=vfkit \
  --cpus=6 \
  --memory=10240 \
  --disk-size=60g \
  --container-runtime=containerd \
  --kubernetes-version=v1.37.0
```

Чтобы не набирать флаги каждый раз, сохраняем дефолты профиля (один раз):

```bash
minikube config set driver vfkit
minikube config set cpus 6
minikube config set memory 10240
minikube config set disk-size 60g
```

Проверка:

```bash
minikube status                 # Control Plane / host / kubelet / apiserver → Running
kubectl get nodes -o wide       # нода Ready, CONTAINER-RUNTIME containerd
minikube ip                     # например 192.168.64.2
minikube ssh -- free -h         # сколько фактически доступно памяти внутри ВМ
```

> **macOS 15+:** доступ к локальной сети защищён. Если `minikube start` падает с
> `no route to host` при подключении к IP ВМ — включите ваш терминал/IDE в
> System Settings → Privacy & Security → **Local Network**.
> Для Terminal.app разрешение не требуется, для iTerm/Ghostty/терминала в IDE — требуется.

## 2. Собрать образ `config-server`

Имя и тег образа должны совпадать с полем `image` в манифесте
(`k8s/config-server-deployment.yaml` → `selmag/config-server:26.1.1`).

```bash
# 1) executable JAR (classifier -exec), как его ждёт Dockerfile
./mvnw -pl config-server -am clean package -DskipTests
# результат: config-server/target/config-server-0.0.1-SNAPSHOT-exec.jar

# 2) образ — через тот же build, что и в docker-compose.yaml
docker compose build config-server

# 3) проверка
docker images | grep selmag/config-server
```

Тег по умолчанию берётся из `docker-compose.yaml`: `${IMAGE_TAG:-26.1.1}`, версия JAR —
`${PROJECT_VERSION:-0.0.1-SNAPSHOT}`. Если нужен другой тег, соберите с `IMAGE_TAG` и
поправьте `image` в манифесте:

```bash
IMAGE_TAG=26.1.2 docker compose build config-server
```

## 3. Загрузить образ в кластер

```bash
minikube image load selmag/config-server:26.1.1

# проверка: образ должен появиться в списке
minikube image ls | grep selmag
```

При `imagePullPolicy: IfNotPresent` kubelet возьмёт образ из локального стора и никуда не полезет.
Если образ в кластер не загружен, под уйдёт в `ErrImagePull`/`ImagePullBackOff`
(и kubelet попытается скачать `docker.io/selmag/config-server`).

## 4. Применить манифест

`k8s/config-server-deployment.yaml` содержит `Deployment` + `Service` типа `NodePort`:

```bash
kubectl apply -f k8s/config-server-deployment.yaml
```

Проверка, что под поднялся:

```bash
kubectl get deploy,svc,pods -l app=selmag-config-server
kubectl describe deployment/selmag-config-server-deployment
kubectl logs -f deployment/selmag-config-server-deployment
```

Ожидаем `Running`, `READY 1/1` и `Started ConfigServerApplication in … seconds`.

## 5. Проверить доступ из хоста

```bash
IP=$(minikube ip)
PORT=$(kubectl get svc selmag-config-server-svc -o jsonpath='{.spec.ports[0].nodePort}')
echo "http://$IP:$PORT"
```

Эндпоинты закрыты HTTP Basic (`config` / `config-password`):

```bash
# защищено: без кредов → 401 (это и есть признак, что сервис доступен)
curl -i http://$IP:$PORT/

# health/умолчания: → 200
curl -u config:config-password http://$IP:$PORT/application/default

# реальный конфиг из git-репозитория sc26-config: → 200 + JSON
curl -u config:config-password http://$IP:$PORT/selmag-catalogue-service/cloudconfig
curl -u config:config-password http://$IP:$PORT/selmag-feedback-service/cloudconfig
```

В браузере: `http://$IP:$PORT/application/default` (спросит логин/пароль).

> `/selmag-config-server` возвращает **404 — так и должно быть**: в репозитории
> `sc26-config` нет приложения с таким именем. Проверять нужно на существующих:
> `selmag-catalogue-service`, `selmag-feedback-service`, `selmag-manager-app`,
> `selmag-customer-app`, `selmag-api-gateway` (профиль `cloudconfig`).

Альтернативы, если IP ноды недоступен (другой драйвер) или нужен фиксированный локальный порт:

```bash
# minikube сам покажет доступный URL (с docker-драйвером построит туннель —
# команду держать открытой, Ctrl-C его снимает)
minikube service selmag-config-server-svc --url

# либо порт-форвард на localhost
kubectl port-forward svc/selmag-config-server-svc 8888:8888
curl -u config:config-password http://localhost:8888/application/default
```

## 6. Обновление образа после изменения кода

```bash
./mvnw -pl config-server -am clean package -DskipTests
docker compose build config-server
minikube image load selmag/config-server:26.1.1
kubectl rollout restart deployment/selmag-config-server-deployment
```

Тег менять не обязательно: `imagePullPolicy: IfNotPresent` заставит kubelet взять новый
образ из локального стора. Если под после перезагрузки образа показывает старую версию —
`kubectl describe pod` и `kubectl delete pod -l app=selmag-config-server`.

## 7. Ежедневная рутина

```bash
# закончили работу — память сразу возвращается macOS, состояние сохраняется
minikube stop

# продолжили — кластер вернётся со всеми деплойментами и данными
minikube start
```

Подам после старта нужно 1–2 минуты на прогрев — статусы `Init`/`ContainerCreating` нормальны.

**После перезагрузки Mac** ВМ сама не поднимется: `minikube start`, затем
`kubectl get nodes -o wide` → `Ready`.

**Если `kubectl` ругается на соединение после рестарта** — часто остался устаревший порт
API-сервера в `~/.kube/config`:

```bash
minikube status        # kubeconfig: Misconfigured + "points to stale minikube-vm"
minikube update-context
# если apiserver при этом Stopped — поднять кластер заново:
minikube start
```

После этого проверьте, что образы на месте: `minikube image ls | grep selmag`.
`minikube stop`/`start` образы сохраняет, `minikube delete` — уничтожает.

## 8. Удаление кластера

```bash
minikube delete        # удаляет ВМ/контейнер, все деплойменты, сервисы и образы кластера
```

Docker-образы `selmag/*` на хосте и кэш `~/.minikube/cache` (базовый образ, addon-образы)
при этом остаются — повторный старт будет быстрее.

## 9. Что делает манифест config-server

- `Deployment` с одним контейнером `selmag/config-server:26.1.1`, порт `8888`;
- профиль `SPRING_PROFILES_ACTIVE=git` → при запросе конфига клонирует
  `https://github.com/prista/sc26-config.git`, поэтому поду нужен egress в интернет;
- `Service` типа `NodePort`: порт `8888`, nodePort выделяется случайно из `30000–32767`
  (узнать: `kubectl get svc selmag-config-server-svc`). Чтобы зафиксировать, добавьте
  `nodePort: 30888` в `spec.ports`;
- `namespace` не задан → `default`;
- `args: --logging.level.org.springframework.security=TRACE` — Spring Boot подхватит это
  как property-аргумент; в логах будет много `TRACE` от Spring Security. Убрать — просто
  удалите `args`.

## 10. Остальные сервисы

Схема для любого модуля одинаковая: `./mvnw -pl <module> -am clean package -DskipTests` →
`docker compose build <service>` → `minikube image load selmag/<service>:<tag>` →
`kubectl apply -f k8s/<service>-deployment.yaml`.

Полезное окружение внутри кластера (когда появятся остальные манифесты):
- вместо `localhost` между сервисами — DNS-имена сервисов: `http://selmag-catalogue-service:8081`,
  `http://keycloak:8082` и т.п.;
- `issuer-uri` Keycloak должен быть одинаковым для всех сторон и реально резолвиться из подов;
- `LoadBalancer`-сервисам нужен `minikube tunnel` (спросит sudo), `NodePort` — нет.

## 11. Полезные команды

```bash
minikube dashboard                    # веб-UI кластера
minikube profile list                 # профили и активный кластер
kubectl get events --sort-by=.lastTimestamp | tail -20
kubectl logs -f deployment/<name>
kubectl exec -it <pod> -- sh
kubectl get pods -o wide
kubectl describe pod <pod>
```

Ingress (если понадобится): `minikube addons enable ingress`. С `vfkit` контроллер
открывается по IP ноды на его NodePort; при типе `LoadBalancer` — через `minikube tunnel`.

## 12. Типичные проблемы

| Симптом | Причина | Что делать |
|---|---|---|
| `kubectl`: `connection refused` / `dial tcp 127.0.0.1:<порт>` | кластер остановлен или в kubeconfig устаревший порт после рестарта | `minikube start`; `minikube status` → при `Misconfigured` — `minikube update-context` |
| `minikube start` → `no route to host` (SSH к IP ВМ) | macOS не дал терминалу доступ к локальной сети | System Settings → Privacy & Security → Local Network → включить терминал/IDE |
| `ImagePullBackOff`, `pull access denied ... docker.io/selmag/config-server` | образ не загружен в кластер | шаг 3 (`minikube image load`), затем `kubectl rollout restart deployment/...` |
| `ImagePullBackOff`, `InvalidImageName` | в `image` невалидный тег/префикс | привести `image` к `selmag/config-server:26.1.1` |
| `ErrImagePull` после `minikube delete` | образы кластера удалены вместе с ним | `minikube image load` заново |
| `CrashLoopBackOff`, в логах ошибка `git clone` | нет доступа к `github.com` (профиль `git`) | проверить egress; либо профиль `standalone,native` + конфиг из ConfigMap/volume |
| `401` на `curl` | не переданы HTTP Basic креды | `-u config:config-password` |
| `404` на `/selmag-config-server` | такого приложения нет в git-репозитории | проверять `/selmag-catalogue-service/cloudconfig` и др. |
| Pod `Pending` | не хватает CPU/RAM в ВМ | `kubectl describe pod`; увеличить `--cpus`/`--memory` |
| Mac тормозит, памяти мало | ВМ не отдаёт память обратно | `minikube stop` (память возвращается сразу) |
| Нужен образ x86 (amd64) | хост — arm64 | vfkit умеет Rosetta; иначе пересобрать образ под arm64 |
