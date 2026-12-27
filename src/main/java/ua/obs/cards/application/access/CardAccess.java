package ua.obs.cards.application.access;

public interface CardAccess {
    AccessIdentity authenticate(String token);

    void require(AccessIdentity identity, String action, String resourceType, String resourceId);

    boolean allowed(AccessIdentity identity, String action, String resourceType, String resourceId);
}
