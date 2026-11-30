package it.gestionale.api.utenti;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import it.gestionale.api.accesso.Ruolo;
import it.gestionale.api.identita.AmministrazioneIdentita;
import it.gestionale.api.identita.NuovoUtenteTenant;
import it.gestionale.api.identita.UtenteTenant;
import it.gestionale.api.licenze.AbilitazioniService;
import it.gestionale.api.tenant.ContestoTenant;
import it.gestionale.api.tenant.TenantRepository;
import it.gestionale.api.utenti.UtentiAziendaDtos.AggiornamentoInput;
import it.gestionale.api.utenti.UtentiAziendaDtos.InvitoInput;
import it.gestionale.api.utenti.UtentiAziendaDtos.RuoliDisponibili;
import it.gestionale.api.utenti.UtentiAziendaDtos.RuoloBase;
import it.gestionale.api.utenti.UtentiAziendaDtos.RuoloPersonalizzato;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Gestione degli utenti da parte dell'amministratore dell'azienda (voce 5.4, ADR 0027).
 *
 * <p>L'azienda è sempre quella del token ({@link ContestoTenant}): nessun metodo riceve un id di
 * azienda dal chiamante. Il confine verso le altre aziende lo impone {@link AmministrazioneIdentita}
 * (appartenenza dell'utente e prefisso {@code <sigla>.} dei ruoli); qui si aggiungono il limite di
 * utenti del piano, le protezioni contro il blocco dell'azienda e il registro delle operazioni.
 */
@Service
public class UtentiAziendaService {

    private static final String ADMIN = Ruolo.ADMIN.code();

    private final AmministrazioneIdentita identity;
    private final AbilitazioniService entitlements;
    private final TenantRepository tenants;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public UtentiAziendaService(AmministrazioneIdentita identity, AbilitazioniService entitlements,
                                TenantRepository tenants, JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper json) {
        this.identity = identity;
        this.entitlements = entitlements;
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    public List<UtenteTenant> list() {
        return identity.listUsers(ContestoTenant.require(), slug());
    }

    public RuoliDisponibili roles() {
        List<RuoloBase> base = java.util.Arrays.stream(Ruolo.values())
                .map(r -> new RuoloBase(r.code(), r.isDiAccount() ? "account" : "site")).toList();
        List<RuoloPersonalizzato> custom = identity.listRoles(slug()).stream()
                .map(r -> new RuoloPersonalizzato(r.name(), r.permissions())).toList();
        return new RuoliDisponibili(base, custom);
    }

    /** Crea l'utente senza password e gli manda il link per sceglierla. */
    public UtenteTenant invite(InvitoInput input, String actorId, String actorName) {
        UUID tenantId = ContestoTenant.require();
        String slug = slug();
        AmministrazioneIdentita.validaRuoli(input.roles(), slug);
        int maxUsers = entitlements.current().maxUsers();
        if (identity.countUsers(tenantId) >= maxUsers) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Raggiunto il numero massimo di utenti del piano (" + maxUsers + "): disattiva un utente o chiedi un piano più ampio");
        }
        UtenteTenant user = identity.createUser(tenantId, slug, new NuovoUtenteTenant(input.username().trim(),
                input.email().trim(), input.firstName().trim(), input.lastName().trim(), input.roles()), null);
        record(tenantId, actorId, actorName, "user.invite", Map.of("userId", user.id(), "username", user.username(),
                "roles", input.roles()));
        // L'utente esiste già: se la posta non parte l'errore dice di reinviare l'invito, non di ricreare l'utente.
        identity.inviaInvito(tenantId, user.id());
        return user;
    }

    /** Reinvia il link per scegliere la password. */
    public void reinvite(String userId, String actorId, String actorName) {
        UUID tenantId = ContestoTenant.require();
        identity.inviaInvito(tenantId, userId);
        record(tenantId, actorId, actorName, "user.reinvite", Map.of("userId", userId));
    }

    /**
     * Attiva o disattiva e/o cambia i ruoli. Idempotente: ripetere lo stesso stato non ha effetti.
     * Disattivare chiude le sessioni aperte dell'utente (i token già emessi scadono da soli).
     */
    public UtenteTenant update(String userId, AggiornamentoInput update, String actorId, String actorName) {
        UUID tenantId = ContestoTenant.require();
        String slug = slug();
        if (update.roles() != null) {
            AmministrazioneIdentita.validaRuoli(update.roles(), slug);
        }
        UtenteTenant current = identity.listUsers(tenantId, slug).stream()
                .filter(u -> u.id().equals(userId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Utente non trovato"));
        boolean willBeEnabled = update.enabled() == null ? current.enabled() : update.enabled();
        List<String> willHaveRoles = update.roles() == null ? current.roles() : update.roles();
        boolean staysAdmin = willBeEnabled && willHaveRoles.contains(ADMIN);
        boolean isAdminNow = current.enabled() && current.roles().contains(ADMIN);
        if (isAdminNow && !staysAdmin) {
            if (userId.equals(actorId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Non puoi disattivarti né toglierti il ruolo di amministratore: chiedilo a un altro amministratore");
            }
            boolean anotherAdmin = identity.listUsers(tenantId, slug).stream()
                    .anyMatch(u -> !u.id().equals(userId) && u.enabled() && u.roles().contains(ADMIN));
            if (!anotherAdmin) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "L'azienda deve avere almeno un amministratore attivo");
            }
        }
        UtenteTenant user = identity.updateUser(tenantId, slug, userId, update.enabled(), update.roles());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("userId", user.id());
        details.put("username", user.username());
        if (update.enabled() != null && update.enabled() != current.enabled()) {
            details.put("enabled", update.enabled());
        }
        if (update.roles() != null && !update.roles().equals(current.roles())) {
            details.put("roles", update.roles());
        }
        if (details.size() > 2) {
            String action = details.containsKey("enabled") ? (update.enabled() ? "user.enable" : "user.disable") : "user.role";
            record(tenantId, actorId, actorName, action, details);
        }
        return user;
    }

    private String slug() {
        return tenants.findById(ContestoTenant.require())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Azienda non trovata")).getSlug();
    }

    private void record(UUID tenantId, String actorId, String actorName, String action, Map<String, Object> details) {
        try {
            String body = json.writeValueAsString(details);
            tx.executeWithoutResult(status -> jdbc.update("""
                    INSERT INTO audit_utenti (id, tenant_id, actor_id, actor_name, action, details)
                    VALUES (?, ?, ?, ?, ?, ?::jsonb)
                    """, UUID.randomUUID(), tenantId, actorId, actorName, action, body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
