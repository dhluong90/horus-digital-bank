package com.horus.bap.coreacl.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code acl.core} of the bank profile (D-079): which service and which backend speak to the bank's core.
 *
 * @param service the ACL service name, {@code core-acl}
 * @param backend the backend: {@code simulated} (MVP); later one per core family, for example {@code t24}
 */
@Validated
@ConfigurationProperties("acl.core")
public record CoreAclProperties(@NotBlank String service, @NotBlank String backend) {
}
