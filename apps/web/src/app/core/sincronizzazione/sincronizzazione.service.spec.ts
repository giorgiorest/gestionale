import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpRequest } from '@angular/common/http';
import { TestRequest, HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';
import { API_URL } from '../api/api-url';
import { ProfiloService } from '../profilo/profilo.service';
import { LOCAL_DB, DbLocale } from '../../db/db-locale';
import { SincronizzazioneService } from './sincronizzazione.service';

const TENANT = 'tenant-1';

/** IndexedDB in memoria: jsdom non ne ha una; si passa a Dexie in modo esplicito. */
const FAKE_IDB = { indexedDB: new IDBFactory(), IDBKeyRange };
const nuovoDb = (name = `test-${crypto.randomUUID()}`) => new DbLocale(name, FAKE_IDB);


describe('SyncService', () => {
  let db: DbLocale;
  let service: SincronizzazioneService;
  let http: HttpTestingController;

  beforeEach(() => {
    db = nuovoDb();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: API_URL, useValue: '/api' },
        { provide: LOCAL_DB, useValue: db },
        { provide: ProfiloService, useValue: { load: async () => ({ tenant: { id: TENANT } }) } },
      ],
    });
    service = TestBed.inject(SincronizzazioneService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(async () => {
    http.verify();
    await db.delete();
  });

  /** Attende che il servizio emetta la richiesta (le operazioni su IndexedDB sono asincrone). */
  async function ottieni(match: string | ((r: HttpRequest<unknown>) => boolean)): Promise<TestRequest> {
    for (let i = 0; i < 200; i++) {
      const found = http.match(match as never);
      if (found.length) return found[0];
      await new Promise((resolve) => setTimeout(resolve, 5));
    }
    throw new Error(`Richiesta non emessa: ${typeof match === 'string' ? match : 'funzione'}`);
  }

  const outbox = () => db.outbox.orderBy('createdAt').toArray();
  const clienti = () => db.customers.toArray();
  const stato = () => db.syncState.toArray();

  it('enqueue registra la modifica nella outbox', async () => {
    const entry = await service.enqueue('customers', 'create', { id: 'c1', name: 'Rossi' });

    expect(await outbox()).toEqual([entry]);
    expect(entry.operation).toBe('create');
    expect(entry.attempts).toBe(0);
    expect(entry.id).toMatch(/^[0-9a-f-]{36}$/);
    expect(service.pending()).toBe(1);
  });

  it('flush invia in ordine con PUT idempotente e svuota la outbox', async () => {
    await service.enqueue('customers', 'create', { id: 'c1', name: 'Rossi' });
    await service.enqueue('customers', 'update', { id: 'c1', name: 'Rossi S.p.A.' });

    const done = service.flush();
    const first = await ottieni('/api/customers/c1');
    expect(first.request.method).toBe('PUT');
    expect(first.request.body).toEqual({ name: 'Rossi' });
    first.flush({});
    const second = await ottieni('/api/customers/c1');
    expect(second.request.body).toEqual({ name: 'Rossi S.p.A.' });
    second.flush({});

    expect(await done).toBe(2);
    expect(await outbox()).toEqual([]);
    expect(service.pending()).toBe(0);
  });

  it('si ferma sugli errori di rete e conserva la voce', async () => {
    await service.enqueue('customers', 'create', { id: 'c1', name: 'Rossi' });
    await service.enqueue('customers', 'create', { id: 'c2', name: 'Bianchi' });

    const done = service.flush();
    (await ottieni('/api/customers/c1')).error(new ProgressEvent('error'));

    expect(await done).toBe(0);
    http.expectNone('/api/customers/c2');
    const rimaste = await outbox();
    expect(rimaste.map((e) => e.attempts)).toEqual([1, 0]);
    expect(rimaste[0].lastError).toBeUndefined();
  });

  it('segna gli errori definitivi e prosegue con le voci successive', async () => {
    await service.enqueue('customers', 'create', { id: 'c1', name: '' });
    await service.enqueue('customers', 'create', { id: 'c2', name: 'Bianchi' });

    const done = service.flush();
    (await ottieni('/api/customers/c1')).flush({}, { status: 400, statusText: 'Bad Request' });
    (await ottieni('/api/customers/c2')).flush({});

    expect(await done).toBe(1);
    const rimaste = await outbox();
    expect(rimaste).toHaveLength(1);
    expect(rimaste[0].lastError).toBe('HTTP 400');
  });

  it('pendingByEntity restituisce l\'ultima operazione in coda per ogni id', async () => {
    await service.enqueue('customers', 'create', { id: 'c1', name: 'Rossi' });
    await service.enqueue('notifications', 'update', { id: 'n1' });
    await service.enqueue('customers', 'delete', { id: 'c1' });

    const pending = await service.pendingByEntity('customers');

    // Solo l'entità chiesta, e per c1 vale la cancellazione accodata per ultima.
    expect([...pending]).toEqual([['c1', 'delete']]);
  });

  it('pullChanges applica le modifiche ricevute e salva il cursore', async () => {
    const done = service.pullChanges();
    (await ottieni((r) => r.url === '/api/sync/changes')).flush({
      cursor: 'cursore-1',
      hasMore: false,
      entities: {
        customers: [
          { id: 'c1', updatedAt: '2026-01-01T00:00:00Z', version: 0, deleted: false, data: { name: 'Rossi', email: null, version: 0, updatedAt: '2026-01-01T00:00:00Z' } },
          { id: 'c2', updatedAt: '2026-01-01T00:00:00Z', version: 1, deleted: true, data: null },
        ],
      },
    });

    expect(await done).toBe(2);
    expect(await clienti()).toEqual([{ id: 'c1', tenantId: TENANT, name: 'Rossi', email: null, version: 0, updatedAt: '2026-01-01T00:00:00Z' }]);
    expect(await stato()).toEqual([{ key: 'pull', cursor: 'cursore-1' }]);
  });

  it('pullChanges richiama finché hasMore è vero, passando il cursore ricevuto', async () => {
    const done = service.pullChanges();
    (await ottieni((r) => r.url === '/api/sync/changes' && r.params.get('cursor') === null)).flush({
      cursor: 'cursore-1',
      hasMore: true,
      entities: { customers: [{ id: 'c1', updatedAt: '', version: 0, deleted: false, data: { name: 'Rossi', email: null } }] },
    });
    (await ottieni((r) => r.url === '/api/sync/changes' && r.params.get('cursor') === 'cursore-1')).flush({
      cursor: 'cursore-2',
      hasMore: false,
      entities: { customers: [{ id: 'c2', updatedAt: '', version: 0, deleted: false, data: { name: 'Bianchi', email: null } }] },
    });

    expect(await done).toBe(2);
    expect((await clienti()).map((c) => c.id).sort()).toEqual(['c1', 'c2']);
  });

  it('pullChanges non sovrascrive un record con una modifica locale ancora in coda', async () => {
    await service.enqueue('customers', 'update', { id: 'c1', name: 'Modificato in locale' });
    const done = service.pullChanges();
    (await ottieni((r) => r.url === '/api/sync/changes')).flush({
      cursor: 'cursore-1',
      hasMore: false,
      entities: { customers: [{ id: 'c1', updatedAt: '', version: 0, deleted: false, data: { name: 'Dal server', email: null } }] },
    });

    expect(await done).toBe(0);
    expect(await clienti()).toEqual([]);
  });

  it('pullChanges ignora le entità senza una tabella locale', async () => {
    const done = service.pullChanges();
    (await ottieni((r) => r.url === '/api/sync/changes')).flush({
      cursor: 'cursore-1',
      hasMore: false,
      entities: { daily_report_materials: [{ id: 'm1', updatedAt: '', version: 0, deleted: false, data: {} }] },
    });

    expect(await done).toBe(0);
    expect(await stato()).toEqual([{ key: 'pull', cursor: 'cursore-1' }]);
  });

  it('ciclo offline → online: la modifica resta in coda senza rete e parte al ritorno', async () => {
    await db.customers.put({ id: 'c0', tenantId: TENANT, name: 'Vecchio' } as never);
    await service.enqueue('customers', 'create', { id: 'c1', name: 'Creato offline' });
    await service.enqueue('customers', 'delete', { id: 'c0' });

    // Offline: nessuna risposta dal server, tutto resta in coda.
    const offline = service.flush();
    (await ottieni('/api/customers/c1')).error(new ProgressEvent('error'));
    expect(await offline).toBe(0);
    expect(service.pending()).toBe(2);

    // Il database locale sopravvive al riavvio dell'app (nuova connessione, stessi dati).
    const riaperto = nuovoDb(db.name);
    expect(await riaperto.outbox.count()).toBe(2);
    riaperto.close();

    // Online: partono in ordine, la outbox si svuota.
    const online = service.flush();
    (await ottieni('/api/customers/c1')).flush({});
    const cancellazione = await ottieni('/api/customers/c0');
    expect(cancellazione.request.method).toBe('DELETE');
    cancellazione.flush(null, { status: 204, statusText: 'No Content' });
    expect(await online).toBe(2);
    expect(await outbox()).toEqual([]);
    expect(service.pending()).toBe(0);
  });

  it('evento online: prima invia la outbox, poi scarica le modifiche', async () => {
    await service.enqueue('customers', 'update', { id: 'c1', name: 'Locale' });

    window.dispatchEvent(new Event('online'));
    (await ottieni('/api/customers/c1')).flush({});
    // Il pull parte solo dopo l'invio e non trova più c1 in coda: il dato del server si applica.
    (await ottieni((r) => r.url === '/api/sync/changes')).flush({
      cursor: 'k',
      hasMore: false,
      entities: { customers: [{ id: 'c1', updatedAt: '', version: 1, deleted: false, data: { name: 'Locale', email: null } }] },
    });

    for (let i = 0; i < 200 && (await clienti()).length === 0; i++) {
      await new Promise((resolve) => setTimeout(resolve, 5));
    }
    expect((await clienti()).map((c) => c.id)).toEqual(['c1']);
  });

  it('una cancellazione remota non tocca un record creato offline e non ancora inviato', async () => {
    await db.customers.put({ id: 'c1', tenantId: TENANT, name: 'Nuovo' } as never);
    await service.enqueue('customers', 'create', { id: 'c1', name: 'Nuovo' });

    const done = service.pullChanges();
    (await ottieni((r) => r.url === '/api/sync/changes')).flush({
      cursor: 'k',
      hasMore: false,
      entities: { customers: [{ id: 'c1', updatedAt: '', version: 1, deleted: true, data: null }] },
    });

    expect(await done).toBe(0);
    expect(await clienti()).toHaveLength(1);
  });
});
