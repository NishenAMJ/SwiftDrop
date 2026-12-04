package com.swiftdrop.identity.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.swiftdrop.identity.user.RoleName;
import com.swiftdrop.identity.user.UserResponse;

/**
 * The {@code TokenResponse} schema from the OpenAPI contract. {@code activeRole} is the one role
 * the access token carries (role-limited sessions); absent while a new dispatcher must change the
 * initial password.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TokenResponse(String accessToken, String tokenType, long expiresIn, UserResponse user,
        RoleName activeRole) {
}
