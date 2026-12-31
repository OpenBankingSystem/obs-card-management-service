# Bank command adapter

The card service owns lifecycle commands and the issuing bank executes them. `BankGateway` submits a `BankInstruction` or retrieves a `BankReceipt` using the same command UUID. Commands contain card, client, holder and account references, product and form, holder name, controls, limits and optional wallet enrollment. They never contain PAN, CVV or PIN.

Configure the bank provider through `cards.bank.providers.<providerCode>`. The built-in adapter speaks the HTTP contract below; a bank with another API requires a protocol adapter implementing `BankGateway`. No production bank connection or credentials are supplied by this repository.

```yaml
cards:
  bank:
    connect-timeout: 5s
    request-timeout: 15s
    allow-http: false
    providers:
      ISSUER:
        base-url: ${BANK_ISSUER_URL}
        bearer-token: ${BANK_ISSUER_TOKEN}
        ssl-bundle: issuer
spring:
  ssl:
    bundle:
      pem:
        issuer:
          truststore:
            certificate: ${BANK_CA_CERTIFICATE}
```

`base-url` must use HTTPS without credentials, a query or a fragment. The default TLS trust store and hostname verification apply when `ssl-bundle` is omitted. A named Spring SSL bundle supplies custom trust, optional mutual TLS key material, and configured TLS protocols/ciphers. Missing bundles or credentials refuse dispatch with `BANK_NOT_CONFIGURED`; the service never substitutes simulated bank success. Keep credentials and key material in deployment secrets.

`allow-http` defaults to `false`. An explicit override accepts only `localhost`, `127.0.0.1` or `::1` for local fake-bank tests. It never permits an arbitrary remote HTTP host.

## Request contract

The adapter appends `/v1/card-commands` to the provider's base URL. Issuance, lifecycle, controls, limits and wallet actions share one POST endpoint. Polling uses `GET /v1/card-commands/{commandId}`. Both operations send:

```text
Authorization: Bearer <deployment credential>
Accept: application/json
Idempotency-Key: <command UUID>
X-Correlation-Id: <command UUID>
```

POST requests also use `Content-Type: application/json`. The command UUID must remain stable across retries; the bank must deduplicate commands using this key. The bank must make the same command available for inquiry. The adapter does not retry requests internally; persisted application commands control retries and polling.

The POST JSON is the `BankInstruction` record:

```json
{
  "commandId": "00000000-0000-4000-8000-000000000001",
  "cardId": "00000000-0000-4000-8000-000000000002",
  "clientId": "00000000-0000-4000-8000-000000000003",
  "holderId": "00000000-0000-4000-8000-000000000004",
  "accountId": "00000000-0000-4000-8000-000000000005",
  "providerCode": "ISSUER",
  "bankAccountId": "account-reference",
  "productCode": "debit",
  "form": "PHYSICAL",
  "holderName": "PERSON NAME",
  "bankCardId": null,
  "action": "ISSUE",
  "reason": null,
  "controls": {
    "onlinePayments": false,
    "mailPhoneOrders": false,
    "verificationRequired": true
  },
  "limits": [],
  "wallet": null
}
```

## Receipt contract

Every successful HTTP response must contain a JSON receipt with the original `commandId`, a nonblank `requestId` of at most 128 characters, and `outcome` equal to `PENDING`, `COMPLETED` or `REJECTED`. An optional wallet reference is limited to 256 characters; a supplied bank card ID is limited to 128. These opaque references use only ASCII letters, digits, underscore, period, colon or hyphen (`[A-Za-z0-9_.:-]`). A `PENDING` receipt is polled until a terminal outcome is received.

```json
{
  "commandId": "00000000-0000-4000-8000-000000000001",
  "requestId": "bank-request-reference",
  "outcome": "COMPLETED",
  "rejectionCode": null,
  "card": {
    "bankCardId": "bank-card-reference",
    "state": "ACTIVE",
    "pan": null,
    "maskedPan": "4111********1111",
    "expiry": "2030-12"
  },
  "walletReference": null
}
```

Configure the issuer to return only a masked number and expiry. Raw PAN is denied by default in both HTTP responses and callbacks. An unexpected non-null `card.pan` raises `UNEXPECTED_BANK_PAN` (502) without completing the command. The dispatcher retries with the same command ID. Stop unsolicited PAN at the issuer and investigate the incident without recording the response body.

An isolated card deployment may explicitly list issuing provider codes in `CARDS_PAN_ISSUER_PROVIDERS`. The callback checks the provider on the stored instruction. Only completed ISSUE or REPLACE commands can persist a PAN in the encrypted vault. Keep response format stable across retries and use the same provider allowlist across replicas. PAN must not enter the command table, lifecycle request payloads, error messages or logs. `BankCardData`, `BankReceipt`, `BankInstruction` and credential configuration redact their string representations. There is no response-body logging in this adapter. The application validates card state, identity and operation-specific response fields before changing a card.

## Failure handling

| Condition | Result |
| --- | --- |
| Provider, credentials, TLS bundle or transport configuration missing/invalid | HTTP 503 `BANK_NOT_CONFIGURED` |
| Network failure, deadline exceeded, interruption, HTTP 408/429/5xx | HTTP 503 `BANK_UNAVAILABLE` |
| HTTP 409 on submission | One inquiry with the same command UUID within the remaining request deadline |
| HTTP 401/403/404, HTTP 409 on inquiry, and other operational HTTP errors | HTTP 503 `BANK_UNAVAILABLE` |
| HTTP 400/422 | Terminal semantic rejection using a validated rejection receipt or generic `BANK_HTTP_400`/`BANK_HTTP_422` |
| Invalid JSON, another command ID, unknown outcome or invalid reference | HTTP 502 `BANK_INVALID_RESPONSE` |
| Response exceeds 256 KiB or redirect returned | HTTP 502 `BANK_INVALID_RESPONSE` |

Rejected receipt codes are restricted to uppercase letters, digits and underscores, beginning with a letter and at most 64 characters. Invalid codes become `BANK_REQUEST_REJECTED`. Raw HTTP error bodies and transport exception messages are never returned to callers. A generic HTTP rejection uses the command UUID as its local request correlation.

The adapter follows no redirects. Connect timeout defaults to 5 seconds and the total request deadline to 15 seconds; the deadline includes response-body delivery. Timeouts must be between 10 milliseconds and 30 seconds for connection, or 2 minutes for a request. These bounds and the response size limit protect the dispatcher from indefinitely waiting for a bank response.

Run `mvn -Dtest=HttpBankGatewayTest test` for the fake-bank tests covering stable idempotency across retries, inquiry, completion payloads and redaction, mismatch refusal, operational failures, rejected-code sanitization, bounded responses, streaming deadlines, redirect refusal and transport configuration. The test server listens only on loopback.
