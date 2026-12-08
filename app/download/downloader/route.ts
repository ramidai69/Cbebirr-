import { readApkMeta, serveApkResponse } from '@/lib/apkDownload';

export const dynamic = 'force-dynamic';
export const revalidate = 0;

function getDownloaderVersionTag(): string {
  const meta = readApkMeta();
  const sha = (meta?.downloaderApkSha256 || meta?.webStamp || '').slice(0, 12);
  return sha ? `${meta?.downloaderVersionCode || 'v'}-${sha}` : String(Date.now());
}

export async function GET() {
  return serveApkResponse({
    localFilename: 'DownloadAPK.apk',
    downloadFilename: 'DownloadAPK.apk',
    versionTag: getDownloaderVersionTag(),
    method: 'GET',
  });
}

export async function HEAD() {
  return serveApkResponse({
    localFilename: 'DownloadAPK.apk',
    downloadFilename: 'DownloadAPK.apk',
    versionTag: getDownloaderVersionTag(),
    method: 'HEAD',
  });
}
