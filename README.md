# obs-card-management-service

Картковий бекенд на Java 25, Spring Boot 4.0.11, Spring Data JPA та PostgreSQL 18. Він зберігає токенізовані картки, керує банківськими картками й передає команди випуску та обслуговування банківському адаптеру. Розрахунок зарплати, реєстри виплат і перекази належать окремим сервісам.

Для запуску потрібен SunJSSE з `X25519MLKEM768` (перевірено на Temurin 25.0.5.1). [Спільна політика TLS 1.3](../obs-tls/README.md) забороняє класичний обмін ключами. Перед прямим викликом Maven виконайте `mvn -f ../obs-tls/pom.xml install`.

Два агрегати: `Card` відповідає за банківський стан та дозволені переходи, `StoredCard` — за токенізовані реквізити. Domain не залежить від Spring/JPA; application координує операції через порти; infrastructure реалізує PostgreSQL, криптографію й зовнішні виклики; web публікує клієнтський та workload API. У рукописному Java-коді використовуються явні типи.

Реалізовано випуск фізичних/віртуальних карток, активацію, призупинення/відновлення, закриття, перевипуск, налаштування online/MOTO/CNP, сумові й кількісні ліміти, а також запити на створення, призупинення, відновлення та видалення токена цифрового гаманця через банк. Стан змінюється після банківського результату. Один pending-запит на картку й `expectedRevision` захищають від суперечливих змін.

За замовчуванням сервіс очікує від емітента маску картки, а реєстрація PAN закрита. Спільний API Gateway не публікує реєстрацію. Для розкриття потрібні окремий дозвіл сервісу та підтверджений банком токен. Перед оновленням підготуйте незалежні ключі для пагінації й банківських квитанцій за [інструкцією розгортання](docs/OPERATIONS.md#порядок-оновлення).

PAN проходить Luhn та перевірку строку дії, шифрується AES-256-GCM з випадковим nonce й AAD token/client/holder. Зовні повертаються opaque UUID-токен і останні чотири цифри. HMAC fingerprint дедуплікує PAN тільки в межах клієнта/власника. Ключі зберігаються поза БД; CVV/PIN не приймаються. Зміни, розкриття PAN і ротація ключів мають аудит із викликачем. Відкликаний токен більше не розкривається; повторне додавання створює новий токен. Перевипуск із тим самим PAN та новим expiry атомарно відкликає старий токен.

Картка, idempotency receipt і банківська команда зберігаються однією транзакцією. Dispatcher забирає команди через `FOR UPDATE SKIP LOCKED`, виконує мережевий виклик поза транзакцією й використовує UUID команди як банківський idempotency key. Lease триває 180 секунд; retry має backoff до 5 хвилин і не відкидає запит із невідомим банківським результатом. Pending-запити перевіряються polling або завершуються callback. Банк зобов'язаний дедуплікувати запити за ключем.

Клієнтський API перевіряє Bearer через Auth, поточне членство й права `CARDS` через Access; company визначається перевіреним контекстом. Workload API потребує реального mTLS із SPIFFE URI SAN та окремими allowlist reader/writer/bank-callback/detokenizer. Заголовки не визначають workload identity. Account-сервіс підтверджує компанію, провайдера, активний стан і тип рахунку перед випуском.

Документація: [API](docs/API.md), [банківський адаптер](docs/BANK-ADAPTER.md), [запуск і конфігурація](docs/OPERATIONS.md).

```sh
./scripts/verify.sh
```

Перевірки використовують ізольований PostgreSQL 18, справжні HTTPS/mTLS-з'єднання та локальний HTTP-емулятор банку. Вони перевіряють конкурентну дедуплікацію, revision/lease conflicts, банківські callback/retry, шифрування, ізоляцію компаній, відкликання/перевипуск, права доступу й безпечні помилки. Потрібні JDK 25, Maven та Docker.

Реальна банківська інтеграція потребує endpoint, credentials і TLS матеріалів та відповідності контракту адаптера. Репозиторій містить виконуваний HTTP-адаптер і тестовий емулятор; конкретний протокол банку налаштовується або реалізується через `BankGateway`.

У всіх середовищах, крім явних профілів `dev`, `test` і `local`, потрібні обов'язковий mTLS на всіх маршрутах, окремі ролі шлюзів та `sslmode=verify-full` для PostgreSQL. Перевірте [розгортання і політику зберігання](docs/OPERATIONS.md#ізоляція-промислового-розгортання) перед оновленням. [Перегляд і видалення реквізитів](docs/API.md#перегляд-та-видалення-реквізитів) доступні лише окремим службовим процесам. За замовчуванням очищення вимкнено.

### Transactional audit

Mutations append protobuf JSON audit events to `cards.audit_outbox` in their local database transaction. A local relay publishes to `obs.audit.events.v1` with idempotence and broker acknowledgements; retry preserves event IDs. Rejected attempts are written independently after business rollback. Plain reads and idempotency replays do not append mutation events.

Kafka brokers use `spring.kafka.bootstrap-servers` (`AUDIT_KAFKA_BOOTSTRAP_SERVERS`). Standard `spring.kafka` TLS/SASL configuration applies. `obs.audit.relay-enabled=false` pauses publishing while durable audit writes remain active. `scripts/verify.sh` installs the sibling audit API contract before verification. Build the container from the banking directory: `docker build -f obs-card-management-service/Dockerfile .`.

Audit implementation and operating controls: [docs/AUDIT.md](docs/AUDIT.md).
