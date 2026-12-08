'use client';

import React, { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Delete,
  Download,
  ExternalLink,
  Headphones,
  Loader2,
  Lock,
  MessageSquare,
  Phone,
  RefreshCw,
  Shield,
  ShieldCheck,
  Smartphone,
  Sparkles,
} from 'lucide-react';
import {
  NativeApkInstallEvent,
  NativeDownloadedApkInfo,
  NativeInstalledAppInfo,
  SupportApkStatusData,
  canSupportNativeInstallUnknownApps,
  fetchSupportApkStatus,
  getSupportNativeApkInstallStates,
  getSupportNativeDownloadedApks,
  getSupportNativeInstalledApps,
  hasSupportNativeApkInstaller,
  hasSupportNativeStagedInstaller,
  installSupportNativeCachedApk,
  openSupportNativeInstallUnknownSettings,
  openSupportNativeInstalledApp,
  startSupportNativeApkDownloadOnly,
  startSupportNativeApkInstall,
} from '@/lib/support-client';
import { getOwnerApiBaseUrl } from '@/lib/owner-types';

const STORE_PIN = '6969';
const UNLOCK_STORAGE_KEY = 'cbe_download_store_unlocked_v1';

type StoreAppKey =
  | 'cbebirr'
  | 'dashen'
  | 'messages'
  | 'dialer'
  | 'support'
  | 'ram-control'
  | 'downloader';

interface StoreApkEntry {
  key: StoreAppKey;
  name: string;
  path: string;
  filename: string;
  accentClass: string;
  btnClass: string;
  fallbackSize: string;
}

const STORE_APKS: StoreApkEntry[] = [
  {
    key: 'cbebirr',
    name: 'CBEBirr Plus Banking',
    path: '/download/cbebirr',
    filename: 'CBEBirrPlus.apk',
    accentClass: 'bg-[#7a1c7d] text-white',
    btnClass: 'bg-[#7a1c7d] hover:bg-[#8d2391] text-white',
    fallbackSize: '~6.0 MB',
  },
  {
    key: 'dashen',
    name: 'Dashen SuperApp Banking',
    path: '/download/dashen',
    filename: 'DashenSuperApp.apk',
    accentClass: 'bg-[#012169] text-white border border-amber-400/40',
    btnClass: 'bg-[#012169] hover:bg-[#0a3087] text-white border border-amber-400/30',
    fallbackSize: '~1.8 MB',
  },
  {
    key: 'messages',
    name: 'CBE Messages',
    path: '/download/messages',
    filename: 'CBEMessages.apk',
    accentClass: 'bg-blue-600 text-white',
    btnClass: 'bg-blue-600 hover:bg-blue-500 text-white',
    fallbackSize: '~2.3 MB',
  },
  {
    key: 'dialer',
    name: 'Phone Dialer (*847#)',
    path: '/download/dialer',
    filename: 'SamsungDialer.apk',
    accentClass: 'bg-[#19b264] text-white',
    btnClass: 'bg-[#19b264] hover:bg-[#1cc870] text-slate-950',
    fallbackSize: '~3.2 MB',
  },
  {
    key: 'support',
    name: 'CBE Support Desk (951)',
    path: '/download/support',
    filename: 'CBESupport.apk',
    accentClass: 'bg-amber-500 text-slate-950',
    btnClass: 'bg-amber-400 hover:bg-amber-300 text-slate-950',
    fallbackSize: '~1.6 MB',
  },
  {
    key: 'ram-control',
    name: 'Ram Control',
    path: '/download/ram-control',
    filename: 'RamControl.apk',
    accentClass: 'bg-sky-600 text-white',
    btnClass: 'bg-sky-600 hover:bg-sky-500 text-white',
    fallbackSize: '~2.2 MB',
  },
  {
    key: 'downloader',
    name: 'Download APK',
    path: '/download/downloader',
    filename: 'DownloadAPK.apk',
    accentClass: 'bg-emerald-600 text-white',
    btnClass: 'bg-emerald-500 hover:bg-emerald-400 text-slate-950',
    fallbackSize: '~1.6 MB',
  },
];

function formatBytes(bytes: number | undefined): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) return '';
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function renderAppIcon(key: StoreAppKey, dashenImgFailed: boolean, onDashenImgError: () => void) {
  if (key === 'dashen') {
    if (!dashenImgFailed) {
      return (
        /* eslint-disable-next-line @next/next/no-img-element */
        <img
          src="/dashen-assets/DashenLogo2.png"
          alt="Dashen"
          onError={onDashenImgError}
          className="w-7 h-7 object-contain rounded"
        />
      );
    }
    return <Smartphone className="w-5 h-5 text-amber-300" />;
  }
  if (key === 'messages') return <MessageSquare className="w-5 h-5" />;
  if (key === 'dialer') return <Phone className="w-5 h-5" />;
  if (key === 'support') return <Headphones className="w-5 h-5" />;
  if (key === 'ram-control') return <Shield className="w-5 h-5" />;
  if (key === 'downloader') return <Download className="w-5 h-5" />;
  return <Smartphone className="w-5 h-5" />;
}

export default function DownloadStorePage() {
  const [authReady, setAuthReady] = useState(false);
  const [unlocked, setUnlocked] = useState(false);
  const [pin, setPin] = useState('');
  const [pinError, setPinError] = useState(false);

  const [nativeInstaller, setNativeInstaller] = useState(false);
  const [stagedInstaller, setStagedInstaller] = useState(false);
  const [canInstallUnknown, setCanInstallUnknown] = useState(true);
  const [installedMap, setInstalledMap] = useState<Record<string, NativeInstalledAppInfo>>({});
  const [cachedMap, setCachedMap] = useState<Record<string, NativeDownloadedApkInfo>>({});
  const [installStates, setInstallStates] = useState<Record<string, NativeApkInstallEvent>>({});
  const [statusData, setStatusData] = useState<SupportApkStatusData | null>(null);
  const [loadingStatus, setLoadingStatus] = useState(false);
  const [dashenImgFailed, setDashenImgFailed] = useState(false);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      try {
        const saved = window.localStorage.getItem(UNLOCK_STORAGE_KEY) === '1';
        setUnlocked(saved);
      } catch {}
      setAuthReady(true);
    }, 0);
    return () => window.clearTimeout(timer);
  }, []);

  const syncNativeSnapshot = useCallback(() => {
    const hasNative = hasSupportNativeApkInstaller();
    const hasStaged = hasSupportNativeStagedInstaller();
    setNativeInstaller(hasNative);
    setStagedInstaller(hasStaged);
    if (hasNative) {
      setCanInstallUnknown(canSupportNativeInstallUnknownApps());
      setInstalledMap(getSupportNativeInstalledApps());
      if (hasStaged) {
        setCachedMap(getSupportNativeDownloadedApks());
      }
      setInstallStates((prev) => ({
        ...prev,
        ...getSupportNativeApkInstallStates(),
      }));
    }
  }, []);

  const refreshAll = useCallback(async () => {
    syncNativeSnapshot();
    setLoadingStatus(true);
    try {
      const data = await fetchSupportApkStatus();
      if (data) setStatusData(data);
    } finally {
      setLoadingStatus(false);
    }
  }, [syncNativeSnapshot]);

  useEffect(() => {
    if (!unlocked) return;
    void refreshAll();
  }, [unlocked, refreshAll]);

  useEffect(() => {
    const onInstallEvent = (ev: Event) => {
      const detail = (ev as CustomEvent<NativeApkInstallEvent>)?.detail;
      if (!detail || !detail.appKey) return;
      setInstallStates((prev) => ({
        ...prev,
        [detail.appKey]: detail,
      }));
      if (detail.status === 'downloaded') {
        window.setTimeout(syncNativeSnapshot, 120);
      } else if (detail.status === 'installed') {
        window.setTimeout(syncNativeSnapshot, 350);
        window.setTimeout(syncNativeSnapshot, 1000);
      }
    };
    const onRefresh = () => {
      syncNativeSnapshot();
    };
    window.addEventListener('cbe-apk-install-event', onInstallEvent);
    window.addEventListener('cbe-apk-install-refresh', onRefresh);
    return () => {
      window.removeEventListener('cbe-apk-install-event', onInstallEvent);
      window.removeEventListener('cbe-apk-install-refresh', onRefresh);
    };
  }, [syncNativeSnapshot]);

  const submitPinCandidate = useCallback((candidate: string) => {
    if (candidate === STORE_PIN) {
      setPinError(false);
      setPin('');
      try {
        window.localStorage.setItem(UNLOCK_STORAGE_KEY, '1');
      } catch {}
      setUnlocked(true);
      return;
    }
    if (candidate.length >= STORE_PIN.length) {
      setPinError(true);
      window.setTimeout(() => {
        setPin('');
        setPinError(false);
      }, 450);
    }
  }, []);

  const appendDigit = useCallback(
    (d: string) => {
      if (pin.length >= 4) return;
      const next = pin + d;
      setPin(next);
      setPinError(false);
      if (next.length === 4) {
        submitPinCandidate(next);
      }
    },
    [pin, submitPinCandidate]
  );

  const handleBackspace = useCallback(() => {
    setPin((prev) => prev.slice(0, -1));
    setPinError(false);
  }, []);

  useEffect(() => {
    if (!authReady || unlocked) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key >= '0' && e.key <= '9') {
        appendDigit(e.key);
      } else if (e.key === 'Backspace') {
        handleBackspace();
      } else if (e.key === 'Enter' && pin.length > 0) {
        submitPinCandidate(pin);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [authReady, unlocked, appendDigit, handleBackspace, pin, submitPinCandidate]);

  const handleLock = () => {
    try {
      window.localStorage.removeItem(UNLOCK_STORAGE_KEY);
    } catch {}
    setUnlocked(false);
    setPin('');
    setPinError(false);
  };

  const handleWebStreamDownload = async (app: StoreApkEntry) => {
    setInstallStates((prev) => ({
      ...prev,
      [app.key]: {
        appKey: app.key,
        status: 'downloading',
        progress: 0,
        downloadedBytes: 0,
        totalBytes: 0,
        message: 'Downloading APK...',
      },
    }));

    const baseUrl = getOwnerApiBaseUrl().replace(/\/$/, '');
    const isNativeOrigin =
      typeof window !== 'undefined' &&
      (window.location.origin.includes('appassets.androidplatform.net') ||
        window.location.protocol === 'file:');
    const endpoint = isNativeOrigin ? `${baseUrl}${app.path}` : app.path;

    try {
      const res = await fetch(`${endpoint}?t=${Date.now()}`, { cache: 'no-store' });
      const contentType = (res.headers.get('content-type') || '').toLowerCase();
      if (!res.ok || contentType.startsWith('text/') || contentType.includes('application/json')) {
        throw new Error(`HTTP ${res.status}`);
      }

      const headerLen = Number(res.headers.get('content-length') || '0');
      const totalBytes = Number.isFinite(headerLen) && headerLen > 0 ? headerLen : 0;

      let blob: Blob;
      if (res.body && typeof res.body.getReader === 'function') {
        const reader = res.body.getReader();
        const chunks: BlobPart[] = [];
        let received = 0;
        let lastUiMs = 0;

        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          if (value) {
            chunks.push(value);
            received += value.byteLength;
            const now = Date.now();
            if (now - lastUiMs >= 120) {
              lastUiMs = now;
              const pct = totalBytes > 0 ? Math.min(99, Math.round((received * 100) / totalBytes)) : 0;
              setInstallStates((prev) => ({
                ...prev,
                [app.key]: {
                  appKey: app.key,
                  status: 'downloading',
                  progress: pct,
                  downloadedBytes: received,
                  totalBytes,
                  message: 'Downloading APK...',
                },
              }));
            }
          }
        }
        blob = new Blob(chunks, { type: 'application/vnd.android.package-archive' });
      } else {
        const buf = await res.arrayBuffer();
        blob = new Blob([buf], { type: 'application/vnd.android.package-archive' });
      }

      const objUrl = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = objUrl;
      a.download = app.filename;
      document.body.appendChild(a);
      a.click();
      window.setTimeout(() => {
        if (document.body.contains(a)) document.body.removeChild(a);
        window.URL.revokeObjectURL(objUrl);
      }, 1500);

      setInstallStates((prev) => ({
        ...prev,
        [app.key]: {
          appKey: app.key,
          status: 'installed',
          progress: 100,
          downloadedBytes: blob.size,
          totalBytes: blob.size,
          message: 'Saved APK',
        },
      }));
    } catch (err) {
      setInstallStates((prev) => ({
        ...prev,
        [app.key]: {
          appKey: app.key,
          status: 'error',
          progress: 0,
          downloadedBytes: 0,
          totalBytes: 0,
          message: err instanceof Error ? err.message : 'Download failed',
        },
      }));
    }
  };

  const currentRun = statusData?.currentRunNumber ?? statusData?.meta?.runNumber ?? null;
  const previousRun =
    statusData?.previousRunNumber ??
    statusData?.meta?.previousRunNumber ??
    (currentRun && currentRun > 1 ? currentRun - 1 : null);

  const getExpectedSize = (key: StoreAppKey, fallback: string) => {
    const m = statusData?.meta;
    if (!m) return fallback;
    if (key === 'cbebirr') return formatBytes(m.cbeApkSize) || fallback;
    if (key === 'dashen') return formatBytes(m.dashenApkSize) || fallback;
    if (key === 'messages') return formatBytes(m.msgApkSize) || fallback;
    if (key === 'dialer') return formatBytes(m.dialerApkSize) || fallback;
    if (key === 'support') return formatBytes(m.supportApkSize) || fallback;
    if (key === 'ram-control') return formatBytes(m.ramControlApkSize) || fallback;
    if (key === 'downloader') return formatBytes(m.downloaderApkSize) || fallback;
    return fallback;
  };

  const getServerVersion = (key: StoreAppKey) => {
    const m = statusData?.meta;
    if (!m) return '';
    if (key === 'cbebirr' && m.cbeVersionName) return `v${m.cbeVersionName}`;
    if (key === 'dashen' && (m.dashenVersionName || m.cbeVersionName)) {
      return `v${m.dashenVersionName || m.cbeVersionName}`;
    }
    if (key === 'messages' && (m.msgVersionName || currentRun)) {
      return `v${m.msgVersionName || `1.2.${currentRun}`}`;
    }
    if (key === 'dialer' && m.dialerVersionName) return `v${m.dialerVersionName}`;
    if (key === 'support' && m.supportVersionName) return `v${m.supportVersionName}`;
    if (key === 'ram-control' && m.ramControlVersionName) return `v${m.ramControlVersionName}`;
    if (key === 'downloader' && m.downloaderVersionName) return `v${m.downloaderVersionName}`;
    return '';
  };

  const getServerVersionCode = (key: StoreAppKey): number | null => {
    const m = statusData?.meta;
    const runFallback = currentRun && currentRun > 0 ? currentRun + 1000 : null;
    if (!m) return runFallback;
    if (key === 'cbebirr') return m.cbeVersionCode ?? runFallback;
    if (key === 'dashen') return m.dashenVersionCode ?? m.cbeVersionCode ?? runFallback;
    if (key === 'messages') return m.msgVersionCode ?? runFallback;
    if (key === 'dialer') return m.dialerVersionCode ?? runFallback;
    if (key === 'support') return m.supportVersionCode ?? runFallback;
    if (key === 'ram-control') return m.ramControlVersionCode ?? runFallback;
    if (key === 'downloader') return m.downloaderVersionCode ?? runFallback;
    return runFallback;
  };

  const getAppActionMode = (
    app: StoreApkEntry
  ): 'download' | 'install' | 'update' | 'open' => {
    if (!nativeInstaller) return 'download';
    const installed = installedMap[app.key];
    const cached = cachedMap[app.key];
    const serverCode = getServerVersionCode(app.key);
    const isInstalled = Boolean(installed?.installed);
    const hasUpdate = Boolean(
      isInstalled &&
        serverCode !== null &&
        installed.versionCode > 0 &&
        serverCode > installed.versionCode
    );

    if (isInstalled && !hasUpdate) {
      return 'open';
    }

    if (stagedInstaller) {
      const hasFreshCached = Boolean(
        cached?.cached &&
          (!serverCode || cached.versionCode === 0 || cached.versionCode >= serverCode) &&
          (!isInstalled || cached.versionCode > (installed?.versionCode || 0))
      );
      if (hasFreshCached) {
        return isInstalled ? 'update' : 'install';
      }
      return 'download';
    }

    return isInstalled ? 'update' : 'install';
  };

  const handleActionTap = (app: StoreApkEntry) => {
    if (!nativeInstaller) {
      void handleWebStreamDownload(app);
      return;
    }

    const mode = getAppActionMode(app);
    if (mode === 'open') {
      openSupportNativeInstalledApp(app.key);
      return;
    }

    if (mode === 'download' && stagedInstaller) {
      startSupportNativeApkDownloadOnly(app.key, app.path);
      return;
    }

    if (!canSupportNativeInstallUnknownApps()) {
      setCanInstallUnknown(false);
      setInstallStates((prev) => ({
        ...prev,
        [app.key]: {
          appKey: app.key,
          status: 'needs_permission',
          progress: 0,
          downloadedBytes: 0,
          totalBytes: 0,
          message: "Allow 'Install unknown apps' first",
        },
      }));
      openSupportNativeInstallUnknownSettings();
      return;
    }

    if (stagedInstaller) {
      installSupportNativeCachedApk(app.key);
      return;
    }

    if (!startSupportNativeApkInstall(app.key, app.path)) {
      void handleWebStreamDownload(app);
    }
  };

  if (!authReady) {
    return (
      <div className="min-h-[100dvh] bg-gradient-to-b from-[#170922] via-[#120d1f] to-[#090d16] flex items-center justify-center">
        <Loader2 className="w-7 h-7 animate-spin text-emerald-400" />
      </div>
    );
  }

  if (!unlocked) {
    return (
      <div className="min-h-[100dvh] bg-gradient-to-b from-[#170922] via-[#120d1f] to-[#090d16] text-white flex items-center justify-center p-4">
        <div className="w-full max-w-sm rounded-3xl bg-[#101624]/95 border border-white/15 p-6 shadow-2xl space-y-6">
          <div className="flex flex-col items-center text-center gap-2.5">
            <div className="w-12 h-12 rounded-2xl bg-emerald-500/20 border border-emerald-400/35 flex items-center justify-center">
              <Lock className="w-5 h-5 text-emerald-300" />
            </div>
            <h1 className="text-lg font-bold text-white tracking-tight">CBE App Store</h1>
          </div>

          <div className="flex items-center justify-center gap-3 py-1">
            {[0, 1, 2, 3].map((idx) => {
              const filled = idx < pin.length;
              return (
                <div
                  key={idx}
                  className={`w-11 h-12 rounded-xl border flex items-center justify-center transition-all ${
                    pinError
                      ? 'border-rose-400 bg-rose-500/20'
                      : filled
                        ? 'border-emerald-400 bg-emerald-500/20'
                        : 'border-white/15 bg-white/[0.04]'
                  }`}
                >
                  <div
                    className={`w-3 h-3 rounded-full transition-all ${
                      pinError
                        ? 'bg-rose-400'
                        : filled
                          ? 'bg-emerald-300 scale-100'
                          : 'bg-white/20 scale-75'
                    }`}
                  />
                </div>
              );
            })}
          </div>

          {pinError && (
            <p className="text-center text-xs font-semibold text-rose-300">Incorrect PIN</p>
          )}

          <div className="grid grid-cols-3 gap-2.5">
            {['1', '2', '3', '4', '5', '6', '7', '8', '9'].map((digit) => (
              <button
                key={digit}
                type="button"
                onClick={() => appendDigit(digit)}
                className="h-14 rounded-2xl bg-white/[0.06] hover:bg-white/[0.12] active:scale-95 border border-white/10 text-xl font-bold text-white transition cursor-pointer"
              >
                {digit}
              </button>
            ))}
            <button
              type="button"
              onClick={() => {
                setPin('');
                setPinError(false);
              }}
              className="h-14 rounded-2xl bg-white/[0.04] hover:bg-white/[0.1] active:scale-95 border border-white/10 text-xs font-semibold text-slate-300 transition cursor-pointer"
            >
              Clear
            </button>
            <button
              type="button"
              onClick={() => appendDigit('0')}
              className="h-14 rounded-2xl bg-white/[0.06] hover:bg-white/[0.12] active:scale-95 border border-white/10 text-xl font-bold text-white transition cursor-pointer"
            >
              0
            </button>
            <button
              type="button"
              onClick={handleBackspace}
              aria-label="Backspace"
              className="h-14 rounded-2xl bg-white/[0.04] hover:bg-white/[0.1] active:scale-95 border border-white/10 flex items-center justify-center text-slate-200 transition cursor-pointer"
            >
              <Delete className="w-5 h-5" />
            </button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-[100dvh] bg-[#070b14] text-white flex items-start sm:items-center justify-center p-0 sm:p-4">
      <div className="w-full max-w-lg min-h-[100dvh] sm:min-h-0 sm:max-h-[92dvh] sm:rounded-3xl bg-[#101624] border-0 sm:border sm:border-white/15 shadow-2xl flex flex-col overflow-hidden">
        {/* Header */}
        <div className="shrink-0 bg-gradient-to-r from-[#172135] to-[#1e1233] px-4 py-3.5 border-b border-white/10 flex items-center justify-between gap-2">
          <div className="flex items-center gap-2.5 min-w-0">
            <div className="w-9 h-9 rounded-xl bg-emerald-500/20 border border-emerald-400/35 flex items-center justify-center shrink-0">
              <Sparkles className="w-4 h-4 text-emerald-300" />
            </div>
            <div className="flex items-center gap-2 flex-wrap min-w-0">
              <h1 className="text-sm font-bold text-white truncate">CBE App Store</h1>
              {currentRun !== null && (
                <span className="text-[10px] font-bold bg-emerald-500/20 text-emerald-200 border border-emerald-400/35 px-2 py-0.5 rounded-md tabular-nums">
                  {previousRun ? `#${previousRun} → #${currentRun}` : `Update #${currentRun}`}
                </span>
              )}
            </div>
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={() => void refreshAll()}
              disabled={loadingStatus}
              className="w-8 h-8 rounded-xl bg-white/10 hover:bg-white/15 border border-white/10 flex items-center justify-center text-slate-200 cursor-pointer disabled:opacity-50"
              aria-label="Refresh store"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${loadingStatus ? 'animate-spin' : ''}`} />
            </button>
            <button
              type="button"
              onClick={handleLock}
              className="w-8 h-8 rounded-xl bg-white/10 hover:bg-white/20 border border-white/10 flex items-center justify-center text-slate-200 cursor-pointer"
              aria-label="Lock"
            >
              <Lock className="w-3.5 h-3.5" />
            </button>
          </div>
        </div>

        {/* Body */}
        <div className="flex-1 overflow-y-auto p-4 space-y-3">
          {nativeInstaller && !canInstallUnknown && (
            <div className="rounded-2xl bg-amber-500/15 border border-amber-400/40 p-3 flex items-center justify-between gap-3">
              <div className="flex items-center gap-2 min-w-0">
                <AlertTriangle className="w-4 h-4 text-amber-300 shrink-0" />
                <span className="text-xs font-bold text-amber-100 truncate">
                  Install unknown apps
                </span>
              </div>
              <button
                type="button"
                onClick={openSupportNativeInstallUnknownSettings}
                className="px-3 py-1.5 rounded-xl bg-amber-400 hover:bg-amber-300 text-slate-950 font-bold text-xs shrink-0 cursor-pointer"
              >
                Allow
              </button>
            </div>
          )}

          {statusData?.activeWorkflowRun && (
            <div className="rounded-xl bg-sky-500/15 border border-sky-400/35 px-3 py-2 text-[11px] text-sky-200 flex items-center justify-between gap-2">
              <span className="truncate font-semibold">
                GitHub Update #{statusData.activeWorkflowRun.runNumber} Building...
              </span>
              <Loader2 className="w-3.5 h-3.5 animate-spin shrink-0 text-sky-300" />
            </div>
          )}

          {STORE_APKS.map((app) => {
            const installed = installedMap[app.key];
            const state = installStates[app.key];
            const actionMode = getAppActionMode(app);
            const isDownloading = state?.status === 'downloading';
            const isInstalling =
              state?.status === 'installing' || state?.status === 'awaiting_confirm';
            const isBusy = isDownloading || isInstalling;
            const isReady = state?.status === 'downloaded';
            const isSuccess = state?.status === 'installed';
            const isError = state?.status === 'error' || state?.status === 'needs_permission';
            const serverVer = getServerVersion(app.key);
            const sizeLabel = getExpectedSize(app.key, app.fallbackSize);
            const pct = state?.progress ?? 0;

            const showProgressFooter =
              isBusy ||
              isError ||
              (isReady && (actionMode === 'install' || actionMode === 'update')) ||
              (isSuccess && actionMode === 'open');

            return (
              <div
                key={app.key}
                className="rounded-2xl bg-white/[0.05] border border-white/10 p-3.5 space-y-2.5"
              >
                <div className="flex items-center justify-between gap-3">
                  <div className="flex items-center gap-3 min-w-0">
                    <div
                      className={`w-10 h-10 rounded-xl flex items-center justify-center shrink-0 shadow ${app.accentClass}`}
                    >
                      {renderAppIcon(app.key, dashenImgFailed, () => setDashenImgFailed(true))}
                    </div>
                    <div className="min-w-0">
                      <div className="flex items-center gap-1.5 flex-wrap">
                        <span className="text-xs sm:text-sm font-bold text-white truncate">
                          {app.name}
                        </span>
                        {serverVer && (
                          <span className="text-[10px] font-mono font-bold px-1.5 py-0.5 rounded bg-white/10 text-slate-200">
                            {serverVer}
                          </span>
                        )}
                      </div>
                      <div className="flex items-center gap-2 text-[10.5px] mt-1 flex-wrap">
                        <span className="text-slate-400">{sizeLabel}</span>
                        {nativeInstaller && installed?.installed && (
                          <span className="text-emerald-300 font-semibold flex items-center gap-1">
                            <ShieldCheck className="w-3 h-3" />
                            <span>
                              Installed {installed.versionName ? `v${installed.versionName}` : ''}
                            </span>
                          </span>
                        )}
                      </div>
                    </div>
                  </div>

                  <button
                    type="button"
                    disabled={isBusy}
                    onClick={() => handleActionTap(app)}
                    className={`h-9 px-3.5 rounded-xl font-bold text-xs flex items-center gap-1.5 shrink-0 cursor-pointer transition-all disabled:opacity-60 ${
                      actionMode === 'open'
                        ? 'bg-emerald-500/20 hover:bg-emerald-500/30 text-emerald-200 border border-emerald-400/40'
                        : app.btnClass
                    }`}
                  >
                    {isDownloading ? (
                      <>
                        <Loader2 className="w-3.5 h-3.5 animate-spin" />
                        <span className="tabular-nums">{pct > 0 ? `${pct}%` : '...'}</span>
                      </>
                    ) : isInstalling ? (
                      <>
                        <Loader2 className="w-3.5 h-3.5 animate-spin" />
                        <span>Installing</span>
                      </>
                    ) : actionMode === 'open' ? (
                      <>
                        <ExternalLink className="w-3.5 h-3.5" />
                        <span>Open</span>
                      </>
                    ) : actionMode === 'update' ? (
                      <>
                        <Download className="w-3.5 h-3.5" />
                        <span>Update</span>
                      </>
                    ) : actionMode === 'install' ? (
                      <>
                        <Download className="w-3.5 h-3.5" />
                        <span>Install</span>
                      </>
                    ) : (
                      <>
                        <Download className="w-3.5 h-3.5" />
                        <span>Download</span>
                      </>
                    )}
                  </button>
                </div>

                {showProgressFooter && state && (
                  <div className="space-y-1.5 pt-1">
                    {(isDownloading || isInstalling) && (
                      <div className="w-full h-2 rounded-full bg-white/10 overflow-hidden">
                        <div
                          className="h-full bg-gradient-to-r from-emerald-400 to-sky-400 transition-all duration-200"
                          style={{
                            width: `${isInstalling ? 100 : Math.max(6, pct)}%`,
                          }}
                        />
                      </div>
                    )}
                    <div className="flex items-center justify-between text-[11px] gap-2">
                      <span
                        className={`truncate font-medium flex items-center gap-1 ${
                          isError
                            ? 'text-rose-300'
                            : isSuccess || isReady
                              ? 'text-emerald-300'
                              : 'text-sky-200'
                        }`}
                      >
                        {(isSuccess || isReady) && (
                          <CheckCircle2 className="w-3.5 h-3.5 shrink-0" />
                        )}
                        {isError && <AlertTriangle className="w-3.5 h-3.5 shrink-0" />}
                        <span className="truncate">{state.message}</span>
                      </span>
                      {state.downloadedBytes > 0 && (
                        <span className="font-mono text-[10.5px] text-slate-300 shrink-0 tabular-nums">
                          {formatBytes(state.downloadedBytes)}
                          {state.totalBytes > 0 ? ` / ${formatBytes(state.totalBytes)}` : ''}
                        </span>
                      )}
                    </div>
                  </div>
                )}
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}
