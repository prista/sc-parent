# k8s-how-to.md — шпаргалка по работе с minikube

## Первая настройка (один раз)

### Предварительно

1. Убедитесь, что стоит актуальный minikube:
   ```bash
   brew install minikube
   minikube version
   ```
2. Установите и включите kubectl (если ещё нет):
   ```bash
   brew install kubectl
   ```
3. Проверьте, что ничего не занимает ресурсы: закройте тяжёлые приложения (Docker Desktop не нужен для драйвера vfkit).

### Запуск кластера

```bash
minikube start \
  --driver=vfkit \
  --cpus=6 \
  --memory=10240 \
  --disk-size=60g \
  --container-runtime=containerd \
  --kubernetes-version=v1.37.0
```

Чтобы не набирать флаги каждый раз — сохраните дефолты профиля (один раз):

```bash
minikube config set driver vfkit
minikube config set cpus 6
minikube config set memory 10240
minikube config set disk-size 60g
```

После этого `minikube start` поднимет кластер с нужными параметрами.

### Проверка, что всё поднялось

```bash
minikube status        # Control plane и host должны быть Running
kubectl get nodes -o wide   # нода должна быть в статусе Ready
```

Посмотреть, сколько реально выделено памяти внутри ВМ:

```bash
minikube ssh -- free -h
```

## Ежедневная рутина

### Вечером (закончили работу)

```bash
minikube stop
```

Память мгновенно возвращается macOS. Состояние кластера (etcd, деплойменты, данные в PVC) сохраняется на диске — ничего не теряется.

### Утром (сели за работу)

```bash
minikube start
```

Кластер вернётся со всеми задеплоенными сервисами и данными. Подам нужно 1–2 минуты, чтобы прогреться — не пугайтесь статусов `Init`/`ContainerCreating` сразу после старта.

### После рестарта Mac

ВМ не переживает перезагрузку хоста автоматически:

1. После рестарта кластер находится в состоянии «не запущен», kubectl будет ругаться на соединение — это нормально.
2. Выполните `minikube start`.
3. Проверьте: `kubectl get nodes -o wide` → нода Ready.

Если Mac ушёл в сон/перезагрузился без `minikube stop` — тоже ничего страшного: после пробуждения, скорее всего, понадобится `minikube stop && minikube start`. Состояние данных не пострадает.

## Работа с образами своих сервисов

Рантайм — containerd, поэтому docker-env не работает. Образы загружаются так:

```bash
# Собрать образ (Docker Desktop или докером внутри minikube)
docker build -t practicum/orders-service:1.0 .

# Загрузить в minikube (свой локальный кэш, без реестра)
minikube image load practicum/orders-service:1.0

# Проверить, что образ есть в кластере
minikube image ls | grep orders
```

После обновления кода: пересобрали образ с новой версией (например `:1.1`), сделали `minikube image load practicum/orders-service:1.1`, обновили тег в манифесте, `kubectl rollout restart deployment/orders-service` (или `kubectl apply`).

## Полезные команды

```bash
# Дашборд в браузере
minikube dashboard

# Доступ к сервису снаружи (для ClusterIP)
kubectl port-forward svc/orders-svc 8080:80
# или временно «поднять» LoadBalancer без облака
minikube tunnel

# Логи пода
kubectl logs -f pod/<имя-пода>
kubectl logs -f deployment/orders-service

# Что происходит с подами
kubectl get pods -o wide
kubectl describe pod <имя-пода>

# Быстро провалиться внутрь пода
kubectl exec -it <имя-пода> -- sh

# Состояние кластера в целом
kubectl get events --sort-by=.lastTimestamp | tail -20
```

## Профили (второй кластер для экспериментов)

```bash
minikube start -p test --cpus=2 --memory=4096
minikube profile test     # переключение
minikube profile          # посмотреть текущий
```

## Типичные проблемы

| Симптом | Что делать |
|---|---|
| Поды в `Pending` после старта | Подождать минуту; если не уходит — `kubectl describe pod` → обычно не хватает CPU/RAM |
| Поды в `CrashLoopBackOff` после жёсткого рестарта Mac | `minikube stop && minikube start`; в крайнем случае `minikube delete` и старт заново (данные пропадут!) |
| `kubectl` ругается на соединение | Кластер не запущен: `minikube start` |
| `ImagePullBackOff` | Локальный образ не загружен в minikube: `minikube image load ...` |
| Mac тормозит, памяти мало | `minikube stop` — память вернётся сразу |
| Нужен образ x86 (amd64) | vfkit в свежих версиях умеет Rosetta — просто попробуйте; если нет, пересоберите образ под arm64 |

## Памятка

- Лимиты (10 ГБ RAM, 6 CPU) — это потолок, а не предвыделение: на старте ВМ занимает ~2 ГБ, растёт по мере нагрузки.
- Память гипервизор не отдаёт маку обратно автоматически — только через `minikube stop`.
- Диск 60 ГБ — sparse: физически занято только реально записанное.
- Данные (Postgres, etcd) живут на диске `~/.minikube` — `minikube delete` их убивает окончательно.
