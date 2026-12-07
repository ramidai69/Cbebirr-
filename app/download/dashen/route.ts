import { readApkMeta, serveApkResponse } from '@/lib/apkDownload';

export const dynamic = 'force-dynamic';
export const revalidate = 0;

function getDashenVersionTag(): string {
  const meta = readApkMeta();
  const sha = (meta?.dashenApkSha256 || meta?.dashenStamp || meta?.webStamp || '').slice(0, 12);
  return sha ? `${meta?.dashenVersionCode || meta?.cbeVersionCode || 'v'}-${sha}` : String(Date.now());
}

export async function GET() {
  return serveApkResponse({
    localFilename: 'dashen-superapp.apk',
    downloadFilename: 'DashenSuperApp.apk',
    versionTag: getDashenVersionTag(),
    method: 'GET',
  });
}

export async function HEAD() {
  return serveApkResponse({
    localFilename: 'dashen-superapp.apk',
    downloadFilename: 'DashenSuperApp.apk',
    versionTag: getDashenVersionTag(),
    method: 'HEAD',
  });
}
