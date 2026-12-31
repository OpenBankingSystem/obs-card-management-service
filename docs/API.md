# Card API

Усі HTTP відповіді з картковими даними мають `Cache-Control: no-store`. Звичайні відповіді не містять PAN. Company/client ID означає компанію; `holderId` — стабільний ідентифікатор власника, який передає сервіс-ініціатор. Збереження картки не реєструє працівника й не створює зарплатний договір.

## Клієнтські маршрути

Скрізь, крім профілів `dev`, `test` і `local`, запит потребує і сертифіката дозволеного шлюзу, і клієнтського Bearer. Звичайний шлюз працює за `CARDS_CUSTOMER_GATEWAYS`. Для `POST /api/v1/stored-cards` потрібна окрема ізольована точка входу з `CARDS_PAN_ENROLLMENT_GATEWAYS` та явний дозвіл `CARDS_PAN_CUSTOMER_ENROLLMENT=true`. Спільний шлюз цей маршрут не публікує.

Потрібний `Authorization: Bearer <corporate context token>`. Auth повертає client/profile/user/session; Access перевіряється під час кожної операції без позитивного кешування.

| Метод | Маршрут | Призначення |
| --- | --- | --- |
| GET | `/api/v1/cards?holderId=...&pageSize=50&pageToken=...` | Сторінка банківських карток |
| GET | `/api/v1/cards/{cardId}` | Картка та її revision |
| POST | `/api/v1/cards/issue` | Заявка на випуск; відповідь 202 |
| POST | `/api/v1/cards/{cardId}/commands` | Заявка на зміну; відповідь 202 |
| GET | `/api/v1/cards/{cardId}/commands/{commandId}` | Результат банківського запиту |
| POST | `/api/v1/stored-cards` | Реєстрація PAN на ізольованій точці входу. За замовчуванням 403, після увімкнення й авторизації 201. На спільному gateway завжди 404 |
| GET | `/api/v1/stored-cards?holderId=...&pageSize=50&page=0` | Картки власника |
| GET | `/api/v1/stored-cards/{token}` | Безпечні метадані |
| DELETE | `/api/v1/stored-cards/{token}` | Відкликання токена |

`CARDS:READ` перевіряється щодо `CARD/cardId` або `STORED_CARD/token`. Списки спершу перевіряють `CARDS/clientId`, потім відфільтровують записи без scoped READ. `CARDS:ISSUE` потрібне для `CARDS/clientId` та `ACCOUNT/accountId`; `CARDS:MANAGE` — для цільової картки/токена; `CARDS:TOKENIZE` — для `CARDS/clientId`. Ці permissions додані до каталогу Access. Надавайте їх потрібним профілям через чинну політику Access.

Банківські картки використовують AES-GCM cursor, прив'язаний до user/profile/session/client/holder/pageSize зі строком 15 хвилин. `pageSize` 1..100; коротка чи порожня сторінка з непорожнім токеном потребує наступного запиту, бо недоступні записи відфільтровано. Список stored-cards використовує bounded offset: page 0..100000, pageSize 1..100; після фільтрації сторінка може бути короткою.

## Workload і банківські маршрути

Клієнтський TLS-сертифікат повинен містити рівно одну дозволену SPIFFE-ідентичність. У промислових профілях кожна роль має окрему ідентичність, а відсутній сертифікат зупиняє TLS-з'єднання. Для інших профілів відсутність сертифіката на службовому маршруті дає 401. Невідповідна роль дає 403. Ідентифікатор компанії в маршруті визначає область пошуку.

Для читання та звичайних змін використовуйте ролі reader і writer під `/internal/v1/clients/{clientId}/cards` та `/internal/v1/clients/{clientId}/stored-cards`. Реєстрація PAN потребує окремої ролі tokenizer. Випуск має суфікс `/cards/issue`, зміна — `/cards/{cardId}/commands`, прогрес — `/cards/{cardId}/commands/{commandId}`. Список банківських карток має cursor, прив'язаний до workload/client/holder/pageSize.

| Метод | Маршрут | Роль |
| --- | --- | --- |
| POST | `/bank/v1/clients/{clientId}/commands/{commandId}/result` | bank-callback |
| POST | `/internal/v1/clients/{clientId}/stored-cards` | tokenizer |
| POST | `/internal/v1/clients/{clientId}/stored-cards/{token}/confirm` | bank-callback |
| POST | `/internal/v1/clients/{clientId}/stored-cards/{token}/rotate` | writer |
| POST | `/vault/v1/clients/{clientId}/tokens/{token}/resolve` | detokenizer |
| POST | `/internal/v1/clients/{clientId}/vault-retention/review?after={token}` | retention-reviewer |
| POST | `/internal/v1/clients/{clientId}/vault-retention/{token}/erase` | retention-eraser |

Callback приймає `BankReceipt`, описаний у [контракті банківського адаптера](BANK-ADAPTER.md). Результат містить той самий commandId та незмінний requestId. Повторна ідентична terminal-відповідь повертає поточний результат; суперечливий результат — 409. Таблиця команд зберігає HMAC відповіді. Для банків зі списку `CARDS_PAN_ISSUER_PROVIDERS` сервіс може окремо зберегти PAN у зашифрованому сховищі під час випуску або перевипуску.

PAN resolver повертає `{"pan":"...","expiry":"YYYY-MM"}` лише для `CONFIRMED` і фіксує викликача в аудиті. Ідентифікатор компанії має відповідати власнику токена. `REGISTERED` повертає 409 `STORED_CARD_NOT_CONFIRMED`, `REVOKED` повертає 410, прострочений `DEBIT` або `BOTH` повертає 409. Лише довірений банківський процес може підтвердити токен. Після повторної реєстрації чи заміни перевіряйте стан нового токена. Сервіс, що ініціює платіж, повинен окремо авторизувати операцію й перевірити її відповідність `purpose`.

### Перегляд та видалення реквізитів

Викличте `review` без тіла та без `after` для першої сторінки. Наступну отримайте з `after`, що дорівнює одержаному `nextAfter`. Коли наступної сторінки немає, курсор порожній. На одній сторінці до 100 прострочених або відкликаних записів однієї компанії. `dueOnPage` рахує записи, для яких минув строк, навіть коли видалення вимкнене. У звіті є `reportId`, `asOf`, `policyId`, `erasureEnabled` та `items`. Кожен елемент містить `token`, `version`, `reason`, `eligibleAt` та `due`. Порожній `eligibleAt` означає, що правила не передбачають видалення. Звіт не розкриває реквізитів картки.

На підставі перевіреного звіту й дозволу банку окремий процес може викликати `erase` для одного токена. Тіло містить UUID чинної політики й версію запису з відповідної сторінки. Приклад формату із синтетичними значеннями

```json
{"policyId":"bb8463c1-726b-4b6c-bc52-e706d7524b8c","expectedVersion":2}
```

Під блокуванням сервіс повторно перевіряє компанію, політику, версію і строки. Застосоване видалення та його повтор за тієї самої політики повертають 204. Повтор не створює другу успішну подію. Видалений токен лишається `REVOKED`, поля `maskedPan` і `expiry` стають порожніми. Розкриття через `resolve` повертає 410.

| Відповідь | Причина |
|---|---|
| 400 `INVALID_ERASURE_APPROVAL` | Немає обов'язкових полів або версія від'ємна |
| 403 `VAULT_ERASURE_DISABLED` | Видалення вимкнене |
| 404 `STORED_CARD_NOT_FOUND` | У цієї компанії немає такого токена |
| 409 `VAULT_POLICY_CHANGED` | Політика змінилася |
| 409 `VAULT_REVIEW_STALE` | Запис змінився, потрібний новий звіт |
| 409 `VAULT_RETENTION_NOT_DUE` | Правило не дозволяє видалення або ще не минув строк |

## Випуск

Потрібний `Idempotency-Key` з 1..128 символів `[A-Za-z0-9_.:-]`. Ключ scoped до client і user/workload. Повторення того самого payload повертає ту саму команду; інший payload — 409.

```json
{
  "holderId": "019aac42-42c0-7000-8000-000000000001",
  "accountId": "019aac42-42c0-7000-8000-000000000002",
  "providerCode": "ISSUER",
  "productCode": "DEBIT_STANDARD",
  "form": "PHYSICAL",
  "holderName": "PERSON NAME"
}
```

providerCode: 1..32 uppercase ASCII letters/digits/underscore/hyphen; productCode: 1..64 ASCII letters/digits/underscore/dot/hyphen; holderName: 1..26 uppercase Latin letters, spaces, apostrophe, dot, hyphen, перший символ літера. Account має належати company та provider, бути ACTIVE і CURRENT або CARD. Валюта та bankAccountId надходять із Account.

## Зміна картки

```json
{"expectedRevision":2,"action":"SUSPEND","reason":"CUSTOMER_REQUEST"}
```

Доступні `ACTIVATE`, `SUSPEND`, `RESUME`, `CLOSE`, `REPLACE`, `UPDATE_CONTROLS`, `UPDATE_LIMITS`, `PROVISION_WALLET`, `SUSPEND_WALLET`, `RESUME_WALLET`, `REMOVE_WALLET`. ISSUE використовується лише через issuance endpoint. Revision збільшується під час приймання команди та її завершення; для наступної команди перечитайте картку. Одночасна незавершена команда або неправильний стан — 409. Відхилена зміна залишає попередній банківський стан; відхилений випуск дає DECLINED.

```json
{
  "expectedRevision": 2,
  "action": "UPDATE_CONTROLS",
  "controls": {"onlinePayments": true, "mailPhoneOrders": false, "verificationRequired": true}
}
```

```json
{
  "expectedRevision": 4,
  "action": "UPDATE_LIMITS",
  "limits": [{"category":"CASH_ATM","period":"DAY","currency":"UAH","amountMinor":100000,"transactionCount":5}]
}
```

Категорії: TOTAL/CASH_ATM/POS/ONLINE/OTHER. Періоди: INSTANT/DAY/WEEK/MONTH/QUARTER/YEAR. Суми у minor units, невід'ємні; 0 означає нульовий ліміт. transactionCount optional, невід'ємний; валюта збігається з рахунком. Не більше 32 унікальних category/period/currency; порожній список скидає ліміти. Вони передаються банку, облік фактичного витрачання веде банк.

```json
{"expectedRevision":6,"action":"PROVISION_WALLET","wallet":{"walletProvider":"APPLE_PAY","deviceReference":"device-opaque-id"}}
```

Банк виконує network tokenization та повертає opaque walletReference. Готовий токен мережі не генерується локально. Створення гаманця дозволене для ACTIVE-картки; одного активного токена для provider/device; не більше 32 записів на картку. Закриття/перевипуск позначають старі wallet references REMOVED.

## Токенізоване зберігання

```json
{"holderId":"019aac42-42c0-7000-8000-000000000001","pan":"4111111111111111","expiry":"2035-12","purpose":"BOTH"}
```

PAN — 12..19 ASCII digits, Luhn; purpose DEBIT/CREDIT/BOTH; expiry обов'язковий YYYY-MM, рік 2000..9999. DEBIT/BOTH не приймають прострочені картки. Той самий PAN/client/holder з іншими expiry/purpose — 409; для поновлення банківської картки використовується REPLACE. CVV/PIN і невідомі поля — 400. Повторні JSON keys — 400; body більше 128 KiB — 413.

Відповідь містить token/clientId/holderId/maskedPan/expiry/purpose/state/createdAt. Карткові/command IDs — UUIDv7; opaque vault tokens — випадкові UUIDv4. Health endpoints `/actuator/health`, `/liveness`, `/readiness` доступні без auth (повні шляхи під `/actuator/health`).
