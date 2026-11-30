package it.gestionale.api.piattaforma.identita;

import static it.gestionale.api.piattaforma.identita.AmministrazioneIdentitaException.Kind.CONFLICT;
import static it.gestionale.api.piattaforma.identita.AmministrazioneIdentitaException.Kind.NOT_FOUND;
import static it.gestionale.api.piattaforma.identita.AmministrazioneIdentitaException.Kind.UNAVAILABLE;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import it.gestionale.api.accesso.Ruolo;
import it.gestionale.api.piattaforma.PiattaformaProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * {@link AmministrazioneIdentita} con le Admin REST API di Keycloak.
 *
 * <p>Usa il client riservato {@code gestionale-platform-admin} (service account con
 * {@code view-users}, {@code query-users} e {@code manage-users} SOLO sul realm delle aziende, scope
 * {@code kc-admin-api} richiesto da Keycloak 26.8.2+) e il flusso client credentials: nessuna
 * credenziale di amministratore di Keycloak nell'applicazione. Il segreto arriva dal {@code .env}.
 * L'appartenenza all'azienda è l'attributo utente {@code tenant_id}, lo stesso che finisce nel token.
 */
@Component
public class KeycloakAmministrazioneIdentita implements AmministrazioneIdentita {

    private static final String TENANT_ATTRIBUTE = "tenant_id";
    private static final int MAX_USERS = 1000;
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {
    };
    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {
    };

    private final PiattaformaProperties.Keycloak config;
    private final RestClient http;
    private final Clock clock;

    private String accessToken;
    private Instant tokenExpiresAt = Instant.EPOCH;

    public KeycloakAmministrazioneIdentita(PiattaformaProperties properties, RestClient.Builder builder, Clock clock) {
        this.config = properties.keycloak();
        this.http = builder.build();
        this.clock = clock;
    }

    @Override
    public List<UtenteTenant> listUsers(UUID tenantId) {
        List<Map<String, Object>> users = call(() -> http.get()
                .uri(admin("/users?briefRepresentation=false&max=" + MAX_USERS + "&q=" + TENANT_ATTRIBUTE + ":" + tenantId))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().body(LIST));
        List<UtenteTenant> result = new ArrayList<>();
        for (Map<String, Object> user : users) {
            if (belongsTo(user, tenantId)) {
                result.add(toTenantUser(user, appRoles((String) user.get("id"))));
            }
        }
        result.sort(Comparator.comparing(UtenteTenant::username));
        return result;
    }

    @Override
    public int countUsers(UUID tenantId) {
        Integer count = call(() -> http.get()
                .uri(admin("/users/count?q=" + TENANT_ATTRIBUTE + ":" + tenantId))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().body(Integer.class));
        return count == null ? 0 : count;
    }

    @Override
    public UtenteTenant createUser(UUID tenantId, NuovoUtenteTenant user, String temporaryPassword) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", user.username());
        body.put("email", user.email());
        body.put("firstName", user.firstName());
        body.put("lastName", user.lastName());
        body.put("enabled", true);
        body.put("emailVerified", false);
        body.put("attributes", Map.of(TENANT_ATTRIBUTE, List.of(tenantId.toString())));
        body.put("credentials", List.of(Map.of("type", "password", "value", temporaryPassword, "temporary", true)));

        URI location = call(() -> http.post().uri(admin("/users"))
                .headers(h -> h.setBearerAuth(token()))
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().toBodilessEntity().getHeaders().getLocation());
        if (location == null) {
            throw new AmministrazioneIdentitaException(UNAVAILABLE, "Il provider di identità non ha restituito l'utente creato");
        }
        String path = location.getPath();
        String userId = path.substring(path.lastIndexOf('/') + 1);
        try {
            setAppRoles(userId, user.roles());
        } catch (RuntimeException e) {
            // Niente utenti a metà: senza ruolo l'utente viene eliminato.
            call(() -> http.delete().uri(admin("/users/" + userId)).headers(h -> h.setBearerAuth(token()))
                    .retrieve().toBodilessEntity());
            throw e;
        }
        return toTenantUser(fetchUser(tenantId, userId), appRoles(userId));
    }

    @Override
    public UtenteTenant updateUser(UUID tenantId, String userId, Boolean enabled, List<String> roles) {
        Map<String, Object> user = fetchUser(tenantId, userId);
        if (enabled != null && !enabled.equals(user.get("enabled"))) {
            user.put("enabled", enabled);
            call(() -> http.put().uri(admin("/users/" + userId))
                    .headers(h -> h.setBearerAuth(token()))
                    .contentType(MediaType.APPLICATION_JSON).body(user)
                    .retrieve().toBodilessEntity());
            if (!enabled) {
                logout(userId);
            }
        }
        if (roles != null) {
            setAppRoles(userId, roles);
        }
        return toTenantUser(fetchUser(tenantId, userId), appRoles(userId));
    }

    @Override
    public void resetPassword(UUID tenantId, String userId, String temporaryPassword) {
        fetchUser(tenantId, userId);
        call(() -> http.put().uri(admin("/users/" + userId + "/reset-password"))
                .headers(h -> h.setBearerAuth(token()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("type", "password", "value", temporaryPassword, "temporary", true))
                .retrieve().toBodilessEntity());
        logout(userId);
    }

    // --- Dettagli -------------------------------------------------------------------------------

    /** L'utente, solo se appartiene all'azienda; altrimenti "non trovato" (senza rivelare altro). */
    private Map<String, Object> fetchUser(UUID tenantId, String userId) {
        if (userId == null || !userId.matches("[0-9a-fA-F-]{36}")) {
            throw new AmministrazioneIdentitaException(NOT_FOUND, "Utente non trovato");
        }
        Map<String, Object> user = call(() -> http.get().uri(admin("/users/" + userId))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().body(MAP));
        if (user == null || !belongsTo(user, tenantId)) {
            throw new AmministrazioneIdentitaException(NOT_FOUND, "Utente non trovato");
        }
        return new LinkedHashMap<>(user);
    }

    @SuppressWarnings("unchecked")
    private static boolean belongsTo(Map<String, Object> user, UUID tenantId) {
        Object attributes = user.get("attributes");
        if (!(attributes instanceof Map<?, ?> map)) {
            return false;
        }
        Object values = map.get(TENANT_ATTRIBUTE);
        return values instanceof List<?> list && list.size() == 1 && tenantId.toString().equals(list.get(0));
    }

    /** Ruoli applicativi dell'utente (quelli di {@link Ruolo}), in ordine alfabetico. */
    private List<String> appRoles(String userId) {
        List<Map<String, Object>> roles = call(() -> http.get().uri(admin("/users/" + userId + "/role-mappings/realm"))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().body(LIST));
        return roles == null ? List.of() : roles.stream()
                .map(r -> (String) r.get("name"))
                .filter(name -> Ruolo.fromCode(name).isPresent())
                .sorted().toList();
    }

    /** Lascia all'utente esattamente i ruoli applicativi indicati; i ruoli tecnici di Keycloak non si toccano. */
    private void setAppRoles(String userId, List<String> roles) {
        for (String role : roles) {
            if (Ruolo.fromCode(role).isEmpty()) {
                throw new IllegalArgumentException("Ruolo non valido: " + role);
            }
        }
        List<Map<String, Object>> mapped = call(() -> http.get().uri(admin("/users/" + userId + "/role-mappings/realm"))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().body(LIST));
        List<Map<String, Object>> current = mapped == null ? List.of() : mapped;
        List<Map<String, Object>> toRemove = current.stream()
                .filter(r -> Ruolo.fromCode((String) r.get("name")).isPresent() && !roles.contains(r.get("name")))
                .toList();
        if (!toRemove.isEmpty()) {
            call(() -> http.method(org.springframework.http.HttpMethod.DELETE)
                    .uri(admin("/users/" + userId + "/role-mappings/realm"))
                    .headers(h -> h.setBearerAuth(token()))
                    .contentType(MediaType.APPLICATION_JSON).body(toRemove)
                    .retrieve().toBodilessEntity());
        }
        List<String> missing = roles.stream()
                .filter(role -> current.stream().noneMatch(r -> role.equals(r.get("name")))).toList();
        if (!missing.isEmpty()) {
            // I ruoli si leggono tra quelli assegnabili all'utente: il client non ha accesso ai ruoli del realm.
            List<Map<String, Object>> available = call(() -> http.get()
                    .uri(admin("/users/" + userId + "/role-mappings/realm/available"))
                    .headers(h -> h.setBearerAuth(token()))
                    .retrieve().body(LIST));
            List<Map<String, Object>> toAdd = available == null ? List.of() : available.stream()
                    .filter(r -> missing.contains(r.get("name"))).toList();
            if (toAdd.size() != missing.size()) {
                throw new AmministrazioneIdentitaException(UNAVAILABLE, "Ruolo non trovato nel provider di identità");
            }
            call(() -> http.post().uri(admin("/users/" + userId + "/role-mappings/realm"))
                    .headers(h -> h.setBearerAuth(token()))
                    .contentType(MediaType.APPLICATION_JSON).body(toAdd)
                    .retrieve().toBodilessEntity());
        }
    }

    private void logout(String userId) {
        call(() -> http.post().uri(admin("/users/" + userId + "/logout"))
                .headers(h -> h.setBearerAuth(token()))
                .retrieve().toBodilessEntity());
    }

    private static UtenteTenant toTenantUser(Map<String, Object> user, List<String> roles) {
        Object created = user.get("createdTimestamp");
        return new UtenteTenant((String) user.get("id"), (String) user.get("username"), (String) user.get("email"),
                (String) user.get("firstName"), (String) user.get("lastName"),
                Boolean.TRUE.equals(user.get("enabled")), roles,
                created instanceof Number n ? Instant.ofEpochMilli(n.longValue()) : null);
    }

    private String admin(String path) {
        return base() + "/admin/realms/" + config.realm() + path;
    }

    private String base() {
        if (config.baseUrl() == null || config.baseUrl().isBlank()
                || config.clientSecret() == null || config.clientSecret().isBlank()) {
            throw new AmministrazioneIdentitaException(UNAVAILABLE,
                    "Gestione utenti non configurata (PLATFORM_KEYCLOAK_URL, PLATFORM_KEYCLOAK_CLIENT_SECRET)");
        }
        return config.baseUrl().replaceAll("/+$", "");
    }

    /** Token del service account, riusato fino a 30 secondi prima della scadenza. */
    private synchronized String token() {
        Instant now = clock.instant();
        if (accessToken == null || now.isAfter(tokenExpiresAt)) {
            LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", config.clientId());
            form.add("client_secret", config.clientSecret());
            Map<String, Object> response;
            try {
                response = http.post().uri(base() + "/realms/" + config.realm() + "/protocol/openid-connect/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                        .retrieve().body(MAP);
            } catch (RestClientException e) {
                throw new AmministrazioneIdentitaException(UNAVAILABLE, "Accesso del servizio al provider di identità non riuscito", e);
            }
            if (response == null || !(response.get("access_token") instanceof String value)) {
                throw new AmministrazioneIdentitaException(UNAVAILABLE, "Risposta del provider di identità non valida");
            }
            long expiresIn = response.get("expires_in") instanceof Number n ? n.longValue() : 60;
            accessToken = value;
            tokenExpiresAt = now.plusSeconds(Math.max(0, expiresIn - 30));
        }
        return accessToken;
    }

    private <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new AmministrazioneIdentitaException(NOT_FOUND, "Utente non trovato", e);
            }
            if (e.getStatusCode() == HttpStatus.CONFLICT) {
                throw new AmministrazioneIdentitaException(CONFLICT, "Nome utente o email già in uso", e);
            }
            if (e.getStatusCode() == HttpStatus.UNAUTHORIZED) {
                accessToken = null;
            }
            throw new AmministrazioneIdentitaException(UNAVAILABLE, "Il provider di identità ha rifiutato la richiesta (" + e.getStatusCode().value() + ")", e);
        } catch (AmministrazioneIdentitaException e) {
            throw e;
        } catch (RestClientException e) {
            throw new AmministrazioneIdentitaException(UNAVAILABLE, "Provider di identità non raggiungibile", e);
        }
    }
}
