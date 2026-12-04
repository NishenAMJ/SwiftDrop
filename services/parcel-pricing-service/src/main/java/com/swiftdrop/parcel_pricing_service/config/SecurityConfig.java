package com.swiftdrop.parcel_pricing_service.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .cors(Customizer.withDefaults())
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/error").permitAll()
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                // Pricing calculation is accessible to calculate delivery fee estimates
                .requestMatchers(HttpMethod.POST, "/api/pricing/calculate").permitAll()
                // Pricing rules management endpoints restricted to administrators / dispatchers
                .requestMatchers("/api/pricing/rules", "/api/pricing/rules/**").hasAnyRole("DISPATCHER", "ADMIN")
                // Delivery Zones
                .requestMatchers(HttpMethod.GET, "/api/zones", "/api/zones/**").permitAll()
                .requestMatchers("/api/zones", "/api/zones/**").hasAnyRole("DISPATCHER", "ADMIN")
                // Customer bookings, payment context (called by Payment with the customer's token),
                // cancellation and profile: always a signed-in user; ownership is checked per booking.
                .requestMatchers("/api/v1/bookings/**").authenticated()
                .requestMatchers("/api/v1/customer/**").authenticated()
                // Service-to-service (Payment & Settlement): no user login, the controller checks a shared key
                // and does not exist at all when no key is configured.
                .requestMatchers(HttpMethod.GET, "/api/v1/internal/parcels/*/cod-verification").permitAll()
                // Parcel lookup for Delivery Operations when a dispatcher assigns a courier.
                .requestMatchers("/api/v1/dispatch/**").hasAnyRole("DISPATCHER", "ADMIN")
                // Merchant dashboard orders: a MERCHANT token from Identity (merchant_id claim).
                .requestMatchers("/api/merchant/orders", "/api/merchant/orders/**").hasRole("MERCHANT")
                // External merchant API: a MERCHANT bearer token, or X-API-Key verified with Identity
                // inside the controller. A request with neither is answered 401 by the controller.
                .requestMatchers(HttpMethod.POST, "/api/integrations/merchant/orders").permitAll()
                .anyRequest().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
            );

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authoritiesConverter = new JwtGrantedAuthoritiesConverter();
        authoritiesConverter.setAuthoritiesClaimName("roles");
        authoritiesConverter.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authoritiesConverter);
        return converter;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of("http://localhost:4200", "http://127.0.0.1:4200", "https://swiftdrop-vertex.duckdns.org"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
