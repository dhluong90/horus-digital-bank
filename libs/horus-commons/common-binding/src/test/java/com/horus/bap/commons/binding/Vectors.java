package com.horus.bap.commons.binding;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/** Reads the golden vectors: flat property names become the nested creditor map. */
final class Vectors {

    record Vector(String name, String tenantId, String paymentId, String type, String kid, Map<String, Object> creditor, String expected) {
    }

    private final Properties props = new Properties();

    Vectors() {
        try (InputStream in = Vectors.class.getResourceAsStream("/binding/creditor-golden-vectors.properties")) {
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    Vector get(String name) {
        String source = props.getProperty(name + ".sameAs", name);
        Map<String, Object> creditor = new LinkedHashMap<>();
        String prefix = source + ".creditor.";
        for (String k : props.stringPropertyNames()) {
            if (k.startsWith(prefix)) {
                put(creditor, k.substring(prefix.length()).split("\\."), props.getProperty(k));
            }
        }
        return new Vector(name, props.getProperty(name + ".tenantId"), props.getProperty(name + ".paymentId"), props.getProperty(source + ".type"),
                props.getProperty(source + ".kid"), creditor, props.getProperty(name + ".expected"));
    }

    @SuppressWarnings("unchecked")
    private static void put(Map<String, Object> m, String[] path, String value) {
        for (int i = 0; i < path.length - 1; i++) {
            m = (Map<String, Object>) m.computeIfAbsent(path[i], x -> new LinkedHashMap<String, Object>());
        }
        String leaf = path[path.length - 1];
        m.put(leaf, leaf.equals("amountMinor") ? (Object) Long.valueOf(value) : value);
    }
}
