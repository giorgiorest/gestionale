package it.gestionale.api.rilasci;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Download dell'app Android (pagina pubblica /app-desktop, ADR 0024). Pubblico come la pagina: non
 * espone dati di nessuna azienda e l'APK non contiene segreti. L'URL restituito scade in pochi minuti.
 */
@RestController
@RequestMapping("/api/releases")
public class RilascioController {

    private final ArchivioRilasci archivio;

    public RilascioController(ArchivioRilasci archivio) {
        this.archivio = archivio;
    }

    @GetMapping("/android")
    public ResponseEntity<RilascioAndroidDto> android() {
        return archivio.manifestAndroid()
                // Il nome file arriva dal manifest nel bucket: solo il nome, mai un percorso.
                .filter(m -> m.file().matches("[A-Za-z0-9._-]+\\.apk"))
                .map(m -> {
                    ArchivioRilasci.UrlFirmato firmato = archivio.urlApk(m.file());
                    return ResponseEntity.ok().header("Cache-Control", "no-store")
                            .body(new RilascioAndroidDto(m.version(), m.commit(), m.date(), m.file(), m.size(),
                                    m.sha256(), firmato.url(), firmato.scadenza()));
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
