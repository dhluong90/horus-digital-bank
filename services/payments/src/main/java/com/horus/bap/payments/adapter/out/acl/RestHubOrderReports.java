package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.HubOrderReports;
import com.horus.bap.payments.domain.model.ops.HubReport;
import com.horus.bap.payments.domain.model.ops.StatusClass;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /hub/v1/order-reports} of {@code payment-hub-acl} 1.3.0 (libs/adapter-sdk/api/payment-hub-acl.yaml). Reads every page of one
 * snapshot. A snapshot that expired ({@code 410}) is started again once, from the first page; a second expiry, a failed page, or a day
 * larger than the limit ends the read as {@link Incomplete}: a partial report is never returned (the caller never concludes "missing").
 */
public class RestHubOrderReports implements HubOrderReports {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestHubOrderReports(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                               ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    @Override
    public HubReport read(String tenantId, LocalDate businessDate, int pageSize, int maxLines) {
        try {
            return readOnce(tenantId, businessDate, pageSize, maxLines);
        } catch (SnapshotExpired first) {
            try {
                return readOnce(tenantId, businessDate, pageSize, maxLines);
            } catch (SnapshotExpired second) {
                throw new Incomplete("The report snapshot expired twice.", second);
            }
        }
    }

    private static final class SnapshotExpired extends RuntimeException {
        SnapshotExpired() {
            super("snapshot expired", null, false, false);
        }
    }

    private HubReport readOnce(String tenantId, LocalDate day, int pageSize, int maxLines) {
        List<HubReport.Line> lines = new ArrayList<>();
        List<HubReport.OursOnly> oursOnly = new ArrayList<>();
        JsonNode first = null;
        String cursor = null;
        long oursOnlyCount = 0;
        boolean truncated = false;
        do {
            JsonNode page = page(tenantId, day, pageSize, cursor);
            if (first == null) {
                first = page;
                JsonNode o = page.path("oursOnly");
                oursOnlyCount = o.path("count").asLong(0);
                truncated = o.path("truncated").asBoolean(false);
                for (JsonNode i : o.path("items")) {
                    oursOnly.add(new HubReport.OursOnly(i.path("paymentId").asString(), i.path("endToEndId").asString(),
                            i.path("classification").asString(), Instant.parse(i.path("sentAt").asString())));
                }
            }
            for (JsonNode l : page.path("data")) {
                lines.add(line(l));
            }
            if (lines.size() > maxLines) {
                throw new Incomplete("The day has more than " + maxLines + " orders; the report was not read in full.", null);
            }
            cursor = page.path("hasNext").asBoolean(false) ? page.path("nextCursor").asString() : null;
        } while (cursor != null);
        if (truncated || oursOnlyCount > oursOnly.size()) {
            throw new Incomplete("The hub's list of orders we sent that it does not hold is longer than the page the ACL gave.", null);
        }
        return new HubReport(day, first.path("snapshotId").asString(), first.path("dayStatus").asString("OPEN"), instant(first, "cutOffAt"),
                instant(first, "lastChangeAt"), Instant.parse(first.path("generatedAt").asString()),
                first.path("controlTotals").path("orderCount").asLong(lines.size()), totals(first.path("controlTotals")), List.copyOf(lines),
                List.copyOf(oursOnly), oursOnlyCount);
    }

    private JsonNode page(String tenantId, LocalDate day, int pageSize, String cursor) {
        try {
            JsonNode body = client.get().uri(b -> {
                b.path("/hub/v1/order-reports").queryParam("businessDate", day.toString()).queryParam("limit", pageSize);
                if (cursor != null) {
                    b.queryParam("cursor", cursor);
                }
                return b.build();
            }).headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(JsonNode.class);
            if (body == null) {
                throw new Incomplete("The hub's report page was empty.", null);
            }
            return body;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 410) {
                throw new SnapshotExpired();
            }
            if (status == 422) {
                throw new NotSupported("The hub gives no order report; reconciliation covers only orders we know, by status query.");
            }
            throw new Incomplete("payment-hub-acl answered " + status + " for a report page.", e);
        } catch (ResourceAccessException e) {
            throw new Incomplete("payment-hub-acl did not answer a report page.", e);
        } catch (RestClientException e) {
            throw new Incomplete("payment-hub-acl answered a report page that cannot be read.", e);
        }
    }

    private static HubReport.Line line(JsonNode l) {
        return new HubReport.Line(l.path("endToEndId").asString(), text(l, "uetr"), l.path("hubReference").asString(),
                HubStatus.valueOf(l.path("hubStatus").asString()), text(l, "reasonCode"), text(l, "isoReasonCode"),
                l.path("amount").path("currency").asString(), l.path("amount").path("amountMinor").asLong(), text(l, "serviceLevel"),
                l.path("submissionSeen").asBoolean(false), text(l, "settlementCycle"), instant(l, "statusAt"));
    }

    private static Map<StatusClass, HubReport.ClassTotal> totals(JsonNode controlTotals) {
        Map<StatusClass, HubReport.ClassTotal> out = new EnumMap<>(StatusClass.class);
        for (JsonNode c : controlTotals.path("byStatusClass")) {
            Map<String, Long> sums = new TreeMap<>();
            for (JsonNode m : c.path("amounts")) {
                sums.merge(m.path("currency").asString(), m.path("amountMinor").asLong(), Long::sum);
            }
            out.put(StatusClass.valueOf(c.path("statusClass").asString()), new HubReport.ClassTotal(c.path("orderCount").asLong(), sums));
        }
        return out;
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asString() : null;
    }

    private static Instant instant(JsonNode n, String field) {
        return n.hasNonNull(field) ? Instant.parse(n.get(field).asString()) : null;
    }
}
