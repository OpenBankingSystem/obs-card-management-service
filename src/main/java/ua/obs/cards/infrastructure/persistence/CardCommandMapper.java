package ua.obs.cards.infrastructure.persistence;

import ua.obs.cards.application.port.CardCommand;

final class CardCommandMapper {
    private CardCommandMapper() {
    }

    static CardCommand toModel(CardCommandEntity entity) {
        CardCommand command = new CardCommand(entity.id());
        command.cardId(entity.cardId());
        command.clientId(entity.clientId());
        command.actor(entity.actor());
        command.idempotencyKey(entity.idempotencyKey());
        command.fingerprint(entity.fingerprint());
        command.action(entity.action());
        command.mutationJson(entity.mutationJson());
        command.instructionJson(entity.instructionJson());
        command.status(entity.status());
        command.requestId(entity.requestId());
        command.rejectionCode(entity.rejectionCode());
        command.attempts(entity.attempts());
        command.nextAttempt(entity.nextAttempt());
        command.leaseId(entity.leaseId());
        command.leaseUntil(entity.leaseUntil());
        command.receiptFingerprint(entity.receiptFingerprint());
        command.createdAt(entity.createdAt());
        command.updatedAt(entity.updatedAt());
        return command;
    }

    static CardCommandEntity apply(CardCommandEntity entity, CardCommand command) {
        entity.cardId(command.cardId());
        entity.clientId(command.clientId());
        entity.actor(command.actor());
        entity.idempotencyKey(command.idempotencyKey());
        entity.fingerprint(command.fingerprint());
        entity.action(command.action());
        entity.mutationJson(command.mutationJson());
        entity.instructionJson(command.instructionJson());
        entity.status(command.status());
        entity.requestId(command.requestId());
        entity.rejectionCode(command.rejectionCode());
        entity.attempts(command.attempts());
        entity.nextAttempt(command.nextAttempt());
        entity.leaseId(command.leaseId());
        entity.leaseUntil(command.leaseUntil());
        entity.receiptFingerprint(command.receiptFingerprint());
        entity.createdAt(command.createdAt());
        entity.updatedAt(command.updatedAt());
        return entity;
    }
}
