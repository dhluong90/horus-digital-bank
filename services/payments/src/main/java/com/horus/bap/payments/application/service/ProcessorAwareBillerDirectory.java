package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.BillerDirectory;
import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The own biller table plus the billers of the card and loan processor (D-087). The own table wins on a code both have. */
public class ProcessorAwareBillerDirectory implements BillerDirectory {

    private static final Logger LOG = LoggerFactory.getLogger(ProcessorAwareBillerDirectory.class);

    private final BillerStore own;
    private final CoreBillers processor;

    public ProcessorAwareBillerDirectory(BillerStore own, CoreBillers processor) {
        this.own = own;
        this.processor = processor;
    }

    @Override
    public List<Biller> list(String tenantId, BillerStatus status) {
        List<Biller> all = new ArrayList<>(own.list(tenantId, status));
        try {
            for (Biller b : processor.billers(tenantId)) {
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
        return processor.billers(tenantId).stream().filter(b -> b.billerCode().equals(billerCode)).findFirst();
    }
}
