package it.gestionale.api.piattaforma.identita;

import java.util.List;

/**
 * Ruolo personalizzato di un'azienda: {@code name} è il nome completo {@code <sigla>.<nome breve>},
 * {@code permissions} i codici dei {@link it.gestionale.api.accesso.Permesso} che concede.
 */
public record RuoloAziendale(String name, List<String> permissions) {
}
