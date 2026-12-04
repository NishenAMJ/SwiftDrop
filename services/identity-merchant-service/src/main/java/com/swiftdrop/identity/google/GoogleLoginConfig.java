package com.swiftdrop.identity.google;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

import com.swiftdrop.identity.auth.AuthService;
import com.swiftdrop.identity.auth.RefreshCookies;
import com.swiftdrop.identity.config.IdentityProperties;

@Configuration
@ConditionalOnExpression("!'${swiftdrop.identity.google.client-id:}'.isBlank() and !'${swiftdrop.identity.google.client-secret:}'.isBlank()")
public class GoogleLoginConfig {

    static final String REGISTRATION_ID = "google";

    @Bean
    ClientRegistrationRepository clientRegistrationRepository(
            IdentityProperties properties,
            @Value("${swiftdrop.identity.google.redirect-uri}") String redirectUri) {

        return new InMemoryClientRegistrationRepository(
            CommonOAuth2Provider.GOOGLE.getBuilder(REGISTRATION_ID)
                .clientId(properties.google().clientId())
                .clientSecret(properties.google().clientSecret())
                .scope("openid", "email", "profile")
                .redirectUri(redirectUri)
                .build()
        );
    }

    @Bean
    @Order(1)
    SecurityFilterChain googleLoginChain(
            HttpSecurity http,
            GoogleLoginHandler handler,
            ClientRegistrationRepository registrations) throws Exception {

        http
            .securityMatcher("/oauth2/authorization/**", "/login/oauth2/code/**")
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
            .oauth2Login(login -> login
                .authorizationEndpoint(endpoint ->
                    endpoint.authorizationRequestResolver(accountChooser(registrations)))
                .successHandler(handler)
                .failureHandler(handler))
            .securityContext(context -> context.securityContextRepository(
                new RequestAttributeSecurityContextRepository()));

        return http.build();
    }

    private static OAuth2AuthorizationRequestResolver accountChooser(
            ClientRegistrationRepository registrations) {

        DefaultOAuth2AuthorizationRequestResolver resolver =
            new DefaultOAuth2AuthorizationRequestResolver(
                registrations,
                OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);

        resolver.setAuthorizationRequestCustomizer(request ->
            request.additionalParameters(params ->
                params.put("prompt", "select_account")));

        return resolver;
    }

    @Bean
    GoogleLoginHandler googleLoginHandler(
            AuthService authService,
            RefreshCookies cookies,
            IdentityProperties properties) {

        return new GoogleLoginHandler(
            authService, cookies, properties.frontendBaseUrl());
    }
}
