package com.swiftdrop.identity.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Body of {@code POST /api/v1/users/me/account-type}. Only {@code CUSTOMER} is accepted here:
 * merchants and couriers choose by submitting their application, and privileged roles can never
 * be chosen. This records a choice only; it grants no role.
 */
public record ChooseAccountTypeRequest(
        @NotNull
        @Pattern(regexp = "CUSTOMER",
                message = "must be CUSTOMER; merchants and couriers choose by submitting their application")
        String accountType) {
}
