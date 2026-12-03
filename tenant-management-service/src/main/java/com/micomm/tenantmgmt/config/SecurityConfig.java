package com.micomm.tenantmgmt.config;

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

import com.micomm.common.security.JwtAuthFilter;
import com.micomm.common.security.JwtTokenProvider;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtTokenProvider jwtTokenProvider;
    private final List<String> allowedOrigins;

    /** @param allowedOrigins micomm.cors.allowed-origins: the portal's origin(s), comma-separated */
    public SecurityConfig(JwtTokenProvider jwtTokenProvider,
            @Value("${micomm.cors.allowed-origins}") List<String> allowedOrigins) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.allowedOrigins = allowedOrigins.stream().map(String::trim).filter(o -> !o.isEmpty()).toList();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/auth/login").permitAll()
                // Applications authenticate here with a signed assertion, not a token.
                .requestMatchers("/oauth/token").permitAll()
                // Embedded screens: the application's token / the single-use code are checked
                // by EmbedService (this filter ignores applications' tokens).
                .requestMatchers(HttpMethod.POST, "/oauth/embed-codes", "/embed/session").permitAll()
                .requestMatchers("/internal/**").permitAll()
                .requestMatchers("/clubs/**").authenticated()
                .anyRequest().authenticated()
            )
            // Users' tokens only: applications' OAuth tokens must not manage clubs, keys or apps.
            .addFilterBefore(new JwtAuthFilter(jwtTokenProvider, false),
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