package com.horus.bap.paymenthubacl;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedHubProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** Every simulator switch is off unless a test or the demo turns it on; no bank profile does (review note on #354). */
class SimulatorDefaultsTest {

    @Test
    void theControlApiAndTheCoreLinkAreOffWhenNothingIsSet() {
        assertThat(new SimulatedHubProperties(false, null, null, null, null, null, null, null, null, null, null, null, null, null).controlEnabled()).isFalse();
        assertThat(new SimulatedHubProperties(false, null, null, null, null, null, null, null, null, null, null, null, null, null).coreLink().enabled()).isFalse();
    }

    @Test
    void theShippedApplicationYamlKeepsTheControlApiAndTheCoreLinkOff() throws Exception {
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        MutablePropertySources sources = new MutablePropertySources();
        yaml.forEach(sources::addLast);
        // No environment variables: placeholders fall back to the defaults written in the file.
        Binder binder = new Binder(ConfigurationPropertySources.from(sources),
                new org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver(sources));
        assertThat(binder.bind("acl.payment-hub.simulated.control-enabled", Boolean.class).get()).isFalse();
        assertThat(binder.bind("acl.payment-hub.simulated.core-link.enabled", Boolean.class).get()).isFalse();
    }
}
