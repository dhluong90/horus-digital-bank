package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.config.OpsSla;
import com.horus.bap.payments.domain.model.ops.HubCheck;
import com.horus.bap.payments.domain.model.ops.HubReport;
import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import com.horus.bap.payments.domain.model.ops.StatusClass;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The wire shapes of the payments operations API (#328 to #330). */
final class OpsDtos {

    private OpsDtos() {
    }

    record Page<T>(List<T> data, String nextCursor) {
        static <S, T> Page<T> of(Paged<S> p, Function<S, T> f) {
            return new Page<>(p.data().stream().map(f).toList(), p.nextCursor());
        }
    }

    record Money(String currency, long amountMinor) {
    }

    record CaseDto(String caseId, String paymentId, String kind, String reasonCode, String reasonText, String status, Money amount,
                   Instant openedAt, String claimedBy, String claimedByName, Instant leaseUntil, String preparedAction, String preparedBy,
                   String preparedByName, Instant preparedAt, String preparedReasonCode, String preparedNote, String preparedCheckId,
                   String decidedBy, String decidedByName, Instant decidedAt, String outcome, int rejectCount, String lastRejectReason,
                   Instant lastRejectedAt, boolean flaggedForSupervisor, Ageing ageing, Long version) {
        static CaseDto of(RepairCase c, OpsSla sla) {
            return new CaseDto(c.caseId(), c.paymentId(), c.kind(), c.reasonCode(), c.reasonText(), c.status().name(),
                    new Money(c.currency(), c.amountMinor()), c.openedAt(), c.claimedBy(), c.claimedByName(), c.leaseUntil(),
                    c.preparedAction() == null ? null : c.preparedAction().name(), c.preparedBy(), c.preparedByName(), c.preparedAt(),
                    c.preparedReasonCode(), c.preparedNote(), c.preparedCheckId(), c.decidedBy(), c.decidedByName(), c.decidedAt(),
                    c.outcome() == null ? null : c.outcome().name(), c.rejectCount(), c.lastRejectReason(), c.lastRejectedAt(),
                    c.flaggedForSupervisor(), Ageing.of(sla.repair(c)), c.version());
        }
    }

    /** How long a case has been open, when it is due and whether it is late. */
    record Ageing(long ageSeconds, Instant dueAt, boolean breached) {
        static Ageing of(OpsSla.Ageing a) {
            return new Ageing(a.ageSeconds(), a.dueAt(), a.breached());
        }
    }

    record HubCheckDto(String checkId, String hubStatus, String hubReference, Instant hubStatusAt, boolean submissionSeen, boolean finalStatus,
                       String reasonCode, String isoReasonCode, Instant checkedAt, String checkedBy, String source) {
        static HubCheckDto of(HubCheck h) {
            return new HubCheckDto(h.checkId(), h.hubStatus().name(), h.hubReference(), h.hubStatusAt(), h.submissionSeen(), h.finalStatus(),
                    h.reasonCode(), h.isoReasonCode(), h.checkedAt(), h.checkedBy(), h.source().name());
        }
    }

    record AuditDto(String action, String actor, String actorName, String actorRole, String otherActor, String otherName, String detail,
                    Instant at) {
    }

    record MoneyCaseDto(String moneyCaseId, String source, String sourceRef, String paymentId, String hubReference, Money amount, String owner,
                        boolean financeInvolved, Instant dueAt, boolean securityRaised, String note, String raisedBy, String raisedByName,
                        Instant createdAt, Ageing ageing) {
        static MoneyCaseDto of(MoneyCase m, OpsSla sla) {
            return new MoneyCaseDto(m.moneyCaseId(), m.source().name(), m.sourceRef(), m.paymentId(), m.hubReference(),
                    m.amountMinor() == null ? null : new Money(m.currency(), m.amountMinor()), m.owner(), m.financeInvolved(), m.dueAt(),
                    m.securityRaised(), m.note(), m.raisedBy(), m.raisedByName(), m.createdAt(), Ageing.of(sla.moneyCase(m)));
        }
    }

    record CaseDetailDto(CaseDto repairCase, List<HubCheckDto> hubChecks, List<AuditDto> audit, MoneyCaseDto moneyCase, List<String> failedReasons) {
    }

    record ClassTotalDto(String statusClass, long count, Map<String, Long> minorByCurrency) {
    }

    record RunDto(String runId, LocalDate businessDate, int revision, String dayStatus, Instant cutOffAt, Instant lastChangeAt, Instant generatedAt,
                  int ourCount, int hubCount, int matched, int mismatched, int hubOnly, int oursOnlyExceptions, int oursOnlyPending,
                  int changedAfterClose, boolean totalsAgree, boolean differenceExplained, boolean settledAgrees, boolean allAgree,
                  List<ClassTotalDto> hubTotals, List<ClassTotalDto> ourTotals, List<ClassTotalDto> totalsDifference, String startedBy,
                  Instant createdAt) {
        static RunDto of(MatchRun r) {
            return new RunDto(r.runId(), r.businessDate(), r.revision(), r.dayStatus(), r.cutOffAt(), r.lastChangeAt(), r.generatedAt(),
                    r.ourCount(), r.hubCount(), r.matched(), r.mismatched(), r.hubOnly(), r.oursOnlyExceptions(), r.oursOnlyPending(),
                    r.changedAfterClose(), r.totalsAgree(), r.differenceExplained(), r.settledAgrees(), r.allAgree(), totals(r.hubTotals()),
                    totals(r.ourTotals()), totals(r.totalsDifference()), r.startedBy(), r.createdAt());
        }

        private static List<ClassTotalDto> totals(Map<StatusClass, HubReport.ClassTotal> m) {
            return m.entrySet().stream().map(e -> new ClassTotalDto(e.getKey().name(), e.getValue().count(), e.getValue().minorByCurrency())).toList();
        }
    }

    record ItemDto(String itemId, String outcome, String paymentId, String endToEndId, String hubReference, String ourStatus, String ourClass,
                   String hubStatus, String hubClass, Money amount, Money hubAmount, Instant hubStatusAt, String classification, String detail,
                   String repairCaseId, String moneyCaseId, boolean needsWork) {
        static ItemDto of(MatchItem i) {
            return new ItemDto(i.itemId(), i.outcome().name(), i.paymentId(), i.endToEndId(), i.hubReference(), i.ourStatus(),
                    i.ourClass() == null ? null : i.ourClass().name(), i.hubStatus() == null ? null : i.hubStatus().name(),
                    i.hubClass() == null ? null : i.hubClass().name(), new Money(i.currency(), i.amountMinor()),
                    i.hubAmountMinor() == null ? null : new Money(i.hubCurrency(), i.hubAmountMinor()), i.hubStatusAt(),
                    i.classification(), i.detail(), i.repairCaseId(), i.moneyCaseId(), i.needsWork());
        }
    }

    static Map<String, Object> linked(ItemDto item, CaseDto repair, MoneyCaseDto money) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("item", item);
        if (repair != null) {
            m.put("repairCase", repair);
        }
        if (money != null) {
            m.put("moneyCase", money);
        }
        return m;
    }
}
