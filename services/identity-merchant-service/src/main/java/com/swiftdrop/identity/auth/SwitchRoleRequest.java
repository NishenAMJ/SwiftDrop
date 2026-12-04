package com.swiftdrop.identity.auth;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import com.swiftdrop.identity.user.RoleName;

/** Body of {@code POST /api/v1/auth/switch-role}. The server checks the user holds the role. */
public record SwitchRoleRequest(
        @NotNull
        @Pattern(regexp = "CUSTOMER|MERCHANT|COURIER|DISPATCHER",
                message = "must be CUSTOMER, MERCHANT, COURIER or DISPATCHER")
        String role) {

    RoleName roleName() {
        return RoleName.valueOf(role);
    }
}
