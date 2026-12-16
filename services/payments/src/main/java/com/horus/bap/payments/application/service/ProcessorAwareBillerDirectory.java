package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.BillerDirectory;
import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The own biller table plus the billers of the card and loan processor (D-087). The own table wins on a code both have. */
public class ProcessorAwareBillerDirectory implements BillerDirectory {

    private static final Logger LOG = LoggerFactory.getLogger(ProcessorAwareBillerDirectory.class);

    private final BillerStore own;
    private final CoreBillers processor;
    private final Duration ttl;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(List<Biller> billers, Instant readAt) {
    }

    public ProcessorAwareBillerDirectory(BillerStore own, CoreBillers processor) {
        this(own, processor, Duration.ZERO, Clock.systemUTC());
    }

    /** @param ttl how long one tenant's processor list is reused; zero reads every time. A failed read is never cached. */
    public ProcessorAwareBillerDirectory(BillerStore own, CoreBillers processor, Duration ttl, Clock clock) {
        this.own = own;
        this.processor = processor;
        this.ttl = ttl;
        this.clock = clock;
    }

    private List<Biller> processorBillers(String tenantId) {
        Instant now = clock.instant();
        Cached hit = ttl.isZero() ? null : cache.get(tenantId);
        if (hit != null && hit.readAt().plus(ttl).isAfter(now)) {
            return hit.billers();
        }
        List<Biller> fresh = List.copyOf(processor.billers(tenantId));
        if (!ttl.isZero()) {
            cache.put(tenantId, new Cached(fresh, now));
        }
        return fresh;
    }

    @Override
    public List<Biller> list(String tenantId, BillerStatus status) {
        List<Biller> all = new ArrayList<>(own.list(tenantId, status));
        try {
            for (Biller b : processorBillers(tenantId)) {
                if ((status == null || b.status() == status) && all.stream().noneMatch(a -> a.billerCode().equals(b.billerCode()))) {
                    all.add(b);
                }
            }
        } catch (CoreUnavailable e) {
            LOG.warn("the processor's billers are left out of the list: {}", e.getMessage());
        }
        return all;
    }

    @Override
    public Optional<Biller> find(String tenantId, String billerCode) {
        Optional<Biller> mine = own.findByCode(tenantId, billerCode);
        if (mine.isPresent()) {
            return mine;
        }
        return processorBillers(tenantId).stream().filter(b -> b.billerCode().equals(billerCode)).findFirst();
    }
}
