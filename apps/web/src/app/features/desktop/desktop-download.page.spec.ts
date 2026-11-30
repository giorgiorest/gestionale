import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_URL } from '../../core/api/api-url';
import { AndroidRelease, DesktopDownloadPage, DesktopRelease } from './desktop-download.page';

const release: DesktopRelease = {
  version: '0.1.0',
  commit: 'abc',
  date: '2026-11-23T10:00:00Z',
  setup: { file: 'civilbeefy-setup.exe', size: 5_242_880, sha256: 'aa'.repeat(32) },
  msi: { file: 'civilbeefy.msi', size: 6_291_456, sha256: 'bb'.repeat(32) },
};

const android: AndroidRelease = {
  version: '0.1.0',
  file: 'civilbeefy-abc.apk',
  size: 7_340_032,
  sha256: 'cc'.repeat(32),
  url: 'https://s3.example/releases/android/civilbeefy-abc.apk?firma=x',
};

/** desktop.json dalla web, /releases/android dall'API: due risposte indipendenti. */
function risposte(desktop: Response, apk: Response): (url: string) => Promise<Response> {
  return async (url) => (url.includes('/releases/android') ? apk : desktop);
}

async function render(response: (url: string) => Promise<Response>): Promise<HTMLElement> {
  vi.stubGlobal('fetch', vi.fn(response));
  TestBed.configureTestingModule({
    imports: [DesktopDownloadPage],
    providers: [provideRouter([]), { provide: API_URL, useValue: 'https://api.example/api' }],
  });
  const fixture = TestBed.createComponent(DesktopDownloadPage);
  await new Promise((resolve) => setTimeout(resolve));
  fixture.detectChanges();
  return fixture.nativeElement as HTMLElement;
}

describe('DesktopDownloadPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it("offre l'installer, il pacchetto MSI, l'APK e l'indirizzo del server da inserire", async () => {
    const page = await render(
      risposte(new Response(JSON.stringify(release)), new Response(JSON.stringify(android))),
    );

    expect(page.querySelector('[data-testid=download-setup]')?.getAttribute('href')).toBe(
      'downloads/civilbeefy-setup.exe',
    );
    expect(page.querySelector('[data-testid=download-msi]')?.getAttribute('href')).toBe(
      'downloads/civilbeefy.msi',
    );
    expect(page.querySelector('[data-testid=download-apk]')).not.toBeNull();
    expect(page.querySelector('[data-testid=android-not-available]')).toBeNull();
    expect(page.querySelector('[data-testid=server-url]')?.textContent).toBe(
      new URL('.', document.baseURI).href.replace(/\/$/, ''),
    );
    expect(page.textContent).toContain('5 MB');
    expect(page.textContent).toContain('7 MB');
    expect(page.textContent).toContain('cc'.repeat(32));
  });

  it("senza APK pubblicato offre comunque Windows e spiega che l'app Android non c'è", async () => {
    const page = await render(
      risposte(new Response(JSON.stringify(release)), new Response('', { status: 404 })),
    );

    expect(page.querySelector('[data-testid=download-setup]')).not.toBeNull();
    expect(page.querySelector('[data-testid=download-apk]')).toBeNull();
    expect(page.querySelector('[data-testid=android-not-available]')).not.toBeNull();
  });

  it('senza installer pubblicati spiega che il download non è disponibile', async () => {
    const page = await render(
      risposte(new Response('', { status: 404 }), new Response('', { status: 404 })),
    );
    expect(page.querySelector('[data-testid=not-available]')).not.toBeNull();
    expect(page.querySelector('[data-testid=download-setup]')).toBeNull();
  });

  it('ignora un file che non è un elenco di installer (es. la pagina della SPA)', async () => {
    const page = await render(
      risposte(new Response('<!doctype html>'), new Response('', { status: 404 })),
    );
    expect(page.querySelector('[data-testid=not-available]')).not.toBeNull();
  });

  it('al clic su «Scarica per Android» chiede un URL firmato nuovo e avvia il download', async () => {
    const fetchMock = vi.fn(
      risposte(new Response(JSON.stringify(release)), new Response(JSON.stringify(android))),
    );
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    vi.stubGlobal('fetch', fetchMock);
    TestBed.configureTestingModule({
      imports: [DesktopDownloadPage],
      providers: [provideRouter([]), { provide: API_URL, useValue: 'https://api.example/api' }],
    });
    const fixture = TestBed.createComponent(DesktopDownloadPage);
    await new Promise((resolve) => setTimeout(resolve));
    fixture.detectChanges();
    // Una Response si legge una volta sola: la seconda richiesta ne riceve una nuova.
    fetchMock.mockImplementation(async (url: string) =>
      url.includes('/releases/android')
        ? new Response(JSON.stringify(android))
        : new Response('', { status: 404 }),
    );

    await fixture.componentInstance.downloadApk();

    expect(fetchMock).toHaveBeenLastCalledWith(
      'https://api.example/api/releases/android',
      expect.anything(),
    );
    expect(assign).toHaveBeenCalledWith(android.url);
  });
});
