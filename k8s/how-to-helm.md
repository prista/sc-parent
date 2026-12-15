# how-to-helm.md — деплой сервисов selmag в minikube через Helm

Helm управляет четырьмя бизнес-сервисами: `catalogue-service`, `manager-app`, `customer-app`, `feedback-service`. Инфраструктура (PostgreSQL, MongoDB, Keycloak, Loki, Tempo, VictoriaMetrics, vmagent, Grafana) по-прежнему ставится сырыми манифестами из `k8s/infrastructure/` — см. `k8s-how-to.md`, разделы 1–3.

## Структура чартов

```text
k8s/helm/
  shared/                     library-чарт: только общие шаблоны, без values.yaml
    Chart.yaml                type: library, имя и версия shared
    templates/_application.yaml  именованный шаблон shared.application

  catalogue-service/          application-чарт сервиса
    Chart.yaml                имя, версия, appVersion и зависимость от shared
    Chart.lock                зафиксированная версия зависимости (создаёт helm dependency build)
    values.yaml               образ, реплики, порт, пробы, env, config и ingress
    templates/application.yaml   единственный шаблон: include "shared.application"
    charts/shared-0.1.0.tgz   упакованная зависимость shared (создаёт helm dependency build)

  manager-app/                устроены так же, отличаются values.yaml
  customer-app/
  feedback-service/
```

Элементы Helm-чарта и что используется у нас:

- **`Chart.yaml`** — описывает чарт: имя, версию, `appVersion` (версия образа, `26.1.1`) и тип. У `shared` указан `type: library` — такой чарт не устанавливается сам и не создаёт ресурсы, его шаблоны только подключаются из чартов сервисов. У сервисов `type: application` и зависимость `shared` через `file://../shared`.
- **`values.yaml`** — значения по умолчанию: у сервисов здесь лежат параметры Deployment/Service/Ingress и Spring-конфиг в секции `config`. У library-чарта `shared` своего `values.yaml` нет: он получает значения чарта сервиса, который его подключает.
- **`templates/`** — шаблоны манифестов. У сервиса один файл `templates/application.yaml`, который вызывает `shared.application`; вся логика генерации ConfigMap, Deployment, Service и Ingress находится в `shared/templates/_application.yaml`. Файлы, начинающиеся с `_`, Helm не рендерит как отдельные манифесты — это только набор именованных шаблонов.
- **`charts/`** и **`Chart.lock`** — локальная зависимость `shared`: `helm dependency build` копирует её в `charts/` в виде `shared-0.1.0.tgz` и фиксирует версию в `Chart.lock`. Поэтому после изменения шаблонов в `k8s/helm/shared` нужно снова выполнить `helm dependency build` у затронутых сервисов, иначе Helm возьмёт старую упакованную версию.
- **`templates/NOTES.txt`**, **`crds/`**, **`LICENSE`**, **`README.md`**, **`values.schema.json`** — необязательные элементы, в наших чартах не используются.

`shared` не создаёт ресурсы сам по себе. Его шаблон `shared.application` по values рендерит:

- **ConfigMap** `<chart>-config` с ключом `application.yml` — Spring-конфиг из секции `config` в `values.yaml`;
- **Deployment** `selmag-<chart>-deployment`: образ, реплики, env, init-контейнеры, пробы, ресурсы и pod-аннотации `prometheus.io/*`; ConfigMap монтируется в `/etc/opt/<chart>/`, приложение запускается с `--spring.config.additional-location`, поэтому внешний конфиг перекрывает упакованный `application.yml`;
- **Service** `selmag-<chart>-svc`;
- **Ingress** `selmag-<chart>-ingress` (если `ingress.enabled: true`).

Профиль `k8s` при Helm-деплое не активируется: адреса Keycloak, БД, Tempo и т. д. задаются не в `application-k8s.yaml` из образа, а в `values.yaml`. При изменении `config` меняется `checksum/config`, и Deployment сам перезапускает поды.

Метрики собирает центральный `selmag-vmagent` по аннотациям на подах; сайдкар vmagent в чарты не входит. БД в чарты не входят.

## Установка

Сначала должны быть подняты инфраструктура и БД, а образы сервисов загружены в minikube (сборка и `minikube image load` — в `k8s-how-to.md`).

Собрать локальную зависимость `shared` и поставить/обновить все сервисы:

```bash
for s in catalogue-service manager-app customer-app feedback-service; do
  helm dependency build k8s/helm/$s
  helm upgrade --install "$s" k8s/helm/$s
done
```

Один сервис:

```bash
helm dependency build k8s/helm/catalogue-service
helm upgrade --install catalogue-service k8s/helm/catalogue-service
```

Проверить:

```bash
helm list
kubectl get pods
kubectl rollout status deployment/selmag-catalogue-service-deployment
```

| Сервис | Порт | Ingress-хост |
| --- | --- | --- |
| catalogue-service | 8081 | `catalogue.selmag.192.168.64.2.nip.io` |
| manager-app | 8080 | `manager.selmag.192.168.64.2.nip.io` |
| customer-app | 8083 | `customer.selmag.192.168.64.2.nip.io` |
| feedback-service | 8084 | `feedback.selmag.192.168.64.2.nip.io` |

## Переход с сырых манифестов

Имена Deployment, Service и Ingress у Helm и сырых манифестов совпадают, поэтому сначала нужно удалить применённые вручную ресурсы:

```bash
kubectl delete \
  -f k8s/services/catalogue-service-deployment.yaml \
  -f k8s/services/manager-app-deployment.yaml \
  -f k8s/services/customer-app-deployment.yaml \
  -f k8s/services/feedback-service-deployment.yaml
```

После этого — `helm upgrade --install` из раздела выше. Файлы `k8s/services/*.yaml` остаются в репозитории как ручной вариант деплоя; применять их одновременно с Helm-релизами нельзя.

## Изменение конфигурации

Адреса и остальные Spring-свойства лежат в `config` у `k8s/helm/<service>/values.yaml`. Разовое переопределение без правки файла:

```bash
helm upgrade --install catalogue-service k8s/helm/catalogue-service \
  --set config.keycloak.uri=http://keycloak.example:8082
```

Для нескольких значений удобнее свой файл и `-f my-values.yaml`. Учтите, что URL Keycloak также продублирован в `initContainers` (`wait-for-keycloak`) — при смене адреса Keycloak его тоже нужно обновить в values. После изменения `config` Deployment перезапустит поды автоматически.

## Удаление

```bash
for s in catalogue-service manager-app customer-app feedback-service; do
  helm uninstall "$s"
done
```

Если после удаления чартов нужно вернуться к сырым манифестам — применить файлы из `k8s/services/` через `kubectl apply`.
