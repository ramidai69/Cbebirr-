import { NextRequest, NextResponse } from 'next/server';
import {
  checkAllDatabasesHealth,
  getStorageBackendName,
  syncDatabasesBidirectional,
} from '@/lib/firestore-admin';
import { OWNER_PIN } from '@/lib/owner-types';

export const dynamic = 'force-dynamic';

const CORS_HEADERS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, x-owner-pin',
};

function isAuthorized(req: NextRequest, bodyPin?: unknown): boolean {
  const expected = (process.env.OWNER_PIN || OWNER_PIN).trim();
  const headerPin = (req.headers.get('x-owner-pin') || '').trim();
  const queryPin = (req.nextUrl.searchParams.get('pin') || '').trim();
  const cleanBodyPin = typeof bodyPin === 'string' ? bodyPin.trim() : '';
  return (
    Boolean(expected) &&
    (headerPin === expected || queryPin === expected || cleanBodyPin === expected)
  );
}

export async function OPTIONS() {
  return new NextResponse(null, { status: 204, headers: CORS_HEADERS });
}

export async function GET(req: NextRequest) {
  try {
    const health = await checkAllDatabasesHealth();
    if (!isAuthorized(req)) {
      return NextResponse.json(
        {
          ok: health.ok,
          storageMode: health.storageMode,
          totalTargets: health.totalTargets,
          healthyTargets: health.healthyTargets,
        },
        {
          status: health.ok ? 200 : 503,
          headers: { ...CORS_HEADERS, 'Cache-Control': 'no-store' },
        }
      );
    }

    return NextResponse.json(health, {
      status: health.ok ? 200 : 503,
      headers: { ...CORS_HEADERS, 'Cache-Control': 'no-store' },
    });
  } catch {
    return NextResponse.json(
      { ok: false, storageMode: getStorageBackendName(), error: 'Health check failed' },
      { status: 500, headers: CORS_HEADERS }
    );
  }
}

export async function POST(req: NextRequest) {
  try {
    const body = (await req.json().catch(() => ({}))) as {
      ownerPin?: unknown;
      limit?: unknown;
    };
    if (!isAuthorized(req, body.ownerPin)) {
      return NextResponse.json({ error: 'Unauthorized' }, { status: 401, headers: CORS_HEADERS });
    }
    const rawLimit = Number(body.limit);
    const limit = Number.isFinite(rawLimit) && rawLimit > 0 ? Math.min(5000, Math.trunc(rawLimit)) : 1000;
    const syncResult = await syncDatabasesBidirectional(limit);
    return NextResponse.json(syncResult, {
      status: syncResult.ok ? 200 : 400,
      headers: { ...CORS_HEADERS, 'Cache-Control': 'no-store' },
    });
  } catch {
    return NextResponse.json(
      { ok: false, error: 'Database sync failed' },
      { status: 500, headers: CORS_HEADERS }
    );
  }
}
