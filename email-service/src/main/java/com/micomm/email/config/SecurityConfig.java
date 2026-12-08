package com.micomm.email.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.micomm.common.security.JwtAuthFilter;
import com.micomm.common.security.JwtTokenProvider;
import com.micomm.email.client.TenantManagementClient;
import com.micomm.email.security.ApiKeyAuthFilter;
import com.micomm.email.security.ClientScopeFilter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtTokenProvider jwtTokenProvider;
    private final TenantManagementClient tenantManagementClient;
    private final ObjectMapper objectMapper;
    private final List<String> allowedOrigins;

    /** @param allowedOrigins micomm.cors.allowed-origins: the portal's origin(s), comma-separated */
    public SecurityConfig(JwtTokenProvider jwtTokenProvider, TenantManagementClient tenantManagementClient,
            ObjectMapper objectMapper, @Value("${micomm.cors.allowed-origins}") List<String> allowedOrigins) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.tenantManagementClient = tenantManagementClient;
        this.objectMapper = objectMapper;
        this.allowedOrigins = allowedOrigins.stream().map(String::trim).filter(o -> !o.isEmpty()).toList();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Provider webhooks: no MiComm login; each post is checked by its signature.
                .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/**").permitAll()
                .requestMatchers("/api/v1/emails/**").authenticated()
                .anyRequest().authenticated()
            )
            // Users' tokens and applications' OAuth tokens; ClientScopeFilter limits the latter.
            .addFilterBefore(new JwtAuthFilter(jwtTokenProvider, true),
                    UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(new ClientScopeFilter(objectMapper), UsernamePasswordAuthenticationFilter.class)
            // Runs after the JWT filter, so an X-Api-Key header decides who the caller is.
            .addFilterBefore(new ApiKeyAuthFilter(tenantManagementClient, objectMapper),
                    UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}