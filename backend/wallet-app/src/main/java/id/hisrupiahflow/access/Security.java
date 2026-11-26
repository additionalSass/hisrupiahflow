package id.hisrupiahflow.access;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.client.web.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
public class Security {
  @Bean
  ClientRegistrationRepository registrations(
      @Value("${hrf.origin}") String origin,
      @Value("${hrf.identity}") String internal,
      @Value("${hrf.oidc-secret}") String secret) {
    String issuer = origin + "/id/realms/hisrupiah",
        back = internal + "/realms/hisrupiah/protocol/openid-connect";
    var client =
        ClientRegistration.withRegistrationId("keycloak")
            .clientId("hisrupiah-wallet")
            .clientSecret(secret)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .scope("openid", "profile", "email")
            .redirectUri(origin + "/login/oauth2/code/keycloak")
            .issuerUri(issuer)
            .authorizationUri(issuer + "/protocol/openid-connect/auth")
            .tokenUri(back + "/token")
            .jwkSetUri(back + "/certs")
            .userInfoUri(back + "/userinfo")
            .userNameAttributeName("sub")
            .providerConfigurationMetadata(
                Map.of("end_session_endpoint", issuer + "/protocol/openid-connect/logout"))
            .build();
    return new InMemoryClientRegistrationRepository(client);
  }

  @Bean
  SecurityFilterChain app(
      HttpSecurity http,
      ClientRegistrationRepository clients,
      @Value("${hrf.origin}") String origin)
      throws Exception {
    var resolver = new DefaultOAuth2AuthorizationRequestResolver(clients, "/oauth2/authorization");
    resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
    var end = new OidcClientInitiatedLogoutSuccessHandler(clients);
    end.setPostLogoutRedirectUri(origin + "/");
    http.authorizeHttpRequests(
            a ->
                a.requestMatchers("/actuator/health", "/error", "/oauth2/**", "/login/**")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .csrf(c -> c.csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
        .oauth2Login(
            c ->
                c.authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
                    .defaultSuccessUrl(origin + "/", true))
        .exceptionHandling(
            e ->
                e.defaultAuthenticationEntryPointFor(
                    (req, res, ex) -> res.sendError(401),
                    req -> req.getRequestURI().startsWith("/api/")))
        .logout(l -> l.logoutUrl("/api/v1/session/logout").logoutSuccessHandler(end));
    return http.build();
  }
}
