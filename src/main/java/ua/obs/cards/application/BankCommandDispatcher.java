package ua.obs.cards.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.bank.BankGateway;
import ua.obs.cards.application.bank.BankReceipt;
import ua.obs.cards.domain.CardProblem;

@Component
@ConditionalOnProperty(name = "cards.dispatch.enabled", havingValue = "true", matchIfMissing = true)
public final class BankCommandDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(BankCommandDispatcher.class);
    private final BankCommandLedger ledger;
    private final BankGateway bank;
    public BankCommandDispatcher(BankCommandLedger ledger, BankGateway bank) { this.ledger = ledger; this.bank = bank; }
    @Scheduled(fixedDelayString = "${cards.dispatch.interval:1000}")
    public void drain() {
        for (int index = 0; index < 10; index++) {
            DispatchTask task = ledger.claim();
            if (task == null) return;
            try {
                BankReceipt receipt = task.inquiry() ? bank.inquire(task.instruction().providerCode(), task.instruction().commandId())
                        : bank.submit(task.instruction());
                ledger.received(task, receipt);
            } catch (RuntimeException exception) {
                String code = exception instanceof CardProblem problem ? problem.code() : "BANK_DISPATCH_FAILURE";
                LOG.warn("Card command {} will retry: {}", task.instruction().commandId(), code);
                ledger.retry(task, code);
            }
        }
    }
}
