# CLAUDE.md

This project implements the system described in `SPEC.md`. Refer to that file for detailed architectural, database, and technical specifications.

Keep replies concise and focused on key information. Avoid unnecessary verbosity.

When working with third-party libraries, always consult official documentation to ensure up-to-date information. For efficient documentation lookup, prioritize the `context7` MCP server (`mcp__context7__*`), executing multiple queries in parallel when beneficial. If context7 does not yield sufficient results, fall back to `WebSearch` or `WebFetch`, focusing on official sources and concise information.

## Commands

- **Build Project:** `./mvnw clean install` (from project root; builds all five modules, runs unit + integration tests via Failsafe, and generates the REST Docs HTML for `catalogue-service`).
- **Executable JAR:** each service's `spring-boot-maven-plugin` (`repackage` goal) bundles the app and its dependencies into a self-contained executable JAR runnable via `java -jar`, excludes Lombok, and adds the `-exec` classifier.
- **Run Tests:** `./mvnw test` (from project root; runs unit tests in all four business modules — `admin-server` has no tests yet; Surefire only picks up `*Test`). Integration tests (`*IT`) run through Failsafe in the `verify` phase, so `./mvnw verify` runs unit + integration tests. Single unit test: `./mvnw -pl catalogue-service -Dtest=ProductsRestControllerTest test`; single IT: `./mvnw -pl catalogue-service -Dit.test=ProductRestControllerIT verify`. The `catalogue-service` and `manager-app` integration tests use Testcontainers PostgreSQL and `feedback-service` ITs use Testcontainers MongoDB, so Docker must be running for those; `customer-app` ITs stub the downstream services with WireMock on port `54321` and need no Docker. Tests are self-contained: each test `application.yml` supplies its own datasource/WireMock addresses, and no external discovery or config server is contacted.
- **WireMock (tests):** `customer-app` ITs (`ProductsControllerIT`, `ProductControllerIT`) use `@WireMockTest(httpPort = 54321)` and a test `TestConfig` that mocks the reactive OAuth2 client repositories and overrides the production `WebClient*Client` beans with `@Primary` ones pointed at WireMock, bypassing the token-relay filter. `manager-app`'s IT also stubs `catalogue-service` with WireMock.
- **Testcontainers (tests):** the `catalogue-service` integration tests start an ephemeral PostgreSQL container (`postgres:17.4-alpine`) via the `jdbc:tc:postgresql:...` JDBC URL in `catalogue-service/src/test/resources/application.yml`; `TC_DAEMON=true` keeps the container running and reused across test runs. The same applies to `manager-app/src/test/resources/application.yml`. `feedback-service` ITs instead declare `MongoDBContainer("mongo:8")` as a `@ServiceConnection` bean in `feedback-service/src/test/java/com/drm/sandbox/feedback/config/TestConfig.java` (which also mocks `ReactiveJwtDecoder` — no Keycloak in tests).
- **Run `manager-app`:** `./mvnw -pl manager-app spring-boot:run` (from project root, starts on port `8080`)
- **Run `catalogue-service`:** `./mvnw -pl catalogue-service spring-boot:run` (from project root, starts on port `8081`)
- **Run `customer-app`:** `./mvnw -pl customer-app spring-boot:run` (from project root, starts on port `8083`; needs Keycloak — the storefront is an OAuth2 client and redirects to the login page)
- **Run `feedback-service`:** `./mvnw -pl feedback-service spring-boot:run` (from project root, starts on port `8084`)
- **Run `admin-server`:** `SPRING_PROFILES_ACTIVE=standalone ./mvnw -pl admin-server spring-boot:run` (from project root, starts on port `8085`; needs Keycloak, and `catalogue-service` must be running to appear in the instance list). It has a single `standalone` profile.
- **Access UI:** manager UI `http://localhost:8080/catalogue/products/list` (requires Keycloak sign-in); customer storefront `http://localhost:8083/customer/products/list` (also requires Keycloak sign-in — it is an OAuth2 client now, not a public page); Spring Boot Admin UI `http://localhost:8085` (requires Keycloak sign-in); Swagger UIs `http://localhost:8081/swagger-ui/index.html` (`catalogue-service`) and `http://localhost:8084/swagger-ui/index.html` (`feedback-service`) — public pages whose Authorize button runs an authorization-code + PKCE flow against Keycloak as the matching `…-swagger-ui` client.
- **Database:** Two PostgreSQL databases are required — `catalogue` (port `5432`, user `catalogue`/`catalogue`) for `catalogue-service`, and `manager` (port `5433`, user `manager`/`manager`) for `manager-app`. See `README.MD` for `docker run` commands. `feedback-service` uses MongoDB instead (`mongodb://localhost:27017/feedback`).
- **Keycloak:** Required for OAuth2 — run `selmag-keycloak` on port `8082` (realm `selmag`). See `README.MD` for the `docker run` command; realm config is at `config/keycloak/import/realm-export.json`. Needed by **all five modules**: `manager-app`, `customer-app` and `admin-server` sign users in (`oauth2Login`), both resource servers resolve their JWT decoder from the realm issuer, and the two monitoring flows need `client_credentials` tokens — with Keycloak down no service can authenticate anything (and none of them falls back to running unsecured). The exported realm defines eight clients — `manager-app` (redirect URI `http://localhost:8080/*`), `customer-app` (root URL `http://localhost:8083` with the relative redirect URI `/*`), `admin-service` (root URL `http://localhost:8085`, redirect URI `/*`, standard flow **and** service account enabled — the same client backs the admin UI login and the actuator polling), `catalogue-service-metrics-client` and `feedback-service-metrics-client` (service account only; client_credentials for instance registration — one per SBA client), `catalogue-service-swagger-ui` (public PKCE client, redirect URI `http://localhost:8081/swagger-ui/*`, Web origins `+` — required because Swagger UI exchanges the code for a token from the browser, cross-origin) and `feedback-service-swagger-ui` (same shape, redirect URI `http://localhost:8084/swagger-ui/*`, Web origins `http://localhost:8084`), `victoria-metrics` (service account only; `client_credentials` with scope `metrics` for the VictoriaMetrics scraper; its secret is in `config/victoria-metrics/promscrape.yaml`) — plus the client scopes `metrics` and `metrics_server`, which do not exist by default in a stock realm. Besides the service accounts it contains two human users with password `password` — `j.daniels` (group `customers`, for the storefront) and `j.dewar` (group `managers`, for the manager UI) — so a freshly imported realm can be signed into immediately; any additional user still has to be created and put into the `managers` / `customers` group. `--import-realm` only applies the export on first realm creation: on an existing Keycloak container add manually the `metrics_server` client scope, the `catalogue-service-metrics-client`, `feedback-service-metrics-client` and `victoria-metrics` clients (with `metrics_server` in the optional scopes of the first two and `metrics` on `victoria-metrics`) and Standard Flow on `admin-service` — see `README.MD`.

## REST Docs

- `catalogue-service` uses Spring REST Docs with MockMvc. `ProductRestControllerIT` is annotated with `@AutoConfigureRestDocs` (from `spring-boot-restdocs`) and `@ExtendWith(RestDocumentationExtension.class)`; its `find_all` test calls `document("catalogue/products/find_all", …)` with `responseFields(...)`, after `prettyPrint()` and removing the `Vary` header.
- Snippets go to the default `catalogue-service/target/generated-snippets`.
- `catalogue-service/src/asciidoc/documentation.adoc` includes `{snippets}/catalogue/products/find_all/response-body.adoc` and `response-fields.adoc`.
- The parent `pom.xml` binds `asciidoctor-maven-plugin` (3.2.0, with `spring-restdocs-asciidoctor` 4.0.0) to the `post-integration-test` phase, so after `./mvnw verify` / `install` the HTML lands in `catalogue-service/target/generated-docs/documentation.html`.

## Architecture

This is a multi-module Spring Boot application comprised of four business services, a Spring Boot Admin monitoring server and Keycloak as the identity/authorization provider. Three are blocking Spring MVC apps (`catalogue-service`, `manager-app`, `admin-server`); two are reactive WebFlux apps (`customer-app`, `feedback-service`):

- **`catalogue-service`**: A backend REST API for product management. Stateless single source of truth for product data; exposes REST at `/catalogue-api/products`. OAuth2 **resource server** — validates JWT access tokens against the Keycloak issuer. Reads (`GET`) require `SCOPE_view_catalogue`; writes (`POST`/`PATCH`/`DELETE`) require `SCOPE_edit_catalogue`; `/actuator/**` requires `SCOPE_metrics`; Swagger UI/docs are `permitAll()`; everything else is denied. It is also a **Spring Boot Admin client** (`spring-boot-admin-starter-client` 4.0.4): the auto-configured `RegistrationClient` is overridden in `security/ClientConfig` by a `RestClientRegistrationClient` whose interceptor obtains a `client_credentials` token (client `catalogue-service-metrics-client`, scope `metrics_server`) and sends it as `Authorization: Bearer …` when registering with `admin-server`. Every OpenAPI operation declares `@SecurityRequirement(name = "keycloak", scopes = …)` (`view_catalogue` on `GET`, `edit_catalogue` on writes) — Swagger UI only attaches the Bearer token to operations that declare `security`; without it Try-it-out returns 401. It also exports OTLP traces to Tempo (`spring-boot-starter-opentelemetry`, service name `selmag-catalogue-service`, sampling `0.1`, OTLP metrics disabled), so incoming requests from `manager-app`/`customer-app` continue their trace via `traceparent`; the SBA registration `RestClient` uses the auto-configured observed builder, so it emits client spans too.
- **`manager-app`**: A server-side rendered (Spring MVC) admin UI, acting as an OAuth2 **client** to the `catalogue-service`. End users sign in via Keycloak (`oauth2Login`); outgoing service-to-service calls attach a Bearer access token (`OAuthClientHttpRequestInterceptor`). A second, higher-priority filter chain (`@Order(0)`, `securityMatcher("/actuator/**")`) makes it a **resource server only for actuator**: it validates the Bearer JWT and requires `SCOPE_metrics`, which is how VictoriaMetrics scrapes `/actuator/prometheus`; the UI chain (`@Order(1)`, `anyRequest().hasRole("MANAGER")`) is untouched by this. It has actuator + `micrometer-registry-prometheus` and ships logs to Loki via `logback.xml` (label `app = selmag-manager-app`, enabled only when `LOKI` is defined). It also exports OTLP traces to Tempo (service name `selmag-manager-app`); its `RestClient` for catalogue calls is built from the auto-configured observed `RestClient.Builder` (added `spring-boot-starter-restclient` in Boot 4), so outgoing calls produce client spans and propagate `traceparent`.
- **`feedback-service`**: A reactive (WebFlux) REST API for product feedback — favourite products and product reviews — backed by **MongoDB** (`spring-boot-starter-data-mongodb-reactive`). Exposes `/api/v1/feedback-api/**`. OAuth2 **resource server** — validates JWT access tokens against the Keycloak issuer and requires authentication on **every** exchange except the Swagger UI/docs paths (`/swagger-ui/**`, `/webjars/**`, `/swagger-ui.html`, `/v3/api-docs/**` are `permitAll()`) with no `SCOPE_*` check on the business endpoints (`/actuator/**` is the one exception: it requires `SCOPE_metrics`), stateless, CSRF disabled. It is also a **Spring Boot Admin client** (`spring-boot-admin-starter-client` 4.0.4, plus `spring-boot-starter-oauth2-client` for the `client_credentials` registration): `config/ClientConfig` overrides the auto-configured `RegistrationClient` with a `RestClientRegistrationClient` whose interceptor obtains a token from the `feedback-service-metrics-client` service account (scope `metrics_server`) and sends it as `Authorization: Bearer …`. Because SBA 4.0 removed the reactive `ReactiveRegistrationClient` and registers over a blocking `RestClient` even in a WebFlux app, the interceptor drives the reactive `AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager` and `block()`s on it — safe, since registration runs on the SBA scheduler thread, not on a Reactor event loop. Favourites are **per user**: the controllers take a `Mono<JwtAuthenticationToken>` and pass `token.getToken().getSubject()` (the Keycloak `sub`) down into the service and repository, so a `FavouriteProduct` carries a `userId` and every favourite read/delete is scoped by it. Both controllers carry a class-level `@SecurityRequirement(name = "keycloak")` (no scopes) so Swagger UI sends the Bearer token on every operation. It has actuator + `micrometer-registry-prometheus`, so `/actuator/prometheus` is scraped by VictoriaMetrics (job `selmag_feedback_service`), and ships logs to Loki via `logback.xml` (label `app = selmag-feedback-service`, enabled only when `LOKI` is defined). It also exports OTLP traces to Tempo (service name `selmag-feedback-service`, sampling `0.1`, OTLP metrics disabled), so calls relayed from `customer-app` show up as server spans in the same trace.
- **`customer-app`**: A reactive (WebFlux) server-side rendered storefront (reactive Thymeleaf). It is an OAuth2 **client** for its UI: `config/SecurityConfig` (`ServerHttpSecurity`/`SecurityWebFilterChain`) requires an authenticated user on **every** exchange (`anyExchange().authenticated()`) — the same reactive shape as `feedback-service`, but with `oauth2Login` + `oauth2Client` instead of a resource server, and with CSRF **enabled** (so the POST forms need a token). Browsing the storefront therefore redirects to the Keycloak login page. A second, higher-priority chain (`@Order(0)`, `securityMatcher("/actuator/**")`) makes it a **resource server only for actuator**: it validates the Bearer JWT and requires `SCOPE_metrics`, which is how VictoriaMetrics scrapes `/actuator/prometheus` (client `victoria-metrics`, `client_credentials`); the UI chain is untouched by this. It has actuator + `micrometer-registry-prometheus`, ships logs to Loki via `logback.xml`, and is **not** a Spring Boot Admin client. Its calls to `catalogue-service` (products) and `feedback-service` (favourites/reviews) go through reactive `WebClient` clients built from a `WebClient.Builder` that carries `ServerOAuth2AuthorizedClientExchangeFilterFunction` (default client registration `keycloak`) — a **token relay** that attaches the signed-in user's access token, which is what lets it call the secured `feedback-service` and lets that service key favourites off the user's `sub`. It also emits traces: `spring-boot-starter-opentelemetry` bridges Micrometer Tracing to OTel and exports spans via OTLP/HTTP to Grafana Tempo (`management.opentelemetry.tracing.export.otlp.endpoint`, sampling `1.0` in the `standalone` profile). Spring Security 7 reactive observations (`security filterchain before/after`, `authorize exchange`, `secured request`) are created automatically because an `ObservationRegistry` is present — no code changes. OTLP **metrics** export is disabled (`management.otlp.metrics.export.enabled: false`) since metrics stay on Prometheus/VictoriaMetrics; the test `application.yml` disables trace/metrics export so ITs never call Tempo.
- **`admin-server`**: A Spring Boot Admin server (`spring-boot-admin-starter-server` 4.0.4) on port `8085` that aggregates actuator data from registered instances. Three roles at once: OAuth2 **resource server** for instance registration (any request with `Authorization: Bearer …` must carry `SCOPE_metrics_server`), OAuth2 **login client** for its UI (`oauth2Login`, registration `login`), and OAuth2 **`client_credentials` client** for polling instance `/actuator/**` (`OAuthHttpHeadersProvider`, registration `keycloak`, scope `metrics`). Its two `SecurityFilterChain`s are ordered by `@Priority`: the Bearer-matching API chain first, the UI chain second. Tracing is intentionally not enabled here: its only traffic is scheduled SBA/actuator polling and VictoriaMetrics scraping, which would add noise without a business request path.
- **`Keycloak`**: Authorization server / identity provider (realm `selmag`, issuer `http://localhost:8082/realms/selmag`). Realm config is exported at `config/keycloak/import/realm-export.json`.

### Profiles

The four business services have one self-contained profile per environment, selected only by
`SPRING_PROFILES_ACTIVE`:

- `standalone` (`application-standalone.*`) — localhost ports and hosts; used by `spring-boot:run`;
- `docker` (`application-docker.*`) — Docker Compose names (`catalogue-service:8081`, `feedback-service:8084`, `*-db`, `keycloak.localhost:8082`, `tempo:4318`);
- `k8s` (`application-k8s.*`) — Kubernetes Service DNS (`selmag-catalogue-service-svc:8081`, `selmag-feedback-service-svc:8084`, `*-db-svc`, `keycloak.selmag.<ip>.nip.io:30082`, `selmag-tempo-svc:4318`), plus `server.forward-headers-strategy: framework` for `manager-app`/`customer-app`.

Environment-independent configuration (application name, OAuth2 client registrations,
management endpoints, tracing sampling) lives in `application.yml`; the profile files contain
only environment-specific values. There is no service discovery, load balancing or config
client: clients call the explicit URLs from `selmag.services.*`.

### OAuth2 flow

Two clients sign users in (`manager-app`, `customer-app`) and relay the user's token downstream; `admin-server` adds a third login plus two `client_credentials` flows for monitoring.

1. Browser → `manager-app` (no session): redirected to Keycloak login; authorization-code flow returns an ID token + access token.
2. `manager-app` resolves the user's authorities from the ID token and the `groups` claim (only `ROLE_`-prefixed entries); all UI routes require `ROLE_MANAGER`.
3. `manager-app` → `catalogue-service`: `OAuthClientHttpRequestInterceptor` takes the signed-in user's access token (registration `keycloak`, scopes `view_catalogue`/`edit_catalogue`) and sends it as `Authorization: Bearer …`.
4. `catalogue-service` validates the JWT and checks the `SCOPE_*` authorities declared in its `SecurityConfig`.
5. Browser → `customer-app` (no session): same authorization-code flow, registration `keycloak` (client id `customer-app`, scopes `openid`/`view_catalogue`), every exchange requires authentication. On the way out, the `WebClient.Builder`'s `ServerOAuth2AuthorizedClientExchangeFilterFunction` attaches that user's token to the calls to `catalogue-service` and `feedback-service`.
6. `feedback-service` is a second resource server: it validates the same Keycloak-issued JWTs against the same issuer (`spring.security.oauth2.resourceserver.jwt.issuer-uri`), but its rule is `anyExchange().authenticated()` — every endpoint needs a token and no scope is checked. The reactive equivalent of the servlet config: `ServerHttpSecurity`/`SecurityWebFilterChain`, `authorizeExchange`, `NoOpServerSecurityContextRepository`. It reads the token's `sub` to scope favourites per user.
7. Browser → `admin-server`: `oauth2Login` with registration `login` (client id `admin-service`, scopes `openid`/`metrics`); any authenticated realm user may open the UI.
8. `catalogue-service` / `feedback-service` → `admin-server`: each SBA client POSTs its instance metadata to `/instances` with a `client_credentials` token from its own Keycloak client (`catalogue-service-metrics-client` / `feedback-service-metrics-client`, scope `metrics_server`); the admin server's Bearer-matching API chain requires `SCOPE_metrics_server`.
9. `admin-server` → `catalogue-service` / `feedback-service` `/actuator/**`: `OAuthHttpHeadersProvider` gets a `client_credentials` token from client `admin-service` (registration `keycloak`, scope `metrics`), which satisfies `SCOPE_metrics` on the actuator rules of both services.

There is no anonymous API surface left: `catalogue-service` requires `SCOPE_view_catalogue` on `GET` and `SCOPE_edit_catalogue` on writes (only Swagger UI/docs are `permitAll()`), `customer-app` demands a login before rendering any page, relays the user's token on every outgoing call and requires `SCOPE_metrics` on `/actuator/**`, `feedback-service` has no public endpoint, `manager-app` requires `ROLE_MANAGER` for every UI route and `SCOPE_metrics` on `/actuator/**`, and `admin-server` requires either a user login (UI) or `SCOPE_metrics_server` (instance registration).

### Tech Stack

- **Runtime:** Java 21
- **Framework:** Spring Boot 4.0
- **Build Tool:** Maven
- **Blocking (MVC):** `manager-app` (Spring MVC + Thymeleaf), `catalogue-service` (Spring MVC REST) and `admin-server` (Spring MVC + Spring Boot Admin Server) — Spring Web + `RestClient`.
- **Reactive (WebFlux):** `customer-app` (WebFlux + reactive Thymeleaf) and `feedback-service` (WebFlux REST) — Reactor (`Mono`/`Flux`) + reactive `WebClient`.
- **Database:** PostgreSQL (two separate databases, managed by Flyway for migrations) for `catalogue-service` and `manager-app`; MongoDB (reactive, schema-less) for `feedback-service`.
- **Templating (Frontend):** Thymeleaf
- **Security:** Spring Security — OAuth2 resource server (JWT) in `catalogue-service` (servlet: `HttpSecurity`/`SecurityFilterChain`), `feedback-service` (reactive: `ServerHttpSecurity`/`SecurityWebFilterChain`) and `admin-server` (servlet; resource server only for Bearer requests, `oauth2Login` for the UI, `client_credentials` for actuator polling); `customer-app` is a resource server only on its `@Order(0)` `/actuator/**` chain (`SCOPE_metrics`), while its UI stays OAuth2 login + client (token relay); `manager-app` likewise adds an `@Order(0)` `/actuator/**` resource-server chain (`SCOPE_metrics`) on top of its OAuth2 login + client UI; OAuth2 login + client (token relay) in `manager-app` (servlet) and `customer-app` (reactive); Keycloak as IdP
- **Monitoring:** Spring Boot Admin 4.0.4 — server (`admin-server`) + clients (`catalogue-service`, `feedback-service`); Grafana Tempo 3.1.1 for traces from all four business services (`customer-app`, `manager-app`, `catalogue-service`, `feedback-service`; `selmag-tempo` container, OTLP on `4317`/`4318`, query API on `3200`, config `config/tempo/tempo.yaml`); local how-to for metrics/logs/traces (VictoriaMetrics, Loki, Tempo, Grafana datasources, JVM dashboard) — `docs/MONITORING.md`; Grafana 13.3.0 runs in `docker-compose` and is also deployed in minikube (provisioned VictoriaMetrics, Loki and Tempo datasources + the same JVM dashboard); Loki 3.6.20 and Tempo 3.1.1 are deployed in minikube too

### Key Dependencies

- `org.springframework.boot:spring-boot-starter-web` (`catalogue-service`, `manager-app`)
- `org.springframework.boot:spring-boot-starter-webflux` (`customer-app`, `feedback-service`)
- `org.springframework.boot:spring-boot-starter-data-jpa`
- `org.springframework.boot:spring-boot-starter-data-mongodb-reactive` (`feedback-service`)
- `org.springframework.boot:spring-boot-starter-security`
- `org.springframework.boot:spring-boot-starter-actuator` (`admin-server`, `catalogue-service`, `customer-app`, `feedback-service`, `manager-app`)
- `io.micrometer:micrometer-registry-prometheus` (`admin-server`, `catalogue-service`, `customer-app`, `feedback-service`, `manager-app`) — exposes `/actuator/prometheus`
- `org.springframework.boot:spring-boot-starter-opentelemetry` (`customer-app`, `manager-app`, `catalogue-service`, `feedback-service`) — Micrometer Tracing OTel bridge + OTLP exporter for Tempo; it also pulls `micrometer-registry-otlp`, whose metrics export is disabled in config
- `org.springframework.boot:spring-boot-starter-restclient` (`manager-app`; arrives transitively via `spring-boot-admin-starter-client` in `catalogue-service`/`feedback-service`) — provides the auto-configured prototype `RestClient.Builder` with observations (client spans, metrics, `traceparent` propagation); a static `RestClient.builder()` bypasses all of it
- `com.github.loki4j:loki-logback-appender` (2.0.3, `admin-server`, `catalogue-service`, `customer-app`, `feedback-service`, `manager-app`) — Loki appender in `logback.xml`, enabled when the `LOKI` env var/property is defined
- `org.springframework.boot:spring-boot-starter-oauth2-resource-server` (`catalogue-service`, `feedback-service`, `customer-app`, `manager-app` — the last two only for the `/actuator/**` chain scraped by VictoriaMetrics)
- `org.springframework.boot:spring-boot-starter-oauth2-client` (`manager-app`, `customer-app`, and `feedback-service` — the latter only for the `client_credentials` registration used by its SBA client, not for login)
- `org.springframework.boot:spring-boot-starter-validation` (`catalogue-service`, `feedback-service`)
- `org.springframework.boot:spring-boot-starter-flyway`
- `org.flywaydb:flyway-database-postgresql`
- `org.postgresql:postgresql`
- `org.springframework.boot:spring-boot-starter-thymeleaf`
- `org.projectlombok:lombok` (for DTOs and entities)
- `org.springframework.boot:spring-boot-starter-test` (test)
- `org.springframework.boot:spring-boot-starter-webmvc-test` (test) — provides `@AutoConfigureMockMvc`
- `org.springframework.security:spring-security-test` (test)
- `org.springframework.boot:spring-boot-starter-webflux-test` (test, `customer-app`, `feedback-service`) — `WebTestClient` + `@AutoConfigureWebTestClient` (Boot 4 package `org.springframework.boot.webtestclient.autoconfigure`)
- `org.springframework.boot:spring-boot-starter-security-test` (test, `customer-app`, `feedback-service`) — reactive `mockUser()` / `csrf()` / `mockJwt()` mutators
- `io.projectreactor:reactor-test` (test, `customer-app`, `feedback-service`) — `StepVerifier`
- `org.springframework.restdocs:spring-restdocs-mockmvc` (test, `catalogue-service`)
- `org.springframework.restdocs:spring-restdocs-webtestclient` (test, `feedback-service`) — added for WebTestClient-based REST Docs, not yet used by the current tests
- `org.springdoc:springdoc-openapi-starter-webmvc-ui` / `springdoc-openapi-starter-webflux-ui` (3.0.3, `catalogue-service` / `feedback-service`) — OpenAPI spec at `/v3/api-docs`, Swagger UI at `/swagger-ui/index.html`; in `catalogue-service` the OAuth2 scheme is an `OpenAPI` bean (`security/OpenApiConfig`) whose Keycloak URLs come from `keycloak.uri` (so they can point at a non-localhost Keycloak), and `feedback-service` now uses the same pattern (`config/OpenApiConfig`; it previously hardcoded localhost in `@SecurityScheme`)
- `org.springframework.boot:spring-boot-restdocs` (test, `catalogue-service`) — provides `@AutoConfigureRestDocs`
- `org.asciidoctor:asciidoctor-maven-plugin` (parent `build`, with `spring-restdocs-asciidoctor` 4.0.0) — renders the REST Docs HTML
- `org.testcontainers:testcontainers-postgresql` (test, `catalogue-service`, `manager-app`)
- `org.testcontainers:testcontainers-mongodb` (test, `feedback-service`) — `MongoDBContainer`
- `org.springframework.boot:spring-boot-testcontainers` (test, `feedback-service`) — `@ServiceConnection` glue
- `org.wiremock:wiremock-standalone` (test, `customer-app`, `manager-app`)
- `de.codecentric:spring-boot-admin-starter-server` (4.0.4, `admin-server`) — SBA server + UI
- `de.codecentric:spring-boot-admin-starter-client` (4.0.4, `catalogue-service`, `feedback-service`) — auto-registration with the SBA server; overridden by each module's `ClientConfig` to add the Bearer token (`catalogue-service` servlet manager, `feedback-service` reactive manager + `block()`)

### Project Structure

- `./` - Maven parent project
- `catalogue-service/` - Backend REST API module (blocking MVC)
  - `src/main/java/com/drm/sandbox/catalogue/` - Java source
  - `src/main/java/com/drm/sandbox/catalogue/security/` - `SecurityConfig` (scope rules, including `/actuator/**` → `SCOPE_metrics`) and `ClientConfig` (SBA `RegistrationClient` override that adds a `client_credentials` Bearer token for instance registration)
  - `src/main/resources/application.yml` - common config: `spring.application.name`, OAuth2 client registration `catalogue-service-metrics-client`, management/tracing settings
  - `src/main/resources/application-standalone.yaml` - localhost datasource, Keycloak issuer, `keycloak.uri`, SBA client URL and OTLP endpoint
  - `src/main/resources/application-docker.yaml` / `application-k8s.yaml` - Compose names / Kubernetes Service DNS, Keycloak issuer, `keycloak.uri` and OTLP endpoint for those environments
  - `src/main/resources/db/migration/` - Flyway SQL migration scripts
  - `src/asciidoc/documentation.adoc` - REST Docs source; includes snippets generated by the IT
  - `src/test/java/com/drm/sandbox/catalogue/config/TestingBeans.java` - mock `JwtDecoder` for integration tests
  - `src/test/java/com/drm/sandbox/catalogue/controller/ProductRestControllerTest.java` / `ProductsRestControllerTest.java` - controller unit tests (Mockito)
  - `src/test/java/com/drm/sandbox/catalogue/service/DefaultProductServiceTest.java` - service unit test
  - `src/test/java/com/drm/sandbox/catalogue/repository/ProductRepositoryIT.java` - `@DataJpaTest` repository IT
  - `src/test/java/com/drm/sandbox/catalogue/controller/ProductRestControllerIT.java` - integration test for item-level `GET`/`PATCH`/`DELETE`; also the REST Docs-enabled test (`catalogue/products/find_all`)
  - `src/test/java/com/drm/sandbox/catalogue/controller/ProductsRestControllerIT.java` - integration test for collection `GET` and `POST`
  - `src/test/resources/application.yml` - Testcontainers PostgreSQL datasource; tracing/OTLP export disabled
  - `src/test/resources/sql/products.sql` - seed data for tests
- `manager-app/` - Admin web application module (blocking MVC)
  - `src/main/java/com/drm/sandbox/manager/` - Java source
  - `src/main/java/com/drm/sandbox/manager/entity/` - JPA entities (`User`, `Authority`, `Product`)
  - `src/main/java/com/drm/sandbox/manager/repository/` - Spring Data repositories (`UserRepository`)
  - `src/main/java/com/drm/sandbox/manager/security/` - `OAuthClientHttpRequestInterceptor` (Bearer token for service-to-service calls); `MUserDetailService` (legacy, not wired into the filter chain)
  - `src/main/java/com/drm/sandbox/manager/config/` - `SecurityConfig` (two ordered chains: `@Order(0)` `/actuator/**` resource server with `SCOPE_metrics`, `@Order(1)` UI OAuth2 login + client), `ClientBeans` (RestClient built from the auto-configured `RestClient.Builder` — observations/client spans/trace propagation — plus the OAuth interceptor)
  - `src/main/resources/application.yml` - common config: application name, OAuth2 client registration `keycloak`, management/tracing settings
  - `src/main/resources/application-standalone.yaml` - localhost datasource, Keycloak issuer and `selmag.services.catalogue.uri`
  - `src/main/resources/application-docker.yaml` / `application-k8s.yaml` - Compose names / Kubernetes Service DNS, issuer, catalogue URL and forwarding strategy for those environments
  - `src/main/resources/logback.xml` - console appender plus a `Loki4jAppender` (label `app = selmag-manager-app`) guarded by the `LOKI` property
  - `src/main/resources/db/migration/` - Flyway SQL migration scripts
  - `src/main/resources/templates/` - Thymeleaf HTML templates
  - `src/test/java/com/drm/sandbox/manager/config/TestingBeans.java` - mock OAuth2 client beans and a mocked `JwtDecoder` (needed by the actuator chain) for integration tests
  - `src/test/java/com/drm/sandbox/manager/security/OAuthClientHttpRequestInterceptorTest.java` - unit test for the Bearer-token interceptor
  - `src/test/java/com/drm/sandbox/manager/controller/ProductsControllerTest.java` / `ProductsControllerIT.java` - list/create unit test (Mockito) and integration test
  - `src/test/java/com/drm/sandbox/manager/controller/ProductControllerTest.java` / `ProductControllerIT.java` - item-level view/edit/delete unit and integration tests
  - `src/test/java/com/drm/sandbox/manager/actuator/ActuatorSecurityIT.java` - `/actuator/prometheus`: 401 without a token, 403 without `SCOPE_metrics`, 200 with it
- `customer-app/` - Customer storefront module (reactive WebFlux)
  - `src/main/java/com/drm/sandbox/customer/` - Java source
  - `src/main/java/com/drm/sandbox/customer/client/` - reactive `WebClient` clients (`WebClientProductsClient`, `WebClientFavouriteProductsClient`, `WebClientProductReviewsClient`) behind interfaces (`ProductsClient`, `FavouriteProductsClient`, `ProductReviewsClient`)
  - `src/main/java/com/drm/sandbox/customer/config/ClientConfig.java` - builds the `WebClient` beans (base URLs `selmag.services.catalogue.uri` / `selmag.services.feedback.uri`) from the auto-configured prototype `WebClient.Builder` carrying `ServerOAuth2AuthorizedClientExchangeFilterFunction` (default registration `keycloak`)
  - `src/main/java/com/drm/sandbox/customer/config/SecurityConfig.java` - two reactive chains: `@Order(0)` `/actuator/**` resource server (`SCOPE_metrics`, CSRF disabled, no-op security context) and `@Order(1)` UI OAuth2 client (`anyExchange().authenticated()`, `oauth2Login`, `oauth2Client`, CSRF left enabled)
  - `src/main/java/com/drm/sandbox/customer/controller/` - `ProductsController`, `ProductController` (return `Mono<String>` view names); `ProductController` also has a `@ModelAttribute` that republishes the `CsrfToken` under `CsrfRequestDataValueProcessor.DEFAULT_CSRF_ATTR_NAME`, which is what makes the reactive Thymeleaf `th:action` POST forms render the hidden `_csrf` field
  - `src/main/java/com/drm/sandbox/customer/entity/` - records `Product`, `FavouriteProduct`, `ProductReview`
  - `src/main/resources/application.yml` - common config: `server.port: 8083`, application name, OAuth2 client registration `keycloak` (client id `customer-app`), management/tracing settings
  - `src/main/resources/application-standalone.yml` - localhost catalogue/feedback URLs, Keycloak issuer, OTLP endpoint (sampling `1.0`)
  - `src/main/resources/application-docker.yml` / `application-k8s.yml` - Compose names / Kubernetes Service DNS, issuer, catalogue/feedback URLs, forwarding strategy and OTLP endpoint for those environments
  - `src/main/resources/logback.xml` - console appender plus a `Loki4jAppender` (label `app = selmag-customer-app`) guarded by the `LOKI` property
  - `src/main/resources/templates/customer/products/` - Thymeleaf templates (`list.html`, `favourites.html`, `product.html`)
  - `src/test/resources/application.yml` - disables OTLP tracing and metrics export so tests never call Tempo
  - `src/test/java/com/drm/sandbox/customer/config/TestConfig.java` - test beans: mocked reactive OAuth2 repositories, a mocked `ReactiveJwtDecoder` (the actuator chain needs one; tests do not activate the `standalone` profile), and `@Primary` `WebClient*Client` beans pointed at WireMock (`http://localhost:54321`)
  - `src/test/java/com/drm/sandbox/customer/controller/` - controller unit tests (`ProductsControllerTest`, `ProductControllerTest`) and WireMock-backed ITs (`ProductsControllerIT`, `ProductControllerIT`)
  - `src/test/java/com/drm/sandbox/customer/actuator/ActuatorSecurityIT.java` - `/actuator/prometheus`: 401 without a token, 403 without `SCOPE_metrics`, 200 with it
- `admin-server/` - Spring Boot Admin monitoring module (blocking MVC)
  - `src/main/java/com/drm/sandbox/admin/AdminApplication.java` - `@EnableAdminServer`
  - `src/main/java/com/drm/sandbox/admin/config/SecurityConfig.java` - two ordered `SecurityFilterChain`s: Bearer-request resource server (`SCOPE_metrics_server`) and UI `oauth2Login`; registers `OAuthHttpHeadersProvider`
  - `src/main/java/com/drm/sandbox/admin/web/client/OAuthHttpHeadersProvider.java` - attaches a `client_credentials` Bearer token (registration `keycloak`, scope `metrics`) to actuator polling requests
  - `src/main/resources/application-standalone.yaml` - port `8085`; two client registrations on client `admin-service` — `keycloak` (`client_credentials`) and `login` (`authorization_code` + `openid`)
  - no tests yet

- `feedback-service/` - Feedback REST API module (reactive WebFlux)
  - `src/main/java/com/drm/sandbox/feedback/` - Java source
  - `src/main/java/com/drm/sandbox/feedback/controller/` - `FavouriteProductsRestController` (token needed on every handler) and `ProductReviewsRestController` (token needed on `POST` only — reviews are listed per product, not per user), both taking `Mono<JwtAuthenticationToken>` to read the user's `sub`; `ExceptionHandlingControllerAdvice` (validation errors → `ProblemDetail`)
  - `src/main/java/com/drm/sandbox/feedback/service/` - `FavouriteProductsService` / `ProductReviewsService` interfaces + `Default*` implementations; the favourites methods all take the `userId`
  - `src/main/java/com/drm/sandbox/feedback/repository/` - reactive Spring Data MongoDB repositories (`FavouriteProductRepository` — `findAllByUserId`, `findByProductIdAndUserId`, `deleteByProductIdAndUserId`; `ProductReviewRepository`)
  - `src/main/java/com/drm/sandbox/feedback/config/` - `SecurityConfig` (reactive OAuth2 resource server), `MongoConfig` (`UuidRepresentation.STANDARD`), `OpenApiConfig` (OAuth2 scheme with Keycloak URLs from `keycloak.uri`)
  - `src/main/java/com/drm/sandbox/feedback/entity/` - `FavouriteProduct`, `ProductReview` (both carry a `userId`, filled from the JWT `sub`)
  - `src/main/java/com/drm/sandbox/feedback/config/ClientConfig.java` - SBA `RegistrationClient` override: blocking `RestClientRegistrationClient` whose interceptor gets a `client_credentials` token (client `feedback-service-metrics-client`, scope `metrics_server`) via the reactive `AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager` and `block()`s on it
  - `src/main/resources/application.yml` - common config: `server.port: 8084`, application name, OAuth2 client registration `feedback-service-metrics-client`, SBA off, springdoc OAuth settings, management/tracing settings
  - `src/main/resources/application-standalone.yml` - localhost MongoDB URI, Keycloak issuer, `keycloak.uri`, SBA client URL and OTLP endpoint
  - `src/main/resources/application-docker.yml` / `application-k8s.yml` - Compose names / Kubernetes Service DNS, issuer, `keycloak.uri`, SBA client and OTLP endpoint for those environments
  - `src/test/resources/application.yml` - disables tracing and OTLP metrics export so ITs never call Tempo
  - `src/main/resources/logback.xml` - console appender plus a `Loki4jAppender` (label `app = selmag-feedback-service`) guarded by the `LOKI` property
  - `src/test/java/com/drm/sandbox/feedback/config/TestConfig.java` - test beans: Testcontainers `MongoDBContainer("mongo:8")` with `@ServiceConnection` and a mocked `ReactiveJwtDecoder` (no Keycloak in tests)
  - `src/test/java/com/drm/sandbox/feedback/controller/FavouriteProductsRestControllerTest.java` / `ProductReviewsRestControllerTest.java` - controller unit tests (Mockito + `StepVerifier`)
  - `src/test/java/com/drm/sandbox/feedback/controller/FavouriteProductsRestControllerIT.java` / `ProductReviewsRestControllerTestIT.java` - reactive ITs (`@SpringBootTest` + `@AutoConfigureWebTestClient`, `mockJwt()`, MongoDB container); URIs include the full `/api/v1/feedback-api/...` prefix
  - `src/test/java/com/drm/sandbox/feedback/actuator/ActuatorSecurityIT.java` - `/actuator/prometheus`: 401 without a token, 403 without `SCOPE_metrics`, 200 with it (also starts the MongoDB container)
