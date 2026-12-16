package com.horus.bap.commons.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** #385: the relay publishes in the order column the service names; unset keeps created_at. */
class EventsPropertiesTest {

    @Test
    void theRelayOrdersByCreatedAtUnlessTheServiceNamesAColumn() {
        assertThat(new EventsProperties("t", "s", "pay_outbox", null, null, null).orderColumn()).isEqualTo("created_at");
        assertThat(new EventsProperties("t", "s", "pay_outbox", null, null, "seq").orderColumn()).isEqualTo("seq");
    }

    @Test
    void aColumnNameThatIsNotPlainIsRefusedBecauseItGoesIntoSql() {
        assertThatThrownBy(() -> new EventsProperties("t", "s", "pay_outbox", null, null, "seq; DROP TABLE pay_outbox"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
