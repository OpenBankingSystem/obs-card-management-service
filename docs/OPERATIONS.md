# Запуск

JDK 25, Maven 3.9+, Docker. База піднімається окремо:

```sh
export CARDS_DB_PASSWORD='<local secret>'
docker compose up -d postgres
```

Для застосунку заповніть змінні з `.env.example` у середовищі процесу; Maven не завантажує `.env` автоматично. HTTP працює через HTTPS, за замовчуванням 8080; для локального запуску `CARDS_HTTP_PORT=18096`. Spring SSL bundle `cards-server` потребує CA, server certificate та private key. Серверний сертифікат має DNS SAN hostname, за яким звертаються клієнти/gateway. Не вмикайте forwarded identity headers для workload endpoint.

```sh
mvn spring-boot:run
```

Або побудуйте image з контекстом цього репозиторію:

```sh
docker build -t obs-card-management-service:local .
```

Flyway створює schema `cards`; Hibernate лише перевіряє її. Production database credentials, ключі та сертифікати передавайте через secrets; їх не додано до репозиторію. `compose.yml` запускає тільки локальну БД.

## Ключі

`CARDS_VAULT_ENCRYPTION_KEY` — незалежний випадковий 32-byte AES key у Base64; `CARDS_VAULT_FINGERPRINT_KEY` — інший випадковий ключ щонайменше 32 bytes. Відсутні, некоректні або однакові ключі зупиняють запуск. Генеруйте обидва окремими викликами, наприклад `openssl rand -base64 32`, та зберігайте в secret manager.

Для ротації задайте повний `cards.vault.encryption-keys` map через external YAML: старі ключі `v1`, новий `v2`, active-key-id `v2`. Переведіть активні токени через writer endpoint `rotate`; зберігайте старі ключі доки записи ще посилаються на них та доки потрібне відновлення backup. Ідентифікатори ключів незмінні. Fingerprint key має залишатися стабільним: його зміна вимагає окремої процедури міграції дедуплікації; не підміняйте його під час AES rotation.

## Інші сервіси

Налаштуйте `CARDS_AUTH_ADDRESS`, `CARDS_ACCESS_ADDRESS`, `CARDS_ACCOUNT_ADDRESS` та dependency certificate/private-key/CA разом. Потрібні справжні mTLS gRPC endpoints; відсутня конфігурація дає 503 для залежного запиту. Додайте SPIFFE workload карткового сервісу до:

- `AUTH_SESSION_READERS` в Auth;
- `ACCESS_RESOURCE_CALLERS` в Access;
- `ACCOUNT_READERS` в Account.

Окремо задайте incoming comma-separated `CARDS_READERS`, `CARDS_WRITERS`, `CARDS_BANK_CALLBACKS`, `CARDS_DETOKENIZERS`. Порожній список відмовляє у доступі. Для майбутнього зарплатного бекенду достатньо reader/writer до потрібних операцій; права на розкриття PAN надавайте процесу, якому ці реквізити потрібні для фактичного банківського виклику. Користувацький токен не замінює workload-сертифікат.

Gateway має backend `cards`, `GATEWAY_CARDS_URI=https://localhost:18096` та allowlist лише клієнтських маршрутів. Увімкніть його `upstream-tls` profile і налаштуйте `GATEWAY_UPSTREAM_TLS_CA`, `GATEWAY_UPSTREAM_TLS_CERTIFICATE`, `GATEWAY_UPSTREAM_TLS_PRIVATE_KEY`; gateway перевіряє CA і hostname. Внутрішні, bank, confirm/rotate і resolver маршрути gateway не публікує. Access містить нові permissions, проте ролі користувачів потрібно налаштувати окремо через наявні механізми.

Банківські providers та їх API див. [BANK-ADAPTER.md](BANK-ADAPTER.md). Код провайдера в конфігурації повинен відповідати uppercase providerCode у картці. Без реального adapter endpoint/credentials не буде банківського успіху: команда залишиться retryable. Адаптер потребує банківської ідемпотентності за command UUID та можливості дізнатися результат за ним. Wallet issuance виконується банківським адаптером за контрактом конкретного провайдера.

## Перевірка

```sh
./scripts/verify.sh
```

Скрипт перевіряє відсутність `var` і запускає весь Maven verify. На macOS налаштовує Docker socket override для Testcontainers/Ryuk. PostgreSQL tests використовують ізольовані тимчасові бази; network tests працюють на loopback зі створеними тестовими CA. Реальні банківські виклики під час перевірки не виконуються.
