# Card API

Усі HTTP відповіді з картковими даними мають `Cache-Control: no-store`. Звичайні відповіді не містять PAN. Company/client ID означає компанію; `holderId` — стабільний ідентифікатор власника, який передає сервіс-ініціатор. Збереження картки не реєструє працівника й не створює зарплатний договір.

## Клієнтські маршрути

Потрібний `Authorization: Bearer <corporate context token>`. Auth повертає client/profile/user/session; Access перевіряється під час кожної операції без позитивного кешування.

| Метод | Маршрут | Призначення |
| --- | --- | --- |
| GET | `/api/v1/cards?holderId=...&pageSize=50&pageToken=...` | Сторінка банківських карток |
| GET | `/api/v1/cards/{cardId}` | Картка та її revision |
| POST | `/api/v1/cards/issue` | Заявка на випуск; відповідь 202 |
| POST | `/api/v1/cards/{cardId}/commands` | Заявка на зміну; відповідь 202 |
| GET | `/api/v1/cards/{cardId}/commands/{commandId}` | Результат банківського запиту |
| POST | `/api/v1/stored-cards` | Токенізоване збереження; відповідь 201 |
| GET | `/api/v1/stored-cards?holderId=...&pageSize=50&page=0` | Картки власника |
| GET | `/api/v1/stored-cards/{token}` | Безпечні метадані |
| DELETE | `/api/v1/stored-cards/{token}` | Відкликання токена |

`CARDS:READ` перевіряється щодо `CARD/cardId` або `STORED_CARD/token`. Списки спершу перевіряють `CARDS/clientId`, потім відфільтровують записи без scoped READ. `CARDS:ISSUE` потрібне для `CARDS/clientId` та `ACCOUNT/accountId`; `CARDS:MANAGE` — для цільової картки/токена; `CARDS:TOKENIZE` — для `CARDS/clientId`. Ці permissions додані до каталогу Access. Надавайте їх потрібним профілям через чинну політику Access.

Банківські картки використовують AES-GCM cursor, прив'язаний до user/profile/session/client/holder/pageSize зі строком 15 хвилин. `pageSize` 1..100; коротка чи порожня сторінка з непорожнім токеном потребує наступного запиту, бо недоступні записи відфільтровано. Список stored-cards використовує bounded offset: page 0..100000, pageSize 1..100; після фільтрації сторінка може бути короткою.

## Workload і банківські маршрути

Реальний TLS клієнтський сертифікат повинен містити рівно одну дозволену SPIFFE URI identity. Reader та writer allowlist можуть мати спільні записи; для PAN потрібний явний detokenizer grant. Відсутній сертифікат — 401, інша роль — 403. Ідентифікатори company у маршруті обмежують усі звернення до сховища.

Reader/writer маршрути повторюють наведені операції під `/internal/v1/clients/{clientId}/cards` та `/internal/v1/clients/{clientId}/stored-cards`. Випуск має суфікс `/cards/issue`, зміна — `/cards/{cardId}/commands`, прогрес — `/cards/{cardId}/commands/{commandId}`. Список банківських карток має cursor, прив'язаний до workload/client/holder/pageSize.

| Метод | Маршрут | Роль |
| --- | --- | --- |
| POST | `/bank/v1/clients/{clientId}/commands/{commandId}/result` | bank-callback |
| POST | `/internal/v1/clients/{clientId}/stored-cards/{token}/confirm` | bank-callback |
| POST | `/internal/v1/clients/{clientId}/stored-cards/{token}/rotate` | writer |
| POST | `/vault/v1/clients/{clientId}/tokens/{token}/resolve` | detokenizer |

Callback приймає `BankReceipt`, описаний у [контракті банківського адаптера](BANK-ADAPTER.md). Результат містить той самий commandId та незмінний requestId. Повторна ідентична terminal-відповідь повертає поточний результат; суперечливий результат — 409. JSON банківської відповіді та PAN не зберігаються: для дедуплікації terminal-результату використовується HMAC.

PAN resolver повертає `{"pan":"...","expiry":"YYYY-MM"}` та пише аудит викликача. Company має відповідати власнику токена. REVOKED повертає 410, прострочений DEBIT/BOTH — 409. Підтвердження токена дозволене лише довіреному банківському процесу; саме додавання означає REGISTERED, а не верифікацію власника. Сервіс платежів має враховувати purpose і confirmation під час дебетових операцій.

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
