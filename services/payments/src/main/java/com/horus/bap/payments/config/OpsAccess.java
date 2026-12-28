package com.horus.bap.payments.config;

import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Who may do what on payments operations (D-124, D-128). A person passes only as an operator session ({@link OperatorSession}: a person,
 * from the operator client, no customer) and then by role. The scope in the token is checked beside the role by the controller; this class
 * answers the role. The service checks the role again (defence in depth).
 */
public class OpsAccess {

    private final OperatorSession session;
    private final OpsProperties props;

    public OpsAccess(OperatorSession session, OpsProperties props) {
        this.session = session;
        this.props = props;
    }

    /** Any of the three roles: search, trace and the match. */
    public boolean reader(Authentication a) {
        return !rolesOf(a).isEmpty();
    }

    public boolean maker(Authentication a) {
        return rolesOf(a).contains(OpsRole.MAKER);
    }

    public boolean checker(Authentication a) {
        return rolesOf(a).contains(OpsRole.CHECKER);
    }

    /** A maker or a checker: reads the cases (D-158); the holder gives up a lease, or a checker clears one that ran out. */
    public boolean makerOrChecker(Authentication a) {
        Set<OpsRole> r = rolesOf(a);
        return r.contains(OpsRole.MAKER) || r.contains(OpsRole.CHECKER);
    }

    /** A signed-in operator, whatever the role: the gate of a command whose service checks the role itself and records a refusal. */
    public boolean signedIn(Authentication a) {
        return a != null && session.allows(a);
    }

    /** The signed-in operator with the roles held, possibly none. Only for a call that passed {@link #signedIn}. */
    public OpsActor operator(Authentication a) {
        if (!signedIn(a)) {
            throw new IllegalStateException("not an operator session");
        }
        return person(a, rolesOf(a));
    }

    /** The signed-in person; null when the call is not an operator session or the person has none of the roles. */
    public OpsActor actor(Authentication a) {
        Set<OpsRole> roles = rolesOf(a);
        if (roles.isEmpty()) {
            return null;
        }
        return person(a, roles);
    }

    private static OpsActor person(Authentication a, Set<OpsRole> roles) {
        Jwt jwt = ((JwtAuthenticationToken) a).getToken();
        return new OpsActor(jwt.getSubject(), jwt.getClaimAsString("preferred_username"), roles);
    }

    private Set<OpsRole> rolesOf(Authentication a) {
        if (a == null || !session.allows(a)) {
            return Set.of();
        }
        Object realm = ((JwtAuthenticationToken) a).getToken().getClaim("realm_access");
        Set<OpsRole> out = EnumSet.noneOf(OpsRole.class);
        if (realm instanceof Map<?, ?> m && m.get("roles") instanceof Collection<?> roles) {
            if (roles.contains(props.roles().maker())) {
                out.add(OpsRole.MAKER);
            }
            if (roles.contains(props.roles().checker())) {
                out.add(OpsRole.CHECKER);
            }
            if (roles.contains(props.roles().viewer())) {
                out.add(OpsRole.VIEWER);
            }
        }
        return out;
    }
}
