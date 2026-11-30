package it.gestionale.api.accesso;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class RuoloAutoritaConverterTest {

    private final RuoloAutoritaConverter converter = new RuoloAutoritaConverter("roles");

    private static Jwt token(List<String> roles) {
        return Jwt.withTokenValue("t").header("alg", "none").subject("u").issuedAt(Instant.now())
                .claim("roles", roles).build();
    }

    @Test
    void mapsKnownRolesToRoleAndPermissionAuthorities() {
        var authorities = converter.convert(token(List.of("viewer", "default-roles-gestionale", "offline_access")));

        assertThat(authorities).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_viewer", "customers:read", "suppliers:read", "resources:read",
                        "commesse:read", "resource-assignments:read", "work-activities:read", "daily-reports:read",
                        "work-entries:read", "daily-report-materials:read", "labor-cost:read", "attachments:read");
    }

    @Test
    void adminHasEveryPermission() {
        var authorities = converter.convert(token(List.of("admin")));

        assertThat(authorities).extracting(GrantedAuthority::getAuthority)
                .contains("ROLE_admin", "customers:read", "customers:write", "assistant:use", "users:manage");
    }

    @Test
    void tokenWithoutRolesHasNoAuthorities() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject("u").build();
        assertThat(converter.convert(jwt)).isEmpty();
    }

    @Test
    void customRoleGrantsOnlyItsPermissionsAndNeverARoleAuthority() {
        // Il token di un utente con un ruolo personalizzato contiene i ruoli-permesso del composito.
        Jwt jwt = token(List.of("acme.contabile", "customers:read", "suppliers:read", "offline_access"));

        assertThat(converter.convert(jwt)).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("customers:read", "suppliers:read");
        assertThat(converter.permissions(jwt)).extracting(Permesso::code)
                .containsExactlyInAnyOrder("customers:read", "suppliers:read");
    }

    @Test
    void customPermissionsAddToTheBaseRole() {
        var authorities = converter.convert(token(List.of("operaio", "acme.x", "attachments:write")));

        assertThat(authorities).extracting(GrantedAuthority::getAuthority)
                .contains("ROLE_operaio", "resources:read", "attachments:write")
                .doesNotContain("ROLE_acme.x", "ROLE_attachments:write", "customers:write");
    }

    @Test
    void unknownCodesLikeAFakePermissionGrantNothing() {
        assertThat(converter.convert(token(List.of("platform:admin", "customers:delete", "ROLE_admin"))))
                .isEmpty();
    }
}
