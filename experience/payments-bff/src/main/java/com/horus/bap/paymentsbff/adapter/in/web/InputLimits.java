package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.ProblemException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Bounds what the app may send before any controller runs (#400): the Idempotency-Key header and the ids in the path. The path
 * patterns are the ones of {@code api/openapi.yaml}; {@code payeeId} has no pattern in the contract and is held to the prefix and
 * character set of the ids the customer service issues. A value outside them answers {@code 422 VALIDATION_FAILED} and reaches no downstream service.
 */
final class InputLimits implements HandlerInterceptor {

    static final String KEY_HEADER = "Idempotency-Key";
    static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    static final Map<String, Pattern> PATH_IDS = Map.of(
            "lookupId", Pattern.compile("pxl_[0-9A-Z]{26}"),
            "registrationId", Pattern.compile("ppr_[0-9A-Z]{26}"),
            "challengeId", Pattern.compile("sup_[0-9A-Z]{26}"),
            "paymentId", Pattern.compile("pmt_[0-9A-Z]{26}"),
            "payeeId", Pattern.compile("pye_[0-9A-Za-z_-]{1,64}"));

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String key = request.getHeader(KEY_HEADER);
        if (key != null && !KEY.matcher(key).matches()) {
            throw ProblemException.validation(KEY_HEADER, "must be 1 to 64 letters, digits, dot, colon, underscore or hyphen");
        }
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (vars instanceof Map<?, ?> map) {
            map.forEach((name, value) -> {
                Pattern pattern = PATH_IDS.get(String.valueOf(name));
                if (pattern != null && !pattern.matcher(String.valueOf(value)).matches()) {
                    throw ProblemException.validation(String.valueOf(name), "is not a valid id");
                }
            });
        }
        return true;
    }
}
