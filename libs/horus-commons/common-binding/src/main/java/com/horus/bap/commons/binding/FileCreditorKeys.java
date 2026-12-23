package com.horus.bap.commons.binding;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Reads the keys from a file the secret store mounts (a Kubernetes Secret volume or similar), in Java properties form:
 * <pre>
 * active.bank-a=k2
 * key.bank-a.k1=&lt;base64, at least 32 bytes&gt;
 * key.bank-a.k2=&lt;base64, at least 32 bytes&gt;
 * </pre>
 * The file is read again when its modification time changes, so a rotation needs no restart. A retired key stays in the file for
 * at least the longest {@code PENDING_AUTH} life plus the step-up token life. A file that is missing or unreadable holds no keys;
 * the last good copy is kept when a changed file cannot be parsed, so a half-written mount does not stop payments.
 */
public final class FileCreditorKeys implements CreditorKeys {

    private static final Pattern TENANT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final Path file;
    private volatile Loaded loaded = new Loaded(null, Map.of(), Map.of());

    public FileCreditorKeys(Path file) {
        this.file = file;
    }

    @Override
    public Optional<Key> active(String tenantId) {
        Loaded l = current();
        String kid = l.active.get(tenantId);
        return kid == null ? Optional.empty() : Optional.ofNullable(l.keys.get(tenantId + "." + kid));
    }

    @Override
    public Optional<Key> find(String tenantId, String kid) {
        return kid == null ? Optional.empty() : Optional.ofNullable(current().keys.get(tenantId + "." + kid));
    }

    private Loaded current() {
        try {
            FileTime modified = Files.getLastModifiedTime(file);
            Loaded l = loaded;
            if (modified.equals(l.modified)) {
                return l;
            }
            synchronized (this) {
                if (!modified.equals(loaded.modified)) {
                    loaded = parse(modified);
                }
                return loaded;
            }
        } catch (IOException | RuntimeException e) {
            return loaded;
        }
    }

    private Loaded parse(FileTime modified) throws IOException {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        }
        Map<String, String> active = new HashMap<>();
        Map<String, Key> keys = new HashMap<>();
        for (String name : props.stringPropertyNames()) {
            String value = props.getProperty(name).trim();
            if (name.startsWith("active.")) {
                String tenant = name.substring("active.".length());
                if (TENANT.matcher(tenant).matches()) {
                    active.put(tenant, value);
                }
            } else if (name.startsWith("key.")) {
                String rest = name.substring("key.".length());
                int dot = rest.lastIndexOf('.');
                if (dot > 0 && TENANT.matcher(rest.substring(0, dot)).matches()) {
                    keys.put(rest, new Key(rest.substring(dot + 1), Base64.getDecoder().decode(value)));
                }
            }
        }
        return new Loaded(modified, Map.copyOf(active), Map.copyOf(keys));
    }

    private record Loaded(FileTime modified, Map<String, String> active, Map<String, Key> keys) {
    }
}
