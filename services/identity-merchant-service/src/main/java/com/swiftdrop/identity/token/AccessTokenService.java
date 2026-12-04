package com.swiftdrop.identity.token;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.swiftdrop.identity.config.IdentityProperties;
import com.swiftdrop.identity.user.RoleName;
import com.swiftdrop.identity.user.User;

/**
 * Issues access tokens with the claims from docs/architecture/authentication.md.
 */
@Service
public class AccessTokenService {

    public static final String ROLES_CLAIM = "roles";
    public static final String AUTH_CLAIM = "auth";
    public static final String MERCHANT_ID_CLAIM = "merchant_id";
    public static final String API_KEY_AUTH = "api_key";

    private final JwtEncoder encoder;
    private final JwtKeys keys;
    private final IdentityProperties.Jwt settings;
    private final Clock clock;

    public AccessTokenService(JwtEncoder encoder, JwtKeys keys, IdentityProperties properties, Clock clock) {
        this.encoder = encoder;
        this.keys = keys;
        this.settings = properties.jwt();
        this.clock = clock;
    }

    /** Order in which a role is picked when the login hasn't chosen one: most specialised first. */
    static final List<RoleName> DEFAULT_ROLE_ORDER =
            List.of(RoleName.DISPATCHER, RoleName.MERCHANT, RoleName.COURIER, RoleName.CUSTOMER);

    /**
     * Token for a person (password or Google login). It is role-limited: it carries only the role
     * the login acts as, so a courier session can't call merchant APIs even if the same person is
     * also a merchant.
     *
     * @param authMethod {@code password} or {@code google}
     * @param requestedRole the role this login chose, or {@code null}; ignored if the user no longer
     *     holds it (for example after a suspension), in which case the default applies
     */
    public IssuedAccessToken issue(User user, String authMethod, RoleName requestedRole) {
        // A dispatcher who still has the initial password gets no roles: they can only read their
        // own account and change the password until they do.
        RoleName activeRole = user.isMustChangePassword() ? null : activeRole(user, requestedRole);
        List<String> roles = activeRole == null ? List.of() : List.of(activeRole.name());
        UUID merchantId = activeRole == RoleName.MERCHANT ? user.getMerchantId() : null;
        IssuedAccessToken token = issue(user.getId(), roles, authMethod, merchantId);
        return new IssuedAccessToken(token.value(), token.expiresInSeconds(), activeRole);
    }

    /** The requested role if the user holds it, otherwise their most specialised role. */
    static RoleName activeRole(User user, RoleName requested) {
        if (requested != null && user.hasRole(requested)) {
            return requested;
        }
        return DEFAULT_ROLE_ORDER.stream().filter(user::hasRole).findFirst().orElse(null);
    }

    /** Token for a merchant system that authenticated with an API key. */
    public IssuedAccessToken issueForApiKey(UUID ownerUserId, UUID merchantId) {
        return issue(ownerUserId, List.of(RoleName.MERCHANT.name()), API_KEY_AUTH, merchantId);
    }

    private IssuedAccessToken issue(UUID subject, List<String> roles, String authMethod, UUID merchantId) {
        Instant now = clock.instant();
        Duration ttl = settings.accessTokenTtl();

        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
            .issuer(settings.issuer())
            .audience(List.of(settings.audience()))
            .subject(subject.toString())
            .issuedAt(now)
            .expiresAt(now.plus(ttl))
            .id(UUID.randomUUID().toString())
            .claim(ROLES_CLAIM, roles)
            .claim(AUTH_CLAIM, authMethod);
        if (merchantId != null) {
            claims.claim(MERCHANT_ID_CLAIM, merchantId.toString());
        }
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keys.keyId()).type("JWT").build();

        String token = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new IssuedAccessToken(token, ttl.toSeconds(), null);
    }

    /** {@code activeRole} is the one role a person token carries (null for API keys and no-role tokens). */
    public record IssuedAccessToken(String value, long expiresInSeconds, RoleName activeRole) {
    }
}
