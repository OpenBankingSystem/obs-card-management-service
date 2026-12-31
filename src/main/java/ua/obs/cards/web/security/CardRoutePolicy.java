package ua.obs.cards.web.security;

/** Exact endpoint/method roles. Unknown routes cannot inherit a broader machine role. */
final class CardRoutePolicy {
    private CardRoutePolicy() {
    }

    enum Role { HEALTH, CUSTOMER, READER, WRITER, TOKENIZER, BANK_CALLBACK, DETOKENIZER,
        RETENTION_REVIEWER, RETENTION_ERASER, DENIED }

    static Role role(String method, String path) {
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        boolean post = "POST".equals(method);
        if (read && (path.equals("/actuator/health") || path.equals("/actuator/health/liveness")
                || path.equals("/actuator/health/readiness"))) {
            return Role.HEALTH;
        }
        if (customer(method, path)) {
            return Role.CUSTOMER;
        }
        String internal = "/internal/v1/clients/[^/]+";
        if (post && path.matches(internal + "/vault-retention/review")) return Role.RETENTION_REVIEWER;
        if (post && path.matches(internal + "/vault-retention/[^/]+/erase")) return Role.RETENTION_ERASER;
        if (read && (path.matches(internal + "/cards(?:/[^/]+)?")
                || path.matches(internal + "/cards/[^/]+/commands/[^/]+")
                || path.matches(internal + "/stored-cards(?:/[^/]+)?"))) {
            return Role.READER;
        }
        if (post && path.matches(internal + "/stored-cards")) {
            return Role.TOKENIZER;
        }
        if (post && (path.matches(internal + "/cards/issue")
                || path.matches(internal + "/cards/[^/]+/commands")
                || path.matches(internal + "/stored-cards/[^/]+/rotate"))) {
            return Role.WRITER;
        }
        if ("DELETE".equals(method) && path.matches(internal + "/stored-cards/[^/]+")) {
            return Role.WRITER;
        }
        if (post && (path.matches("/bank/v1/clients/[^/]+/commands/[^/]+/result")
                || path.matches(internal + "/stored-cards/[^/]+/confirm"))) {
            return Role.BANK_CALLBACK;
        }
        if (post && path.matches("/vault/v1/clients/[^/]+/tokens/[^/]+/resolve")) {
            return Role.DETOKENIZER;
        }
        return Role.DENIED;
    }

    private static boolean customer(String method, String path) {
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        if (read && (path.matches("/api/v1/cards(?:/[^/]+)?")
                || path.matches("/api/v1/cards/[^/]+/commands/[^/]+")
                || path.matches("/api/v1/stored-cards(?:/[^/]+)?"))) {
            return true;
        }
        if ("POST".equals(method) && (path.equals("/api/v1/cards/issue")
                || path.matches("/api/v1/cards/[^/]+/commands") || path.equals("/api/v1/stored-cards"))) {
            return true;
        }
        return "DELETE".equals(method) && path.matches("/api/v1/stored-cards/[^/]+");
    }
}
