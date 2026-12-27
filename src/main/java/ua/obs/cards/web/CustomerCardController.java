package ua.obs.cards.web;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.CustomerCards;
import ua.obs.cards.application.CommandView;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.domain.card.IssuanceDetails;
import ua.obs.cards.web.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/cards")
public class CustomerCardController {
    private final CustomerCards cards;
    public CustomerCardController(CustomerCards cards) { this.cards = cards; }
    @GetMapping
    public CardCommands.Page browse(@CurrentUser AccessIdentity identity,
            @RequestParam(required = false) UUID holderId, @RequestParam(defaultValue = "50") int pageSize,
            @RequestParam(defaultValue = "") String pageToken) {
        return CardCommands.Page.from(cards.browse(identity, holderId, pageSize, pageToken));
    }
    @GetMapping("/{id}")
    public CardView inspect(@CurrentUser AccessIdentity identity, @PathVariable UUID id) { return CardView.from(cards.inspect(identity, id)); }
    @PostMapping("/issue") @ResponseStatus(HttpStatus.ACCEPTED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_ISSUE_REQUESTED",operation="CREATE",resourceType="CARD")
    public CardCommands.Accepted order(@CurrentUser AccessIdentity identity, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody IssuanceDetails details) {
        return CardCommands.Accepted.from(cards.order(identity, key, details));
    }
    @PostMapping("/{id}/commands") @ResponseStatus(HttpStatus.ACCEPTED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_CHANGE_REQUESTED",operation="UPDATE",resourceType="CARD",resourceIndex=1)
    public CardCommands.Accepted change(@CurrentUser AccessIdentity identity, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String key, @RequestBody CardCommands.Change request) {
        return CardCommands.Accepted.from(cards.requestChange(identity, id, key, request.expectedRevision(), request.mutation()));
    }
    @GetMapping("/{cardId}/commands/{id}")
    public CommandView progress(@CurrentUser AccessIdentity identity, @PathVariable UUID cardId, @PathVariable UUID id) {
        return cards.progress(identity, cardId, id);
    }
}
