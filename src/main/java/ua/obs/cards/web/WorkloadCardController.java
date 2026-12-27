package ua.obs.cards.web;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.*;
import ua.obs.cards.domain.card.CardSnapshot;
import ua.obs.cards.domain.card.IssuanceDetails;
import ua.obs.cards.web.security.WorkloadIdentity;

@RestController
@RequestMapping("/internal/v1/clients/{clientId}/cards")
public class WorkloadCardController {
    private final CardRegistry cards;
    private final CardPages pages;
    public WorkloadCardController(CardRegistry cards, CardPages pages) { this.cards = cards; this.pages = pages; }
    @GetMapping
    public CardCommands.Page browse(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @RequestParam(required = false) UUID holderId, @RequestParam(defaultValue = "50") int pageSize,
            @RequestParam(defaultValue = "") String pageToken) {
        String binding = CardPages.binding(identity.workload(), clientId, holderId, pageSize);
        List<CardSnapshot> values = cards.browse(clientId, holderId, pages.decode(binding, pageToken), pageSize);
        return CardCommands.Page.from(new CardPage(values, values.size() == pageSize ? pages.encode(binding, values.getLast().id()) : ""));
    }
    @GetMapping("/{id}")
    public CardView inspect(@PathVariable UUID clientId, @PathVariable UUID id) { return CardView.from(cards.inspect(clientId, id)); }
    @PostMapping("/issue") @ResponseStatus(HttpStatus.ACCEPTED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_ISSUE_REQUESTED",operation="CREATE",resourceType="CARD")
    public CardCommands.Accepted order(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @RequestHeader("Idempotency-Key") String key, @RequestBody IssuanceDetails details) {
        return CardCommands.Accepted.from(cards.order(clientId, identity.workload(), key, details));
    }
    @PostMapping("/{id}/commands") @ResponseStatus(HttpStatus.ACCEPTED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_CHANGE_REQUESTED",operation="UPDATE",resourceType="CARD",resourceIndex=2)
    public CardCommands.Accepted change(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @PathVariable UUID id, @RequestHeader("Idempotency-Key") String key, @RequestBody CardCommands.Change request) {
        return CardCommands.Accepted.from(cards.requestChange(clientId, id, identity.workload(), key, request.expectedRevision(), request.mutation()));
    }
    @GetMapping("/{cardId}/commands/{id}")
    public CommandView progress(@PathVariable UUID clientId, @PathVariable UUID cardId, @PathVariable UUID id) {
        return cards.progress(clientId, cardId, id);
    }
}
