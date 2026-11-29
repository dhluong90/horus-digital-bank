package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.application.port.in.AccountQuery.AccountView;
import com.horus.bap.ledger.application.port.in.HoldUseCase.ReleaseByKeyResult;
import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldAuditEntry;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.PostingScheme;
import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;

/** Wire shapes of the ledger API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }

        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record AccountDto(String accountId, String name, String maskedNumber, String currency, MoneyDto balance, MoneyDto availableBalance) {
        static AccountDto of(AccountView v) {
            return new AccountDto(v.account().accountId(), v.account().name(), v.account().maskedNumber(), v.account().currency(),
                    MoneyDto.of(v.balance()), MoneyDto.of(v.availableBalance()));
        }
    }

    record AccountList(List<AccountDto> data, String nextCursor, boolean hasNext) {
    }

    record BalanceDto(String accountId, MoneyDto balance, MoneyDto availableBalance, Instant asOf) {
    }

    record AccountFactsDto(String accountId, String partyId, String currency, String status, String productCode,
                           List<String> restrictions, MoneyDto dailyLimit, MoneyDto perTxLimit) {
        static AccountFactsDto of(Account a) {
            return new AccountFactsDto(a.accountId(), a.partyId(), a.currency(), a.status(), a.productCode(),
                    a.restrictions(),
                    a.dailyLimit() == null ? null : MoneyDto.of(a.dailyLimit()),
                    a.perTxLimit() == null ? null : MoneyDto.of(a.perTxLimit()));
        }
    }

    record HoldRequest(String paymentId, String accountId, MoneyDto amount, Instant expiresAt, String holdType,
                       String reason) {
    }

    record HoldDto(String holdId, String paymentId, String accountId, MoneyDto amount, String status, String holdType,
                   Instant createdAt, Instant expiresAt, String reason, String reviewedBy, Instant reviewedAt) {
        static HoldDto of(Hold h) {
            return new HoldDto(h.holdId(), h.paymentId(), h.accountId(), MoneyDto.of(h.amount()), h.status().name(),
                    h.holdType().name(), h.createdAt(), h.expiresAt(), h.freezeReason(), h.reviewedBy(), h.reviewedAt());
        }
    }

    record ReviewedReleaseRequest(String reviewReference, String reason, String makerActor) {
    }

    record HoldAuditDto(String auditId, String holdId, String holdType, String action, String actor, String reason,
                        Instant occurredAt) {
        static HoldAuditDto of(HoldAuditEntry e) {
            return new HoldAuditDto(e.auditId(), e.holdId(), e.holdType().name(), e.action(), e.actor(), e.reason(),
                    e.occurredAt());
        }
    }

    record HoldAuditListDto(String holdId, List<HoldAuditDto> data) {
    }

    record ExtendHoldRequest(Instant expiresAt) {
    }

    record ReleaseByKeyRequest(String holdKey) {
    }

    record ReleaseByKeyDto(String holdKey, String status, String holdId) {
        static ReleaseByKeyDto of(ReleaseByKeyResult r) {
            return new ReleaseByKeyDto(r.holdKey(), r.status(), r.holdId());
        }
    }

    record SweepExpiredDto(int sweptCount, List<String> holdIds) {
    }

    record CobPolicyRequest(String timeZone, Boolean cobOpen, LocalTime cobStart, LocalTime cobEnd, String cobPolicy) {
    }

    record CobPolicyDto(String timeZone, boolean cobOpen, LocalTime cobStart, LocalTime cobEnd, String cobPolicy,
                        boolean closedNow) {
        static CobPolicyDto of(TenantPolicy p, Instant now) {
            return new CobPolicyDto(p.timeZone(), p.cobOpen(), p.cobStart(), p.cobEnd(), p.cobPolicy(), p.isClosedAt(now));
        }
    }

    record CaptureRequest(String creditAccountId, String scheme) {
    }

    record PostingRequest(String paymentId, String holdId, String postingScheme, String debitAccountId,
                          String creditAccountId, MoneyDto amount) {
    }

    record PostingSchemeRequest(String scheme, String debitGlCode, String creditGlCode,
                                String debitCoreAccountId, String creditCoreAccountId) {
    }

    record PostingSchemeDto(String scheme, String debitGlCode, String creditGlCode,
                            String debitCoreAccountId, String creditCoreAccountId) {
        static PostingSchemeDto of(PostingScheme s) {
            return new PostingSchemeDto(s.scheme(), s.debitGlCode(), s.creditGlCode(),
                    s.debitCoreAccountId(), s.creditCoreAccountId());
        }
    }

    record PostingSchemeList(List<PostingSchemeDto> data) {
    }

    record LineDto(String accountId, String direction, MoneyDto amount, String glCode) {
    }

    record JournalDto(String journalId, String paymentId, String holdId, String postingScheme, String status,
                      String coreSyncStatus, String coreReference, List<LineDto> lines, Instant postedAt) {
        static JournalDto of(Journal j) {
            return new JournalDto(j.journalId(), j.paymentId(), j.holdId(), j.postingScheme(), j.status().name(),
                    j.isPosted() ? "SYNCED" : "PENDING", j.coreReference(),
                    j.lines().stream().map(l -> new LineDto(l.accountId(), l.direction().name(), MoneyDto.of(l.amount()), l.glCode())).toList(),
                    j.postedAt());
        }
    }
}
