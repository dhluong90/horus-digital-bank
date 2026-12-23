package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.BillerUseCase;
import com.horus.bap.payments.application.port.out.BillerDirectory;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Reads tenant biller configurations and settlement modes (W14), checks a reference and reads card and loan figures (#310). */
public class BillerService implements BillerUseCase {

    /** The budget key of figure reads, so they never share a count with proxy lookups. */
    static final String FIGURES_BUDGET = "biller-figures:";

    private final BillerDirectory directory;
    private final CoreBillers processor;
    private final ProxyLookupBudget budget;
    private final int maxFigureReads;
    private final Duration window;
    private final Clock clock;

    public BillerService(BillerDirectory directory, CoreBillers processor, ProxyLookupBudget budget, int maxFigureReads,
                         Duration window, Clock clock) {
        this.directory = directory;
        this.processor = processor;
        this.budget = budget;
        this.maxFigureReads = maxFigureReads;
        this.window = window;
        this.clock = clock;
    }

    @Override
    public List<Biller> list(String tenantId, BillerStatus status) {
        return directory.list(tenantId, status);
    }

    @Override
    public Biller get(String tenantId, String billerCode) {
        try {
            return directory.find(tenantId, billerCode).orElseThrow(() -> new BillerNotFound(billerCode));
        } catch (CoreUnavailable e) {
            throw new BillerNotFound(billerCode); // a read for display: the bank's own billers are answered, the processor's are not guessed
        }
    }

    @Override
    public void checkReference(String tenantId, String billerCode, String reference) {
        Biller biller = find(tenantId, billerCode).filter(b -> b.status() == BillerStatus.ACTIVE)
                .orElseThrow(() -> new BillerNotFound(billerCode));
        if (!biller.accepts(reference)) {
            throw referenceInvalid();
        }
    }

    @Override
    public Optional<BillerFigures> figures(String tenantId, String customerId, String billerCode, String reference) {
        Biller biller = find(tenantId, billerCode).filter(b -> b.status() == BillerStatus.ACTIVE)
                .orElseThrow(() -> new BillerNotFound(billerCode));
        if (!biller.accepts(reference)) {
            throw referenceInvalid();
        }
        if (Biller.UTILITY.equals(biller.kind())) {
            return Optional.empty(); // a utility has no figures to show
        }
        Instant now = clock.instant();
        long size = window.toSeconds();
        Instant windowStart = Instant.ofEpochSecond(now.getEpochSecond() - Math.floorMod(now.getEpochSecond(), size));
        if (budget.recordAttempt(tenantId, FIGURES_BUDGET + customerId, windowStart) > maxFigureReads) {
            throw new ProblemException(429, "BILLER_LOOKUPS_LIMITED", "Too many requests",
                    "Too many reads in a short time. Try again in a minute.");
        }
        try {
            // Only the owner sees the figures. For anyone else, or an unknown reference, there is simply nothing to show;
            // the payment itself is still allowed, so the answer tells nothing about which references exist.
            return processor.figures(tenantId, billerCode, reference.trim()).filter(f -> customerId != null && customerId.equals(f.customerId()));
        } catch (CoreUnavailable e) {
            return Optional.empty();
        }
    }

    private Optional<Biller> find(String tenantId, String billerCode) {
        try {
            return directory.find(tenantId, billerCode);
        } catch (CoreUnavailable e) {
            throw ProblemException.unavailable("BILLER_DIRECTORY_UNAVAILABLE", "The biller list could not be read. Try again.");
        }
    }

    /** One refusal for a wrong format and a wrong check digit: nothing says which part failed. */
    static ProblemException referenceInvalid() {
        return ProblemException.unprocessable("BILLER_REFERENCE_INVALID", "Reference not accepted",
                "This reference is not valid for this biller. Check it and try again.");
    }
}
