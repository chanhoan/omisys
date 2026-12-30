package com.omisys.product.infrastructure.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.security.InternalSecretFilter;
import com.omisys.product.infrastructure.filter.SecurityContextFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.RequestCacheConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@EnableMethodSecurity
@EnableWebSecurity
@RequiredArgsConstructor
@Configuration
public class SecurityConfig {
    @Bean
    public SecurityFilterChain httpSecurity(
            HttpSecurity http,
            ObjectMapper objectMapper,
            @Value("${internal.secret:}") String internalSecret)
            throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement((s) -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .rememberMe(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(RequestCacheConfigurer::disable)
                .authorizeHttpRequests(
                        authorize ->
                                authorize
                                        .requestMatchers("/actuator/health", "/actuator/prometheus")
                                        .permitAll()
                                        .requestMatchers("/internal/**")
                                        .permitAll()
                                        .requestMatchers("/api/products/search/**")
                                        .permitAll()
                                        .requestMatchers("/api/products/detail/**")
                                        .permitAll()
                                        .requestMatchers("/api/categories/search/**")
                                        .permitAll()
                                        .requestMatchers("/api/preorders/search/**")
                                        .permitAll()
                                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .addFilterBefore(
                        new InternalSecretFilter(internalSecret),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(
                        new SecurityContextFilter(objectMapper), UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
