# Промпт: preflight-проверка перед запуском minikube

> Проверить, готова ли машина к запуску `k8s/k8s-how-to.md`: совпадает ли IP minikube
> с захардкоженным `192.168.64.2` и есть ли `python3` для команды из раздела 3.
> Ничего не менять — только прочитать, выполнить проверки и отчитаться.

## Контекст

Ранбук `k8s/k8s-how-to.md` рассчитан на minikube с IP `192.168.64.2`, но этот IP зашит
в манифесты, realm export и ingress-хосты. Если на новой машине `minikube ip` другой,
кластер поднимется, но OAuth/Keycloak/ingress сломаются. Кроме того, в разделе 3
секрет клиента `victoria-metrics` извлекается из `realm-export.json` командой на
`python3`; если его нет, шаг с `vmagent` упадёт.

## Задача

Выполнить только read-only проверки ниже и вернуть отчёт. Не запускать `minikube start`,
не применять манифесты, не редактировать файлы и не перегенерировать ConfigMap без
отдельного разрешения.

## Проверки

### 1. IP minikube

```bash
minikube status
minikube ip
```

- Если кластер не запущен и `minikube ip` недоступен — так и напиши; предложи запустить
  `minikube start` по разделу 1 ранбука и повторить проверку. Сам не запускай.
- Ожидаемое значение — `192.168.64.2`. Сравни побайтово.

Если IP **отличается**:

```bash
grep -rl '192\.168\.64\.2' k8s config | sort
```

Раздели найденные файлы на две группы:

**Runtime-критичные (без них сломается аутентификация/ingress):**
- `k8s/infrastructure/keycloak.yaml` — `KC_HOSTNAME`;
- `config/keycloak/import/realm-export.json` — redirect URI/web origin клиентов
  (`manager-app`, `customer-app`, `catalogue-service-swagger-ui`,
  `feedback-service-swagger-ui`), затем перегенерация
  `k8s/infrastructure/keycloak-realm-configmap.yaml` и `rollout restart deployment/keycloak-deployment`;
- `config/cloud/*/k8s/*.yml` — issuer-uri и `keycloak.uri` четырёх сервисов, затем
  перегенерация `k8s/infrastructure/config-server-configmap.yaml`, рестарт
  `selmag-config-server-deployment` и четырёх сервисов;
- `k8s/infrastructure/vmagent.yaml` — `token_url`, затем `rollout restart deployment/selmag-vmagent-deployment`;
- `k8s/infrastructure/grafana.yaml` — Ingress host и `GF_SERVER_ROOT_URL`;
- `k8s/services/*-deployment.yaml` — ingress-хосты и init-контейнеры `wait-for-keycloak`.

**Только документация (на запуск не влияет):**
`k8s/k8s-how-to.md`, `README.MD`, `docs/MONITORING.md`, `docs/api-gw.md`,
`k8s/k8s-theory.md`, `config/prompts/k8s-deploy-service.md`.

Ничего из этого не правь — перечисли в отчёте и предложи план замены.

### 2. python3

```bash
python3 --version
```

И проверка, что им действительно извлекается секрет (без вывода самого секрета):

```bash
python3 -c "import json; d=json.load(open('config/keycloak/import/realm-export.json')); print('victoria-metrics secret: found' if any(c.get('clientId') == 'victoria-metrics' and c.get('secret') for c in d['clients']) else 'victoria-metrics secret: NOT FOUND')"
```

- Если `python3` отсутствует — предложи `brew install python3` (или `xcode-select --install`)
  и альтернативу через `jq`:
  `jq -r '.clients[] | select(.clientId=="victoria-metrics") | .secret' config/keycloak/import/realm-export.json`.
- Секрет в отчёт и в логи не выводи — только «found / NOT FOUND».

## Формат отчёта

Таблица:

| Проверка | Результат | Детали |
|---|---|---|
| `minikube status` | Running / Stopped | … |
| `minikube ip` | 192.168.64.2 / другой | … |
| Файлы с `192.168.64.2` | N | runtime: …, docs: … |
| `python3` | есть / нет | версия или ошибка |
| Секрет `victoria-metrics` | found / NOT FOUND | без значения |

В конце — вердикт:

- **READY** — IP совпадает и `python3` есть; можно идти по `k8s/k8s-how-to.md`.
- **NOT READY** — перечисли, что именно мешает, и предложи минимальный план правок
  (файлы + команды регенерации). Дождись подтверждения перед изменениями.
