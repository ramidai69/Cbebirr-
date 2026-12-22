import crypto from 'node:crypto';
import { neon, type NeonQueryFunction } from '@neondatabase/serverless';
import { Pool } from 'pg';
import firebaseConfig from '../firebase-applet-config.json';

interface ServiceAccount {
  client_email: string;
  private_key: string;
  token_uri?: string;
}

interface CachedToken {
  accessToken: string;
  expiresAtMs: number;
}

let cachedToken: CachedToken | null = null;

export type PgTargetKind = 'supabase' | 'neon' | 'postgres';

interface PgTargetConfig {
  id: string;
  envName: string;
  url: string;
  kind: PgTargetKind;
  role: 'primary' | 'backup';
}

interface PgTargetClient extends PgTargetConfig {
  neonSql: NeonQueryFunction<false, false> | null;
  pgPool: Pool | null;
  schemaInitPromise: Promise<boolean> | null;
  backoffUntilMs: number;
  lastError: string;
  lastSuccessAtMs: number;
}

const PG_CONNECT_TIMEOUT_MS = 6_000;
const PG_READ_TIMEOUT_MS = 6_000;
const PG_WRITE_TIMEOUT_MS = 7_500;
const PG_BACKOFF_MS = 15_000;

let cachedTargetsKey = '';
let cachedTargets: PgTargetClient[] = [];

function detectPgKind(url: string): PgTargetKind {
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.toLowerCase();
    if (host.endsWith('.neon.tech') || host.includes('.neon.')) return 'neon';
    if (host.includes('supabase.co') || host.includes('supabase.com') || host.includes('pooler.supabase')) {
      return 'supabase';
    }
    return 'postgres';
  } catch {
    const lower = url.toLowerCase();
    if (lower.includes('neon.tech') || lower.includes('.neon.')) return 'neon';
    if (lower.includes('supabase')) return 'supabase';
    return 'postgres';
  }
}

function isNeonHostUrl(url: string): boolean {
  return detectPgKind(url) === 'neon';
}

function isLocalPostgresUrl(url: string): boolean {
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.toLowerCase();
    return (
      host === 'localhost' ||
      host === '127.0.0.1' ||
      host === '0.0.0.0' ||
      url.toLowerCase().includes('sslmode=disable')
    );
  } catch {
    return false;
  }
}

function sanitizeDbErrorMessage(err: unknown): string {
  const raw = err instanceof Error ? err.message : String(err || 'Database error');
  return raw
    .replace(/postgres(ql)?:\/\/[^\s'"]+/gi, '[postgres-url]')
    .replace(/password=[^\s&'"]+/gi, 'password=[redacted]')
    .slice(0, 180);
}

function extractHostHint(url: string): string {
  try {
    const parsed = new URL(url);
    return parsed.hostname.toLowerCase();
  } catch {
    return 'unknown';
  }
}

function withTimeout<T>(promise: Promise<T>, timeoutMs: number, label: string): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => {
      reject(new Error(`${label} timed out after ${timeoutMs}ms`));
    }, timeoutMs);
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (err) => {
        clearTimeout(timer);
        reject(err);
      }
    );
  });
}

function getPostgresTargetConfigs(): PgTargetConfig[] {
  const envEntries: Array<[string, string | undefined]> = [
    ['DATABASE_URL', process.env.DATABASE_URL],
    ['BACKUP_DATABASE_URL', process.env.BACKUP_DATABASE_URL],
    ['NEON_DATABASE_URL', process.env.NEON_DATABASE_URL],
    ['POSTGRES_URL', process.env.POSTGRES_URL],
    ['SECONDARY_DATABASE_URL', process.env.SECONDARY_DATABASE_URL],
  ];

  const seenUrls = new Set<string>();
  const configs: PgTargetConfig[] = [];

  for (const [envName, raw] of envEntries) {
    const trimmed = raw?.trim();
    if (!trimmed || !/^postgres(ql)?:\/\//i.test(trimmed)) continue;
    if (seenUrls.has(trimmed)) continue;
    seenUrls.add(trimmed);
    const kind = detectPgKind(trimmed);
    const role: 'primary' | 'backup' = configs.length === 0 ? 'primary' : 'backup';
    configs.push({
      id: `${role}-${kind}-${configs.length + 1}`,
      envName,
      url: trimmed,
      kind,
      role,
    });
  }

  return configs;
}

function getPostgresTargets(): PgTargetClient[] {
  const configs = getPostgresTargetConfigs();
  if (configs.length === 0) {
    if (cachedTargets.length > 0) {
      for (const target of cachedTargets) {
        if (target.pgPool) void target.pgPool.end().catch(() => {});
      }
      cachedTargets = [];
      cachedTargetsKey = '';
    }
    return [];
  }

  const nextKey = configs.map((c) => `${c.envName}:${c.url}`).join('|');
  if (nextKey === cachedTargetsKey && cachedTargets.length === configs.length) {
    return cachedTargets;
  }

  // Close pools that are no longer configured
  const nextUrls = new Set(configs.map((c) => c.url));
  const existingByUrl = new Map<string, PgTargetClient>();
  for (const existing of cachedTargets) {
    if (nextUrls.has(existing.url)) {
      existingByUrl.set(existing.url, existing);
    } else if (existing.pgPool) {
      void existing.pgPool.end().catch(() => {});
    }
  }

  cachedTargets = configs.map((cfg) => {
    const reused = existingByUrl.get(cfg.url);
    if (reused) {
      return {
        ...reused,
        id: cfg.id,
        envName: cfg.envName,
        kind: cfg.kind,
        role: cfg.role,
      };
    }

    let neonSql: NeonQueryFunction<false, false> | null = null;
    let pgPool: Pool | null = null;

    if (isNeonHostUrl(cfg.url)) {
      neonSql = neon(cfg.url);
    } else {
      const pool = new Pool({
        connectionString: cfg.url,
        max: 3,
        idleTimeoutMillis: 10_000,
        connectionTimeoutMillis: PG_CONNECT_TIMEOUT_MS,
        ssl: isLocalPostgresUrl(cfg.url) ? false : { rejectUnauthorized: false },
      });
      pool.on('error', () => {
        // Ignore idle client disconnect errors on serverless pools
      });
      pgPool = pool;
    }

    return {
      ...cfg,
      neonSql,
      pgPool,
      schemaInitPromise: null,
      backoffUntilMs: 0,
      lastError: '',
      lastSuccessAtMs: 0,
    };
  });

  cachedTargetsKey = nextKey;
  return cachedTargets;
}

function hasPostgresConfigured(): boolean {
  return getPostgresTargets().length > 0;
}

function getOrderedTargetsForRead(targets: PgTargetClient[]): PgTargetClient[] {
  const now = Date.now();
  const healthy = targets.filter((t) => now >= t.backoffUntilMs);
  const cooling = targets.filter((t) => now < t.backoffUntilMs);
  return [...healthy, ...cooling];
}

function markTargetSuccess(target: PgTargetClient): void {
  target.backoffUntilMs = 0;
  target.lastError = '';
  target.lastSuccessAtMs = Date.now();
}

function markTargetFailure(target: PgTargetClient, err: unknown): void {
  target.lastError = sanitizeDbErrorMessage(err);
  target.backoffUntilMs = Date.now() + PG_BACKOFF_MS;
}

async function runTargetQuery(
  target: PgTargetClient,
  text: string,
  params: unknown[] = [],
  timeoutMs = PG_READ_TIMEOUT_MS
): Promise<Record<string, unknown>[]> {
  try {
    let rows: Record<string, unknown>[];
    if (target.neonSql) {
      const result = await withTimeout(
        target.neonSql.query(text, params, {
          fetchOptions: { cache: 'no-store' },
        }),
        timeoutMs,
        `neon:${target.id}`
      );
      rows = Array.isArray(result) ? (result as Record<string, unknown>[]) : [];
    } else if (target.pgPool) {
      const result = await withTimeout(
        target.pgPool.query(text, params),
        timeoutMs,
        `pg:${target.id}`
      );
      rows = Array.isArray(result.rows) ? (result.rows as Record<string, unknown>[]) : [];
    } else {
      throw new Error('No Postgres client configured');
    }
    markTargetSuccess(target);
    return rows;
  } catch (err) {
    markTargetFailure(target, err);
    throw err;
  }
}

async function ensureTargetSchema(target: PgTargetClient): Promise<boolean> {
  if (target.schemaInitPromise) {
    return target.schemaInitPromise;
  }
  target.schemaInitPromise = (async () => {
    try {
      await runTargetQuery(
        target,
        `CREATE TABLE IF NOT EXISTS cbebirr_documents (
          collection TEXT NOT NULL,
          doc_id TEXT NOT NULL,
          data JSONB NOT NULL,
          sort_ms BIGINT NOT NULL DEFAULT 0,
          updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
          PRIMARY KEY (collection, doc_id)
        )`,
        [],
        PG_WRITE_TIMEOUT_MS
      );
      await runTargetQuery(
        target,
        `CREATE INDEX IF NOT EXISTS idx_cbebirr_documents_col_sort
         ON cbebirr_documents (collection, sort_ms DESC)`,
        [],
        PG_WRITE_TIMEOUT_MS
      );
      return true;
    } catch (err) {
      console.error(`[postgres-db:${target.id}] schema initialization failed:`, sanitizeDbErrorMessage(err));
      target.schemaInitPromise = null;
      return false;
    }
  })();
  return target.schemaInitPromise;
}

function normalizeJsonObject(data: Record<string, unknown>): Record<string, unknown> {
  const clean: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(data)) {
    if (v === undefined) continue;
    if (v instanceof Date) {
      clean[k] = v.toISOString();
    } else if (typeof v === 'number' && !Number.isFinite(v)) {
      continue;
    } else {
      clean[k] = v;
    }
  }
  return clean;
}

function extractSortMs(data: Record<string, unknown>, defaultNow = true): number {
  const candidates = [
    data.lastSeenAtMs,
    data.createdAtMs,
    data.startedAtMs,
    data.updatedAtMs,
  ];
  for (const candidate of candidates) {
    if (typeof candidate === 'number' && Number.isFinite(candidate) && candidate > 0) {
      return Math.trunc(candidate);
    }
  }
  return defaultNow ? Date.now() : 0;
}

function base64UrlEncode(input: string | Buffer): string {
  return Buffer.from(input)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function parseServiceAccountFromEnv(): ServiceAccount | null {
  const raw = process.env.FIREBASE_SERVICE_ACCOUNT_KEY?.trim();
  if (!raw) return null;
  try {
    const jsonStr = raw.startsWith('{')
      ? raw
      : Buffer.from(raw, 'base64').toString('utf8');
    const parsed = JSON.parse(jsonStr);
    if (parsed?.client_email && parsed?.private_key) {
      return {
        client_email: parsed.client_email,
        private_key: String(parsed.private_key).replace(/\\n/g, '\n'),
        token_uri: parsed.token_uri || 'https://oauth2.googleapis.com/token',
      };
    }
  } catch {
    // ignore malformed env
  }
  return null;
}

async function getAdminAccessToken(): Promise<string | null> {
  if (cachedToken && Date.now() < cachedToken.expiresAtMs - 60_000) {
    return cachedToken.accessToken;
  }

  // Service account JSON (configured on Vercel / server env)
  const sa = parseServiceAccountFromEnv();
  if (sa) {
    try {
      const nowSec = Math.floor(Date.now() / 1000);
      const header = base64UrlEncode(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
      const claimSet = base64UrlEncode(
        JSON.stringify({
          iss: sa.client_email,
          scope: 'https://www.googleapis.com/auth/datastore',
          aud: sa.token_uri || 'https://oauth2.googleapis.com/token',
          iat: nowSec,
          exp: nowSec + 3600,
        })
      );
      const signingInput = `${header}.${claimSet}`;
      const signer = crypto.createSign('RSA-SHA256');
      signer.update(signingInput);
      const signature = base64UrlEncode(signer.sign(sa.private_key));
      const assertion = `${signingInput}.${signature}`;

      const res = await fetch(sa.token_uri || 'https://oauth2.googleapis.com/token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({
          grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
          assertion,
        }),
        signal: AbortSignal.timeout(5000),
      });
      if (res.ok) {
        const data = await res.json();
        if (data?.access_token) {
          cachedToken = {
            accessToken: data.access_token,
            expiresAtMs: Date.now() + ((data.expires_in || 3600) * 1000),
          };
          return cachedToken.accessToken;
        }
      }
    } catch {
      // ignore
    }
  }

  return null;
}

export function getStorageBackendName(): 'neon' | 'firestore' | 'local-cache' {
  if (hasPostgresConfigured()) return 'neon';
  if (parseServiceAccountFromEnv()) return 'firestore';
  return 'local-cache';
}

export function isFirestoreServerConfigured(): boolean {
  return Boolean(hasPostgresConfigured() || parseServiceAccountFromEnv());
}

export interface DatabaseTargetSummary {
  id: string;
  envName: string;
  kind: PgTargetKind;
  role: 'primary' | 'backup';
  hostHint: string;
  healthy: boolean;
  backoffRemainingMs: number;
  lastError?: string;
}

export function getConfiguredDatabaseSummary(): {
  targets: DatabaseTargetSummary[];
  firestoreConfigured: boolean;
  totalDurableTargets: number;
} {
  const now = Date.now();
  const targets = getPostgresTargets().map((t) => ({
    id: t.id,
    envName: t.envName,
    kind: t.kind,
    role: t.role,
    hostHint: extractHostHint(t.url),
    healthy: now >= t.backoffUntilMs,
    backoffRemainingMs: Math.max(0, t.backoffUntilMs - now),
    ...(t.lastError ? { lastError: t.lastError } : {}),
  }));
  const firestoreConfigured = Boolean(parseServiceAccountFromEnv());
  return {
    targets,
    firestoreConfigured,
    totalDurableTargets: targets.length + (firestoreConfigured ? 1 : 0),
  };
}

export interface DatabaseHealthTargetResult extends DatabaseTargetSummary {
  ok: boolean;
  latencyMs: number;
  docCount: number;
  error?: string;
}

export async function checkAllDatabasesHealth(): Promise<{
  ok: boolean;
  storageMode: 'neon' | 'firestore' | 'local-cache';
  firestoreConfigured: boolean;
  totalTargets: number;
  healthyTargets: number;
  targets: DatabaseHealthTargetResult[];
}> {
  const pgTargets = getPostgresTargets();
  const results = await Promise.all(
    pgTargets.map(async (target): Promise<DatabaseHealthTargetResult> => {
      const started = Date.now();
      const baseSummary: DatabaseTargetSummary = {
        id: target.id,
        envName: target.envName,
        kind: target.kind,
        role: target.role,
        hostHint: extractHostHint(target.url),
        healthy: true,
        backoffRemainingMs: 0,
      };
      try {
        const ready = await ensureTargetSchema(target);
        if (!ready) {
          throw new Error(target.lastError || 'Schema initialization failed');
        }
        const rows = await runTargetQuery(
          target,
          'SELECT COUNT(*)::int AS cnt FROM cbebirr_documents',
          [],
          PG_READ_TIMEOUT_MS
        );
        const docCount = Number(rows[0]?.cnt || 0);
        return {
          ...baseSummary,
          ok: true,
          healthy: true,
          backoffRemainingMs: 0,
          latencyMs: Date.now() - started,
          docCount,
        };
      } catch (err) {
        const msg = sanitizeDbErrorMessage(err);
        return {
          ...baseSummary,
          ok: false,
          healthy: false,
          backoffRemainingMs: Math.max(0, target.backoffUntilMs - Date.now()),
          latencyMs: Date.now() - started,
          docCount: 0,
          error: msg,
        };
      }
    })
  );

  const firestoreConfigured = Boolean(parseServiceAccountFromEnv());
  const healthyPg = results.filter((r) => r.ok).length;
  const totalTargets = results.length + (firestoreConfigured ? 1 : 0);
  const healthyTargets = healthyPg + (firestoreConfigured ? 1 : 0);

  return {
    ok: healthyTargets > 0,
    storageMode: getStorageBackendName(),
    firestoreConfigured,
    totalTargets,
    healthyTargets,
    targets: results,
  };
}

export async function syncDatabasesBidirectional(
  maxDocsPerTarget = 1000
): Promise<{
  ok: boolean;
  message: string;
  scanned: number;
  syncedWrites: number;
  targets: Array<{ id: string; envName: string; kind: PgTargetKind; ok: boolean; error?: string }>;
}> {
  const pgTargets = getPostgresTargets();
  if (pgTargets.length < 2) {
    return {
      ok: false,
      message: 'At least 2 Postgres databases are required to sync (e.g. DATABASE_URL + BACKUP_DATABASE_URL / NEON_DATABASE_URL).',
      scanned: 0,
      syncedWrites: 0,
      targets: pgTargets.map((t) => ({ id: t.id, envName: t.envName, kind: t.kind, ok: false })),
    };
  }

  const limit = Math.max(1, Math.min(5000, Math.round(maxDocsPerTarget || 1000)));
  const readiness = await Promise.all(
    pgTargets.map(async (target) => {
      const ok = await ensureTargetSchema(target);
      return { target, ok, error: ok ? undefined : target.lastError || 'Schema init failed' };
    })
  );
  const readyTargets = readiness.filter((r) => r.ok).map((r) => r.target);
  if (readyTargets.length < 2) {
    return {
      ok: false,
      message: 'Fewer than 2 configured Postgres databases are currently reachable.',
      scanned: 0,
      syncedWrites: 0,
      targets: readiness.map((r) => ({
        id: r.target.id,
        envName: r.target.envName,
        kind: r.target.kind,
        ok: r.ok,
        ...(r.error ? { error: r.error } : {}),
      })),
    };
  }

  interface SyncRow {
    collection: string;
    doc_id: string;
    data: Record<string, unknown>;
    sort_ms: number;
    updated_at_ms: number;
  }

  const merged = new Map<string, SyncRow>();
  let scanned = 0;

  for (const target of readyTargets) {
    try {
      const rows = await runTargetQuery(
        target,
        `SELECT collection, doc_id, data, sort_ms,
                (EXTRACT(EPOCH FROM updated_at) * 1000)::bigint AS updated_at_ms
         FROM cbebirr_documents
         ORDER BY updated_at DESC
         LIMIT $1`,
        [limit],
        PG_WRITE_TIMEOUT_MS
      );
      scanned += rows.length;
      for (const r of rows) {
        const col = String(r.collection || '');
        const docId = String(r.doc_id || '');
        if (!col || !docId || !r.data || typeof r.data !== 'object') continue;
        const mapKey = `${col}::${docId}`;
        const updatedAtMs = Number(r.updated_at_ms || 0);
        const existing = merged.get(mapKey);
        if (!existing || updatedAtMs > existing.updated_at_ms) {
          merged.set(mapKey, {
            collection: col,
            doc_id: docId,
            data: r.data as Record<string, unknown>,
            sort_ms: Number(r.sort_ms || 0),
            updated_at_ms: updatedAtMs || Date.now(),
          });
        }
      }
    } catch (err) {
      console.error(`[postgres-db:${target.id}] sync read failed:`, sanitizeDbErrorMessage(err));
    }
  }

  let syncedWrites = 0;
  const allRows = Array.from(merged.values());
  const batchSize = 25;

  for (let i = 0; i < allRows.length; i += batchSize) {
    const batch = allRows.slice(i, i + batchSize);
    await Promise.all(
      readyTargets.map(async (target) => {
        const results = await Promise.allSettled(
          batch.map((row) =>
            runTargetQuery(
              target,
              `INSERT INTO cbebirr_documents (collection, doc_id, data, sort_ms, updated_at)
               VALUES ($1, $2, $3::jsonb, $4, TO_TIMESTAMP($5 / 1000.0))
               ON CONFLICT (collection, doc_id)
               DO UPDATE SET
                 data = EXCLUDED.data,
                 sort_ms = GREATEST(cbebirr_documents.sort_ms, EXCLUDED.sort_ms),
                 updated_at = EXCLUDED.updated_at
               WHERE EXCLUDED.updated_at > cbebirr_documents.updated_at`,
              [
                row.collection,
                row.doc_id,
                JSON.stringify(row.data),
                Math.trunc(row.sort_ms || 0),
                Math.max(1000, Math.trunc(row.updated_at_ms || Date.now())),
              ],
              PG_WRITE_TIMEOUT_MS
            )
          )
        );
        for (const res of results) {
          if (res.status === 'fulfilled') syncedWrites++;
        }
      })
    );
  }

  return {
    ok: true,
    message: `Synced ${allRows.length} unique documents across ${readyTargets.length} databases.`,
    scanned,
    syncedWrites,
    targets: readiness.map((r) => ({
      id: r.target.id,
      envName: r.target.envName,
      kind: r.target.kind,
      ok: r.ok,
      ...(r.error ? { error: r.error } : {}),
    })),
  };
}

function getBaseDocumentsUrl(): string {
  const projectId = firebaseConfig.projectId;
  const dbId = firebaseConfig.firestoreDatabaseId || '(default)';
  return `https://firestore.googleapis.com/v1/projects/${projectId}/databases/${dbId}/documents`;
}

type FsValue =
  | { stringValue: string }
  | { integerValue: string }
  | { doubleValue: number }
  | { booleanValue: boolean }
  | { timestampValue: string }
  | { nullValue: null };

function toFsValue(val: unknown): FsValue {
  if (val === null || val === undefined) return { nullValue: null };
  if (typeof val === 'boolean') return { booleanValue: val };
  if (typeof val === 'number') {
    return Number.isInteger(val) && Math.abs(val) < 9e15
      ? { integerValue: String(val) }
      : { doubleValue: val };
  }
  if (val instanceof Date) return { timestampValue: val.toISOString() };
  return { stringValue: String(val) };
}

function fromFsValue(v: Record<string, unknown> | undefined): unknown {
  if (!v) return undefined;
  if ('stringValue' in v) return v.stringValue;
  if ('booleanValue' in v) return v.booleanValue;
  if ('integerValue' in v) return Number(v.integerValue);
  if ('doubleValue' in v) return Number(v.doubleValue);
  if ('timestampValue' in v) return v.timestampValue;
  if ('nullValue' in v) return null;
  return undefined;
}

function fromFsDocument(doc: { name?: string; fields?: Record<string, Record<string, unknown>> }): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  if (doc.fields) {
    for (const [k, v] of Object.entries(doc.fields)) {
      out[k] = fromFsValue(v);
    }
  }
  return out;
}

let quotaBackoffUntilMs = 0;

export function isFirestoreQuotaCoolingDown(): boolean {
  if (hasPostgresConfigured()) return false;
  return Date.now() < quotaBackoffUntilMs;
}

function recordQuotaResponse(status: number): void {
  if (status === 429) {
    quotaBackoffUntilMs = Date.now() + 15_000;
  }
}

async function firestoreListCollection<T extends Record<string, unknown>>(
  collectionName: string,
  pageSize = 200,
  orderBy?: string,
  maxPages = 5
): Promise<T[] | null> {
  if (Date.now() < quotaBackoffUntilMs) return null;
  const token = await getAdminAccessToken();
  if (!token) return null;
  const cappedPages = Math.max(1, Math.min(25, Math.round(maxPages || 5)));
  const fetchList = async (orderParam?: string): Promise<{ docs: T[] | null; status: number }> => {
    const out: T[] = [];
    let pageToken = '';
    let lastStatus = 200;
    for (let page = 0; page < cappedPages; page++) {
      const qs = new URLSearchParams({ pageSize: String(pageSize) });
      if (orderParam) qs.set('orderBy', orderParam);
      if (pageToken) qs.set('pageToken', pageToken);
      const url = `${getBaseDocumentsUrl()}/${collectionName}?${qs.toString()}`;
      const res = await fetch(url, {
        headers: { Authorization: `Bearer ${token}` },
        cache: 'no-store',
        signal: AbortSignal.timeout(6000),
      });
      lastStatus = res.status;
      if (!res.ok) {
        recordQuotaResponse(res.status);
        return { docs: page === 0 ? null : out, status: res.status };
      }
      const data = await res.json();
      const docs = Array.isArray(data.documents) ? data.documents : [];
      for (const d of docs) {
        out.push(fromFsDocument(d) as T);
      }
      pageToken = typeof data.nextPageToken === 'string' ? data.nextPageToken : '';
      if (!pageToken || docs.length === 0) break;
    }
    return { docs: out, status: lastStatus };
  };
  try {
    if (orderBy) {
      const ordered = await fetchList(orderBy);
      if (ordered.docs !== null) return ordered.docs;
      if (ordered.status !== 400 || Date.now() < quotaBackoffUntilMs) {
        return null;
      }
    }
    const plain = await fetchList();
    return plain.docs;
  } catch {
    return null;
  }
}

async function firestoreGetDocument<T extends Record<string, unknown>>(
  collectionName: string,
  docId: string
): Promise<T | null> {
  if (Date.now() < quotaBackoffUntilMs) return null;
  const token = await getAdminAccessToken();
  if (!token) return null;
  try {
    const url = `${getBaseDocumentsUrl()}/${collectionName}/${encodeURIComponent(docId)}`;
    const res = await fetch(url, {
      headers: { Authorization: `Bearer ${token}` },
      cache: 'no-store',
      signal: AbortSignal.timeout(4000),
    });
    if (!res.ok) {
      recordQuotaResponse(res.status);
      return null;
    }
    const doc = await res.json();
    return fromFsDocument(doc) as T;
  } catch {
    return null;
  }
}

async function firestoreSetDocument(
  collectionName: string,
  docId: string,
  data: Record<string, unknown>
): Promise<boolean> {
  if (Date.now() < quotaBackoffUntilMs) return false;
  const token = await getAdminAccessToken();
  if (!token) return false;
  try {
    const fields: Record<string, FsValue> = {};
    for (const [k, v] of Object.entries(data)) {
      if (v !== undefined) {
        fields[k] = toFsValue(v);
      }
    }
    const url = `${getBaseDocumentsUrl()}/${collectionName}/${encodeURIComponent(docId)}`;
    const res = await fetch(url, {
      method: 'PATCH',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ fields }),
      signal: AbortSignal.timeout(4000),
    });
    if (!res.ok) {
      recordQuotaResponse(res.status);
      const errText = await res.text().catch(() => '');
      console.error(`[firestore-admin] fsSetDocument ${collectionName}/${docId} failed (${res.status}):`, errText.slice(0, 300));
    }
    return res.ok;
  } catch (err) {
    console.error(`[firestore-admin] fsSetDocument ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
    return false;
  }
}

async function firestorePatchFields(
  collectionName: string,
  docId: string,
  data: Record<string, unknown>
): Promise<boolean> {
  if (Date.now() < quotaBackoffUntilMs) return false;
  const token = await getAdminAccessToken();
  if (!token) return false;
  try {
    const fields: Record<string, FsValue> = {};
    const fieldPaths: string[] = [];
    for (const [k, v] of Object.entries(data)) {
      if (v !== undefined) {
        fields[k] = toFsValue(v);
        fieldPaths.push(k);
      }
    }
    if (fieldPaths.length === 0) return true;
    const maskParams = fieldPaths
      .map((p) => `updateMask.fieldPaths=${encodeURIComponent(p)}`)
      .join('&');
    const url = `${getBaseDocumentsUrl()}/${collectionName}/${encodeURIComponent(docId)}?${maskParams}`;
    const res = await fetch(url, {
      method: 'PATCH',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ fields }),
      signal: AbortSignal.timeout(4000),
    });
    if (!res.ok) {
      recordQuotaResponse(res.status);
      const errText = await res.text().catch(() => '');
      console.error(`[firestore-admin] fsPatchFields ${collectionName}/${docId} failed (${res.status}):`, errText.slice(0, 300));
    }
    return res.ok;
  } catch (err) {
    console.error(`[firestore-admin] fsPatchFields ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
    return false;
  }
}

async function firestoreDeleteDocument(
  collectionName: string,
  docId: string
): Promise<boolean> {
  const token = await getAdminAccessToken();
  if (!token) return false;
  try {
    const url = `${getBaseDocumentsUrl()}/${collectionName}/${encodeURIComponent(docId)}`;
    const res = await fetch(url, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(4000),
    });
    return res.ok;
  } catch {
    return false;
  }
}

function backfillTargetInBackground(
  target: PgTargetClient,
  collectionName: string,
  docId: string,
  data: Record<string, unknown>
): void {
  const clean = normalizeJsonObject(data);
  const sortMs = extractSortMs(clean, true);
  void (async () => {
    try {
      const ready = await ensureTargetSchema(target);
      if (!ready) return;
      await runTargetQuery(
        target,
        `INSERT INTO cbebirr_documents (collection, doc_id, data, sort_ms, updated_at)
         VALUES ($1, $2, $3::jsonb, $4, NOW())
         ON CONFLICT (collection, doc_id) DO NOTHING`,
        [collectionName, docId, JSON.stringify(clean), sortMs],
        PG_WRITE_TIMEOUT_MS
      );
    } catch {
      // silent best-effort self-heal
    }
  })();
}

export async function fsListCollection<T extends Record<string, unknown>>(
  collectionName: string,
  pageSize = 200,
  orderBy?: string,
  maxPages = 5
): Promise<T[] | null> {
  const pgTargets = getPostgresTargets();
  if (pgTargets.length > 0) {
    const ordered = getOrderedTargetsForRead(pgTargets);
    const cappedPages = Math.max(1, Math.min(25, Math.round(maxPages || 5)));
    const limit = Math.min(2500, Math.max(1, Math.round(pageSize * cappedPages)));
    let firstEmptyResult: T[] | null = null;

    for (const target of ordered) {
      try {
        const ready = await ensureTargetSchema(target);
        if (!ready) continue;
        const rows = await runTargetQuery(
          target,
          `SELECT data FROM cbebirr_documents
           WHERE collection = $1
           ORDER BY sort_ms DESC, updated_at DESC
           LIMIT $2`,
          [collectionName, limit],
          PG_READ_TIMEOUT_MS
        );
        const docs = rows
          .map((r) => (r && typeof r.data === 'object' ? (r.data as T) : null))
          .filter((d): d is T => d !== null);

        if (orderBy && docs.length > 0) {
          const parts = orderBy.trim().split(/\s+/);
          const field = parts[0];
          const desc = (parts[1] || 'asc').toLowerCase() === 'desc';
          if (field && /^[a-zA-Z0-9_]+$/.test(field)) {
            docs.sort((a, b) => {
              const av = Number((a as Record<string, unknown>)[field] ?? 0);
              const bv = Number((b as Record<string, unknown>)[field] ?? 0);
              if (!Number.isNaN(av) && !Number.isNaN(bv) && av !== bv) {
                return desc ? bv - av : av - bv;
              }
              return 0;
            });
          }
        }

        if (docs.length > 0) {
          return docs;
        }
        if (firstEmptyResult === null) {
          firstEmptyResult = docs;
        }
      } catch (err) {
        console.error(`[postgres-db:${target.id}] fsListCollection ${collectionName} error:`, sanitizeDbErrorMessage(err));
      }
    }

    // Fall back to Firestore if Postgres had no rows or failed
    if (parseServiceAccountFromEnv()) {
      const fsDocs = await firestoreListCollection<T>(collectionName, pageSize, orderBy, maxPages);
      if (fsDocs && fsDocs.length > 0) return fsDocs;
    }

    return firstEmptyResult;
  }

  return firestoreListCollection<T>(collectionName, pageSize, orderBy, maxPages);
}

export async function fsGetDocument<T extends Record<string, unknown>>(
  collectionName: string,
  docId: string
): Promise<T | null> {
  const pgTargets = getPostgresTargets();
  if (pgTargets.length > 0) {
    const ordered = getOrderedTargetsForRead(pgTargets);
    const missingHealthyTargets: PgTargetClient[] = [];

    for (const target of ordered) {
      try {
        const ready = await ensureTargetSchema(target);
        if (!ready) continue;
        const rows = await runTargetQuery(
          target,
          `SELECT data FROM cbebirr_documents
           WHERE collection = $1 AND doc_id = $2
           LIMIT 1`,
          [collectionName, docId],
          PG_READ_TIMEOUT_MS
        );
        const first = rows[0];
        if (first && first.data && typeof first.data === 'object') {
          const doc = first.data as T;
          // Best-effort self-heal into any earlier healthy target that was missing this row
          for (const missingTarget of missingHealthyTargets) {
            backfillTargetInBackground(missingTarget, collectionName, docId, doc);
          }
          return doc;
        }
        missingHealthyTargets.push(target);
      } catch (err) {
        console.error(`[postgres-db:${target.id}] fsGetDocument ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
      }
    }

    // Fallback to Firestore if configured and Postgres missed/failed
    if (parseServiceAccountFromEnv()) {
      const fsDoc = await firestoreGetDocument<T>(collectionName, docId);
      if (fsDoc) {
        for (const missingTarget of missingHealthyTargets) {
          backfillTargetInBackground(missingTarget, collectionName, docId, fsDoc);
        }
        return fsDoc;
      }
    }

    return null;
  }

  return firestoreGetDocument<T>(collectionName, docId);
}

export async function fsSetDocument(
  collectionName: string,
  docId: string,
  data: Record<string, unknown>
): Promise<boolean> {
  const pgTargets = getPostgresTargets();
  const hasFs = Boolean(parseServiceAccountFromEnv());
  if (pgTargets.length === 0 && !hasFs) return false;

  const writeTasks: Array<Promise<boolean>> = [];

  if (pgTargets.length > 0) {
    const clean = normalizeJsonObject(data);
    const jsonStr = JSON.stringify(clean);
    const sortMs = extractSortMs(clean, true);

    for (const target of pgTargets) {
      writeTasks.push(
        (async () => {
          try {
            const ready = await ensureTargetSchema(target);
            if (!ready) return false;
            await runTargetQuery(
              target,
              `INSERT INTO cbebirr_documents (collection, doc_id, data, sort_ms, updated_at)
               VALUES ($1, $2, $3::jsonb, $4, NOW())
               ON CONFLICT (collection, doc_id)
               DO UPDATE SET
                 data = EXCLUDED.data,
                 sort_ms = EXCLUDED.sort_ms,
                 updated_at = NOW()`,
              [collectionName, docId, jsonStr, sortMs],
              PG_WRITE_TIMEOUT_MS
            );
            return true;
          } catch (err) {
            console.error(`[postgres-db:${target.id}] fsSetDocument ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
            return false;
          }
        })()
      );
    }
  }

  if (hasFs) {
    writeTasks.push(firestoreSetDocument(collectionName, docId, data));
  }

  const results = await Promise.allSettled(writeTasks);
  return results.some((r) => r.status === 'fulfilled' && r.value === true);
}

export async function fsPatchFields(
  collectionName: string,
  docId: string,
  data: Record<string, unknown>
): Promise<boolean> {
  const pgTargets = getPostgresTargets();
  const hasFs = Boolean(parseServiceAccountFromEnv());
  if (pgTargets.length === 0 && !hasFs) return false;

  const writeTasks: Array<Promise<boolean>> = [];

  if (pgTargets.length > 0) {
    const clean = normalizeJsonObject(data);
    if (Object.keys(clean).length === 0) return true;
    const jsonStr = JSON.stringify(clean);
    const patchSortMs = extractSortMs(clean, false);

    for (const target of pgTargets) {
      writeTasks.push(
        (async () => {
          try {
            const ready = await ensureTargetSchema(target);
            if (!ready) return false;
            const rows = await runTargetQuery(
              target,
              `UPDATE cbebirr_documents
               SET data = data || $3::jsonb,
                   sort_ms = GREATEST(sort_ms, $4),
                   updated_at = NOW()
               WHERE collection = $1 AND doc_id = $2
               RETURNING doc_id`,
              [collectionName, docId, jsonStr, patchSortMs],
              PG_WRITE_TIMEOUT_MS
            );
            return rows.length > 0;
          } catch (err) {
            console.error(`[postgres-db:${target.id}] fsPatchFields ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
            return false;
          }
        })()
      );
    }
  }

  if (hasFs) {
    writeTasks.push(firestorePatchFields(collectionName, docId, data));
  }

  const results = await Promise.allSettled(writeTasks);
  return results.some((r) => r.status === 'fulfilled' && r.value === true);
}

export async function fsDeleteDocument(
  collectionName: string,
  docId: string
): Promise<boolean> {
  const pgTargets = getPostgresTargets();
  const hasFs = Boolean(parseServiceAccountFromEnv());
  if (pgTargets.length === 0 && !hasFs) return false;

  const deleteTasks: Array<Promise<boolean>> = [];

  for (const target of pgTargets) {
    deleteTasks.push(
      (async () => {
        try {
          const ready = await ensureTargetSchema(target);
          if (!ready) return false;
          await runTargetQuery(
            target,
            `DELETE FROM cbebirr_documents
             WHERE collection = $1 AND doc_id = $2`,
            [collectionName, docId],
            PG_WRITE_TIMEOUT_MS
          );
          return true;
        } catch (err) {
          console.error(`[postgres-db:${target.id}] fsDeleteDocument ${collectionName}/${docId} error:`, sanitizeDbErrorMessage(err));
          return false;
        }
      })()
    );
  }

  if (hasFs) {
    deleteTasks.push(firestoreDeleteDocument(collectionName, docId));
  }

  const results = await Promise.allSettled(deleteTasks);
  return results.some((r) => r.status === 'fulfilled' && r.value === true);
}
