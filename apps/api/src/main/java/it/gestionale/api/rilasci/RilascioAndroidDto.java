package it.gestionale.api.rilasci;

import java.time.Instant;

/**
 * Ultimo APK pubblicato. {@code url} è firmato e a scadenza breve: va usato subito, non salvato.
 */
public record RilascioAndroidDto(String version, String commit, Instant date, String file, long size,
                                 String sha256, String url, Instant expiresAt) {

    /** Contenuto di {@code releases/android/latest.json}, scritto da .github/scripts/pubblica-apk-s3.sh. */
    public record Manifest(String version, String commit, Instant date, String file, long size, String sha256) {
    }
}
