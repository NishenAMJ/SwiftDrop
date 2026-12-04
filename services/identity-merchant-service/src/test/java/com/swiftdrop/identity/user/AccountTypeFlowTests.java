package com.swiftdrop.identity.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.swiftdrop.identity.ApiTestSupport;

/**
 * Choosing an account type at signup: the user object tells the frontend which applications
 * exist and in what status, so it can send each person to the right page. Choosing a type never
 * grants a role; only a dispatcher's approval does.
 */
@SuppressWarnings("unchecked")
class AccountTypeFlowTests extends ApiTestSupport {

    private static final String MERCHANT_APPLICATION = """
        {"businessName": "Perera Electronics", "businessType": "INDIVIDUAL", "contactPhone": "+94771234567",
         "businessAddress": {"line1": "12 Galle Road", "city": "Colombo"}}
        """;

    private static final String COURIER_APPLICATION = """
        {"nationalIdNumber": "199012345678", "vehicleType": "BICYCLE"}
        """;

    @Test
    void passwordSignupHasChosenAndHasNoApplications() throws Exception {
        register(uniqueEmail(), PASSWORD)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.user.accountTypeChosen").value(true))
            .andExpect(jsonPath("$.user.merchantApplicationStatus").doesNotExist())
            .andExpect(jsonPath("$.user.courierApplicationStatus").doesNotExist());
    }

    @Test
    void createdDispatchersHaveChosen() throws Exception {
        User dispatcher = userService.createDispatcher(uniqueEmail(), "Dispatcher", null, INITIAL_PASSWORD);
        assertThat(UserResponse.from(userService.get(dispatcher.getId())).accountTypeChosen()).isTrue();
    }

    @Test
    void pendingCourierIsReportedButGetsNoCourierRole() throws Exception {
        Session applicant = registerAndLogin();
        postWithToken("/api/v1/couriers", applicant.accessToken(), COURIER_APPLICATION)
            .andExpect(status().isCreated());

        Session after = session(refresh(applicant.refreshToken()).andReturn());
        assertThat((List<String>) claims(after.accessToken()).read("$.roles")).containsExactly("CUSTOMER");
        getWithToken("/api/v1/users/me", after.accessToken())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.courierApplicationStatus").value("PENDING"))
            .andExpect(jsonPath("$.merchantApplicationStatus").doesNotExist())
            .andExpect(jsonPath("$.roles.length()").value(1));
    }

    @Test
    void courierStatusFollowsTheDispatchersDecisions() throws Exception {
        Session applicant = registerAndLogin();
        String dispatcher = activeDispatcherToken();
        postWithToken("/api/v1/couriers", applicant.accessToken(), COURIER_APPLICATION)
            .andExpect(status().isCreated());

        postWithToken("/api/v1/couriers/" + applicant.userId() + "/reject", dispatcher,
                "{\"reason\": \"National ID could not be verified\"}")
            .andExpect(status().isOk());
        getWithToken("/api/v1/users/me", applicant.accessToken())
            .andExpect(jsonPath("$.courierApplicationStatus").value("REJECTED"))
            .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
            .andExpect(jsonPath("$.roles.length()").value(1));

        postWithToken("/api/v1/couriers", applicant.accessToken(), COURIER_APPLICATION)
            .andExpect(status().isCreated());
        postWithToken("/api/v1/couriers/" + applicant.userId() + "/approve", dispatcher, null)
            .andExpect(status().isOk());

        // An approved courier logging in again gets the role and the status in one response.
        Session courier = session(refresh(applicant.refreshToken())
            .andExpect(jsonPath("$.user.courierApplicationStatus").value("APPROVED"))
            .andReturn());
        assertThat((List<String>) claims(courier.accessToken()).read("$.roles")).contains("COURIER");
    }

    @Test
    void pendingMerchantCannotUseMerchantFeaturesUntilApproved() throws Exception {
        Session applicant = registerAndLogin();
        String dispatcher = activeDispatcherToken();
        String merchantId = JsonPath.read(postWithToken("/api/v1/merchants", applicant.accessToken(),
                MERCHANT_APPLICATION).andExpect(status().isCreated()).andReturn()
            .getResponse().getContentAsString(), "$.id");

        Session pending = session(refresh(applicant.refreshToken())
            .andExpect(jsonPath("$.user.merchantApplicationStatus").value("PENDING"))
            .andReturn());
        getWithToken("/api/v1/merchants/me/api-keys", pending.accessToken()).andExpect(status().isForbidden());
        assertThat((Map<String, Object>) claims(pending.accessToken()).json()).doesNotContainKey("merchant_id");

        postWithToken("/api/v1/merchants/" + merchantId + "/approve", dispatcher, null).andExpect(status().isOk());

        Session merchant = session(refresh(pending.refreshToken())
            .andExpect(jsonPath("$.user.merchantApplicationStatus").value("APPROVED"))
            .andReturn());
        getWithToken("/api/v1/merchants/me/api-keys", merchant.accessToken()).andExpect(status().isOk());
    }

    @Test
    void choosingCustomerIsIdempotent() throws Exception {
        Session customer = registerAndLogin();
        chooseAccountType(customer.accessToken(), "CUSTOMER")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accountTypeChosen").value(true))
            .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"));
        chooseAccountType(customer.accessToken(), "CUSTOMER").andExpect(status().isOk());
    }

    @Test
    void choosingAnAccountTypeNeverGrantsARole() throws Exception {
        Session customer = registerAndLogin();
        for (String type : List.of("DISPATCHER", "MERCHANT", "COURIER", "ADMIN")) {
            chooseAccountType(customer.accessToken(), type)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        Session after = session(refresh(customer.refreshToken()).andReturn());
        assertThat((List<String>) claims(after.accessToken()).read("$.roles")).containsExactly("CUSTOMER");
    }

    @Test
    void choosingAnAccountTypeNeedsALogin() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/account-type")
                .contentType(MediaType.APPLICATION_JSON).content("{\"accountType\": \"CUSTOMER\"}"))
            .andExpect(status().isUnauthorized());
    }

    private ResultActions chooseAccountType(String token, String type)
            throws Exception {
        return postWithToken("/api/v1/users/me/account-type", token, "{\"accountType\": \"%s\"}".formatted(type));
    }
}
