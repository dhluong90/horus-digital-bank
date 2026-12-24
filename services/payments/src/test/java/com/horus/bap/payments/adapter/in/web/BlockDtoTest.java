package com.horus.bap.payments.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.adapter.in.web.Dtos.BlockDto;
import com.horus.bap.payments.application.service.SwitchTypes;
import com.horus.bap.payments.domain.model.PaymentBlock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The payment type of an operator block as an API answer names it (#650). */
class BlockDtoTest {

    private static final Set<String> TYPES = Set.of("SG_FAST", "SG_FAST_ACCOUNT", "SG_P2P");
    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");

    private static BlockDto answer(String paymentType, Map<String, String> aliases) {
        SwitchTypes types = new SwitchTypes(TYPES, aliases, Set.of());
        PaymentBlock block = PaymentBlock.create("bank-a", "blk_1", "C-1001", paymentType, "Scam alert", "op-maker", NOW, NOW.plusSeconds(600));
        return BlockDto.of(types.named(block), types::names);
    }

    @Test
    void theListedNameComesFromTheConfiguredNamesOfTheBank() {
        BlockDto packaged = answer("SG_FAST_ACCOUNT", Map.of("SG_FAST", "SG_FAST_ACCOUNT"));
        assertThat(packaged.paymentType()).isEqualTo("SG_FAST");
        assertThat(packaged.orderPaymentType()).isEqualTo("SG_FAST_ACCOUNT");
    }

    @Test
    void aBankThatTakesTheNameAwayHasNoListedNameForPayAnyone() {
        Map<String, String> own = Map.of("SG_FAST", "SG_FAST");
        BlockDto payAnyone = answer("SG_FAST_ACCOUNT", own);
        assertThat(payAnyone.paymentType()).isNull();
        assertThat(payAnyone.orderPaymentType()).isEqualTo("SG_FAST_ACCOUNT");

        BlockDto fast = answer("SG_FAST", own);
        assertThat(fast.paymentType()).isEqualTo("SG_FAST");
        assertThat(fast.orderPaymentType()).isEqualTo("SG_FAST");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theListedNamesAreTheOnesOfTheContract() throws IOException {
        Map<String, Object> spec = new Yaml().load(Files.readString(Path.of("api/openapi.yaml")));
        var schemas = (Map<String, Map<String, Object>>) ((Map<String, Object>) spec.get("components")).get("schemas");
        assertThat(BlockDto.LISTED).containsExactlyInAnyOrderElementsOf((List<String>) schemas.get("PaymentType").get("enum"));
    }
}
