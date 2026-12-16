package com.example.instagramreelai.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final CorsConfigurationSource corsConfigurationSource;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .csrf(csrf -> csrf.disable())
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) ->
                    response.sendError(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized")
                )
            )
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/health").permitAll()
                .requestMatchers("/api/auth/login", "/api/auth/logout", "/api/auth/me", "/api/auth/register", "/api/auth/demo-login").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/webhooks/instagram").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/webhooks/instagram").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/instagram/oauth/callback").permitAll()
                .requestMatchers("/api/instagram/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/public/submissions/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/submissions/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/thumbnails/**").permitAll()
                .requestMatchers("/api/public/portal-auth/**").permitAll()
                .requestMatchers("/api/portal/**").hasRole("IG_USER")
                .requestMatchers("/api/workers/tasks/**").hasAnyRole("ADMIN", "USER")
                .requestMatchers("/api/workers/**").hasRole("ADMIN")
                .requestMatchers("/api/manual-actions/**").hasAnyRole("ADMIN", "USER")
                .requestMatchers("/api/dashboard/**").hasAnyRole("ADMIN", "USER")
                .requestMatchers(HttpMethod.DELETE, "/api/reels/**").hasAnyRole("ADMIN", "USER")
                .anyRequest().hasAnyRole("ADMIN", "USER")
            )
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
