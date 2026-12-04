package com.swiftdrop.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.swiftdrop.identity.ApiTestSupport;

/**
 * Role-limited sessions: an access token carries only the role the person is acting as. Someone
 * holding several roles logs in once, then chooses (or switches) which one to use.
 */
@SuppressWarnings("unchecked")
class ActiveRoleTests extends ApiTestSupport {

    private static final String COURIER_APPLICATION = """
        {"nationalIdNumber": "199012345678", "vehicleType": "BICYCLE"}
        """;

    private static final String MERCHANT_APPLICATION = """
        {"businessName": "Perera Electronics", "businessType": "INDIVIDUAL", "contactPhone": "+94771234567",
         "businessAddress": {"line1": "12 Galle Road", "city": "Colombo"}}
        """;

    @Test
    void aSingleRoleUserActsAsThatRole() throws Exception {
        Session customer = session(register(uniqueEmail(), PASSWORD)
            .andExpect(jsonPath("$.activeRole").value("CUSTOMER"))
            .andReturn());
        assertThat(roles(customer)).containsExactly("CUSTOMER");
    }

    @Test
    void loginWithSeveralRolesStartsAsTheMostSpecialisedOneOnly() throws Exception {
        String email = approvedCourier();

        Session session = session(login(email, PASSWORD)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeRole").value("COURIER"))
            .andExpect(jsonPath("$.user.roles.length()").value(2))
            .andReturn());
        assertThat(roles(session)).containsExactly("COURIER");
    }

    @Test
    void switchingGivesATokenWithOnlyTheChosenRoleAndRefreshKeepsIt() throws Exception {
        Session courier = session(login(approvedCourier(), PASSWORD).andReturn());

        Session customer = session(switchRole(courier, "CUSTOMER")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeRole").value("CUSTOMER"))
            .andReturn());
        assertThat(roles(customer)).containsExactly("CUSTOMER");
        assertThat(customer.refreshToken()).isNotEqualTo(courier.refreshToken());

        Session refreshed = session(refresh(customer.refreshToken())
            .andExpect(jsonPath("$.activeRole").value("CUSTOMER"))
            .andReturn());
        assertThat(roles(refreshed)).containsExactly("CUSTOMER");

        Session back = session(switchRole(refreshed, "COURIER").andExpect(status().isOk()).andReturn());
        assertThat(roles(back)).containsExactly("COURIER");
    }

    @Test
    void aRoleTheUserDoesNotHoldCannotBeChosen() throws Exception {
        Session customer = registerAndLogin();
        for (String role : List.of("COURIER", "MERCHANT", "DISPATCHER")) {
            switchRole(customer, role)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_HELD"));
        }
        switchRole(customer, "ADMIN").andExpect(status().isBadRequest());

        // A refused switch leaves the session as it was.
        assertThat(roles(session(refresh(customer.refreshToken()).andReturn()))).containsExactly("CUSTOMER");
    }

    @Test
    void aPendingApplicantCannotActAsTheRoleTheyAppliedFor() throws Exception {
        Session applicant = registerAndLogin();
        postWithToken("/api/v1/couriers", applicant.accessToken(), COURIER_APPLICATION).andExpect(status().isCreated());

        switchRole(applicant, "COURIER").andExpect(status().isForbidden());
    }

    @Test
    void eachRoleLimitedTokenOnlyReachesThatRolesApis() throws Exception {
        Session merchant = session(login(approvedMerchant(), PASSWORD).andReturn());
        assertThat(roles(merchant)).containsExactly("MERCHANT");
        assertThat((Map<String, Object>) claims(merchant.accessToken()).json()).containsKey("merchant_id");
        getWithToken("/api/v1/merchants/me/api-keys", merchant.accessToken()).andExpect(status().isOk());
        // Applying is a customer action, so the merchant session can't do it.
        postWithToken("/api/v1/couriers", merchant.accessToken(), COURIER_APPLICATION).andExpect(status().isForbidden());

        Session customer = session(switchRole(merchant, "CUSTOMER").andReturn());
        assertThat((Map<String, Object>) claims(customer.accessToken()).json()).doesNotContainKey("merchant_id");
        getWithToken("/api/v1/merchants/me/api-keys", customer.accessToken()).andExpect(status().isForbidden());
    }

    @Test
    void losingTheActiveRoleFallsBackOnTheNextRefresh() throws Exception {
        Session courier = session(login(approvedCourier(), PASSWORD).andReturn());
        String dispatcher = activeDispatcherToken();

        postWithToken("/api/v1/couriers/" + courier.userId() + "/suspend", dispatcher,
                "{\"reason\": \"Repeated late deliveries\"}")
            .andExpect(status().isOk());

        Session after = session(refresh(courier.refreshToken())
            .andExpect(jsonPath("$.activeRole").value("CUSTOMER"))
            .andReturn());
        assertThat(roles(after)).containsExactly("CUSTOMER");
    }

    @Test
    void switchingNeedsTheSessionCookieAndAMatchingLogin() throws Exception {
        Session courier = session(login(approvedCourier(), PASSWORD).andReturn());
        Session someoneElse = registerAndLogin();

        // No bearer token.
        mockMvc.perform(post("/api/v1/auth/switch-role").cookie(new Cookie(REFRESH_COOKIE, courier.refreshToken()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\": \"CUSTOMER\"}"))
            .andExpect(status().isUnauthorized());
        // No refresh cookie.
        mockMvc.perform(post("/api/v1/auth/switch-role")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + courier.accessToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\": \"CUSTOMER\"}"))
            .andExpect(status().isUnauthorized());
        // Someone else's cookie with the courier's token.
        mockMvc.perform(post("/api/v1/auth/switch-role")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + courier.accessToken())
                .cookie(new Cookie(REFRESH_COOKIE, someoneElse.refreshToken()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\": \"CUSTOMER\"}"))
            .andExpect(status().isUnauthorized());
    }

    private ResultActions switchRole(Session session, String role) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/switch-role")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken())
            .cookie(new Cookie(REFRESH_COOKIE, session.refreshToken()))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"role\": \"%s\"}".formatted(role)));
    }

    private static List<String> roles(Session session) {
        return (List<String>) claims(session.accessToken()).read("$.roles");
    }

    /** Email of a new user holding CUSTOMER and COURIER. */
    private String approvedCourier() throws Exception {
        String email = uniqueEmail();
        Session applicant = session(register(email, PASSWORD).andReturn());
        postWithToken("/api/v1/couriers", applicant.accessToken(), COURIER_APPLICATION).andExpect(status().isCreated());
        postWithToken("/api/v1/couriers/" + applicant.userId() + "/approve", activeDispatcherToken(), null)
            .andExpect(status().isOk());
        return email;
    }

    /** Email of a new user holding CUSTOMER and MERCHANT. */
    private String approvedMerchant() throws Exception {
        String email = uniqueEmail();
        Session applicant = session(register(email, PASSWORD).andReturn());
        String merchantId = JsonPath.read(postWithToken("/api/v1/merchants", applicant.accessToken(),
                MERCHANT_APPLICATION).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(),
                "$.id");
        postWithToken("/api/v1/merchants/" + merchantId + "/approve", activeDispatcherToken(), null)
            .andExpect(status().isOk());
        return email;
    }
}
