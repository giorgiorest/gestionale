package it.gestionale.api.identita;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Accesso di servizio al provider di identità per gestire gli utenti delle aziende (ADR 0010, 0025, 0027).
 *
 * @param baseUrl       indirizzo interno di Keycloak (es. http://keycloak:8080/sso)
 * @param realm         realm degli utenti delle aziende
 * @param clientId      client riservato con service account (manage-users)
 * @param clientSecret  segreto del client: solo da variabile d'ambiente
 * @param rolesClientId client che contiene i ruoli personalizzati delle aziende (ADR 0025)
 */
@ConfigurationProperties("gestionale.platform.keycloak")
public record IdentitaProperties(String baseUrl,
                                 @DefaultValue("gestionale") String realm,
                                 @DefaultValue("gestionale-platform-admin") String clientId,
                                 String clientSecret,
                                 @DefaultValue("gestionale-ruoli") String rolesClientId) {
}
