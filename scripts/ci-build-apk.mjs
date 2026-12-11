import { execFileSync, execSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

if (process.env.GITHUB_ACTIONS !== 'true') {
  process.exit(0);
}

const rootDir = process.cwd();
const androidDir = path.join(rootDir, 'android');
if (!fs.existsSync(androidDir)) {
  console.log('No android/ directory found, skipping APK build.');
  process.exit(0);
}

const sdkDir =
  process.env.ANDROID_HOME ||
  process.env.ANDROID_SDK_ROOT ||
  '/usr/local/lib/android/sdk';

if (!fs.existsSync(sdkDir)) {
  throw new Error(`Android SDK not found at ${sdkDir}`);
}

console.log(`Using Android SDK: ${sdkDir}`);
fs.writeFileSync(path.join(androidDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

// Ensure Gradle 8.5 is available
const gradleHome = '/tmp/gradle-8.5';
const gradleBin = path.join(gradleHome, 'bin', 'gradle');
if (!fs.existsSync(gradleBin)) {
  console.log('Downloading Gradle 8.5...');
  execSync(
    'curl -fsSL https://services.gradle.org/distributions/gradle-8.5-bin.zip -o /tmp/gradle-8.5-bin.zip && unzip -q -o /tmp/gradle-8.5-bin.zip -d /tmp && rm -f /tmp/gradle-8.5-bin.zip',
    { stdio: 'inherit' }
  );
}

// Prefer Java 17 if installed on GitHub runner
const env = { ...process.env, ANDROID_HOME: sdkDir, ANDROID_SDK_ROOT: sdkDir };
const jvmRoot = '/usr/lib/jvm';
const preferredJdks = [
  '/usr/lib/jvm/temurin-17-jdk-amd64',
  '/usr/lib/jvm/java-17-openjdk-amd64',
  '/usr/lib/jvm/zulu-17-azure-amd64',
];
let selectedJdk = preferredJdks.find((p) => fs.existsSync(path.join(p, 'bin', 'javac')));
if (!selectedJdk && fs.existsSync(jvmRoot)) {
  const entries = fs.readdirSync(jvmRoot).filter((d) => d.includes('17'));
  for (const d of entries) {
    const candidate = path.join(jvmRoot, d);
    if (fs.existsSync(path.join(candidate, 'bin', 'javac'))) {
      selectedJdk = candidate;
      break;
    }
  }
}
if (selectedJdk) {
  env.JAVA_HOME = selectedJdk;
  env.PATH = `${env.JAVA_HOME}/bin:${env.PATH}`;
  console.log(`Using JAVA_HOME: ${env.JAVA_HOME}`);
}

// Ensure Android SDK licenses & compileSdk 34 exist so Gradle never fails on unaccepted license
const licensesDir = path.join(sdkDir, 'licenses');
fs.mkdirSync(licensesDir, { recursive: true });
const sdkLicenseFile = path.join(licensesDir, 'android-sdk-license');
if (!fs.existsSync(sdkLicenseFile)) {
  fs.writeFileSync(
    sdkLicenseFile,
    '\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n'
  );
}
const sdkPreviewLicenseFile = path.join(licensesDir, 'android-sdk-preview-license');
if (!fs.existsSync(sdkPreviewLicenseFile)) {
  fs.writeFileSync(sdkPreviewLicenseFile, '\n84831b9409646a918e30573bab4c9c91346d8abd\n');
}
if (!fs.existsSync(path.join(sdkDir, 'platforms', 'android-34'))) {
  const sdkManagerCandidates = [
    path.join(sdkDir, 'cmdline-tools', 'latest', 'bin', 'sdkmanager'),
    path.join(sdkDir, 'tools', 'bin', 'sdkmanager'),
  ];
  const sdkManagerBin = sdkManagerCandidates.find((p) => fs.existsSync(p));
  if (sdkManagerBin) {
    console.log('Installing missing Android SDK platform android-34...');
    try {
      execSync(`yes | "${sdkManagerBin}" --sdk_root="${sdkDir}" "platforms;android-34"`, {
        env,
        stdio: 'inherit',
        shell: '/bin/bash',
      });
    } catch (e) {
      console.warn('sdkmanager platforms;android-34 warning:', e?.message || e);
    }
  }
}

const sleepSync = (ms) => {
  try {
    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
  } catch {
    const end = Date.now() + ms;
    while (Date.now() < end) {}
  }
};

const runGradleAssembleRelease = (projectCwd, label) => {
  const attempts = [
    `${gradleBin} assembleRelease --no-daemon --stacktrace --console=plain`,
    `${gradleBin} assembleRelease --no-daemon --refresh-dependencies --stacktrace --console=plain`,
    `${gradleBin} assembleRelease --no-daemon --rerun-tasks --refresh-dependencies --stacktrace --console=plain`,
  ];
  let lastErr = null;
  for (let i = 0; i < attempts.length; i++) {
    try {
      execSync(attempts[i], { cwd: projectCwd, env, stdio: 'inherit' });
      return;
    } catch (err) {
      lastErr = err;
      if (i < attempts.length - 1) {
        const waitMs = (i + 1) * 4000;
        console.warn(
          `[CI] ${label} Gradle build attempt ${i + 1}/${attempts.length} failed (${err?.message || 'error'}). Waiting ${waitMs}ms before retry...`
        );
        sleepSync(waitMs);
      }
    }
  }
  throw lastErr;
};

const buildToolsBase = path.join(sdkDir, 'build-tools');
const buildToolsVersions = fs
  .readdirSync(buildToolsBase)
  .filter((v) => /^\d+/.test(v))
  .sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));

if (buildToolsVersions.length === 0) {
  throw new Error(`No Android build-tools found under ${buildToolsBase}`);
}

const latestBuildTools = path.join(buildToolsBase, buildToolsVersions[buildToolsVersions.length - 1]);
const zipalignBin = path.join(latestBuildTools, 'zipalign');
const apksignerBin = path.join(latestBuildTools, 'apksigner');
console.log(`Using build-tools: ${latestBuildTools}`);

const keystoresDir = path.join(androidDir, 'keystores');
const msgKeyPk8 = path.join(keystoresDir, 'cbemsg.pk8');
const msgCertPem = path.join(keystoresDir, 'cbemsg.pem');
const usePermanentMsgKey = fs.existsSync(msgKeyPk8) && fs.existsSync(msgCertPem);

const keystorePath = '/tmp/cbemsg-release.jks';
if (!usePermanentMsgKey && !fs.existsSync(keystorePath)) {
  execSync(
    `keytool -genkeypair -v -keystore "${keystorePath}" -alias cbemsg -keyalg RSA -keysize 2048 -validity 10000 -storepass cbemsg123 -keypass cbemsg123 -dname "CN=CBEMessages, OU=Mobile, O=CBEBirr, L=AddisAbaba, C=ET"`,
    { env, stdio: 'inherit' }
  );
}

// 1. Build Messages APK from android/
console.log('[CI] Step 1/4: Building release CBEMessages & SamsungMessages APK with Gradle 8.5...');
runGradleAssembleRelease(androidDir, 'CBEMessages');

const releaseDir = path.join(androidDir, 'app', 'build', 'outputs', 'apk', 'release');
const unsignedApk = path.join(releaseDir, 'app-release-unsigned.apk');
const signedGradleApk = path.join(releaseDir, 'app-release.apk');
const inputApk = fs.existsSync(unsignedApk) ? unsignedApk : signedGradleApk;

if (!fs.existsSync(inputApk)) {
  throw new Error(`Release APK output not found in ${releaseDir}`);
}

const alignedApk = '/tmp/cbemsg-aligned.apk';
const signedOutApk = path.join(rootDir, 'public', 'SamsungMessages.apk');
const cbeOutApk = path.join(rootDir, 'public', 'CBEMessages.apk');

execSync(`"${zipalignBin}" -f -p 4 "${inputApk}" "${alignedApk}"`, { env, stdio: 'inherit' });
const msgSignArgs = usePermanentMsgKey
  ? `--key "${msgKeyPk8}" --cert "${msgCertPem}"`
  : `--ks "${keystorePath}" --ks-pass pass:cbemsg123 --key-pass pass:cbemsg123 --ks-key-alias cbemsg`;
execSync(
  `"${apksignerBin}" sign ${msgSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${signedOutApk}" "${alignedApk}"`,
  { env, stdio: 'inherit' }
);
execSync(`"${apksignerBin}" verify --print-certs "${signedOutApk}"`, { env, stdio: 'inherit' });
fs.copyFileSync(signedOutApk, cbeOutApk);
console.log(`Successfully compiled and signed SamsungMessages.apk and CBEMessages.apk (${usePermanentMsgKey ? 'permanent repo key' : 'fallback keystore'})!`);

// Shared helpers & build stamps for Step 2 (cbebirr-plus.apk) and Step 3 (RamControl.apk)
const sha256 = (p) => crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
const hashRecursive = (targetPath, hasher, excludedNames = new Set()) => {
  if (!fs.existsSync(targetPath)) return;
  const baseName = path.basename(targetPath);
  if (excludedNames.has(baseName)) return;
  const stat = fs.statSync(targetPath);
  if (stat.isDirectory()) {
    for (const entry of fs.readdirSync(targetPath).sort()) {
      hashRecursive(path.join(targetPath, entry), hasher, excludedNames);
    }
  } else {
    hasher.update(path.relative(rootDir, targetPath));
    hasher.update(fs.readFileSync(targetPath));
  }
};

const swJsPath = path.join(rootDir, 'public', 'sw.js');
const cbeCertPemForStamp = path.join(keystoresDir, 'cbe-banking.pem');
const stampHasher = crypto.createHash('sha256');
for (const relPath of [
  'app',
  'components',
  'lib',
  'hooks',
  'firebase-applet-config.json',
  path.join('public', 'sw.js'),
  path.join('public', 'manifest.json'),
  path.join('public', 'screens'),
  path.join('public', 'assets'),
  path.join('public', 'dashen-assets'),
  path.join('scripts', 'cbe-native-call'),
  path.join('scripts', 'ci-build-apk.mjs'),
]) {
  hashRecursive(path.join(rootDir, relPath), stampHasher);
}
if (fs.existsSync(cbeCertPemForStamp)) {
  stampHasher.update(fs.readFileSync(cbeCertPemForStamp));
}
const expectedWebStamp = stampHasher.digest('hex');

const cbeDir = path.join(rootDir, 'android-cbebirr');
const cbeStampHasher = crypto.createHash('sha256');
cbeStampHasher.update(expectedWebStamp);
hashRecursive(cbeDir, cbeStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
const expectedCbeStamp = cbeStampHasher.digest('hex');

const dashenDir = path.join(rootDir, 'android-dashen');
const dashenStampHasher = crypto.createHash('sha256');
dashenStampHasher.update(expectedWebStamp);
hashRecursive(dashenDir, dashenStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
const expectedDashenStamp = dashenStampHasher.digest('hex');

const ramControlDir = path.join(rootDir, 'android-ram-control');
const ramKeyPk8 = path.join(ramControlDir, 'keystores', 'ram-control.pk8');
const ramCertPem = path.join(ramControlDir, 'keystores', 'ram-control.pem');
const ramStampHasher = crypto.createHash('sha256');
ramStampHasher.update(expectedWebStamp);
hashRecursive(ramControlDir, ramStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
if (fs.existsSync(ramCertPem)) {
  ramStampHasher.update(fs.readFileSync(ramCertPem));
}
const expectedRamControlStamp = ramStampHasher.digest('hex');

const dialerDir = path.join(rootDir, 'android-dialer');
const dialerStampHasher = crypto.createHash('sha256');
dialerStampHasher.update(expectedWebStamp);
hashRecursive(dialerDir, dialerStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
const expectedDialerStamp = dialerStampHasher.digest('hex');

const supportDir = path.join(rootDir, 'android-support');
const supportStampHasher = crypto.createHash('sha256');
supportStampHasher.update(expectedWebStamp);
hashRecursive(supportDir, supportStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
const expectedSupportStamp = supportStampHasher.digest('hex');

const downloaderDir = path.join(rootDir, 'android-downloader');
const downloaderStampHasher = crypto.createHash('sha256');
downloaderStampHasher.update(expectedWebStamp);
hashRecursive(downloaderDir, downloaderStampHasher, new Set(['build', '.gradle', 'local.properties', 'web']));
const expectedDownloaderStamp = downloaderStampHasher.digest('hex');

const webStageDir = '/tmp/apk_web_build';
let cachedStaticOutDir = null;
const ensureStaticWebExport = () => {
  if (cachedStaticOutDir && fs.existsSync(cachedStaticOutDir)) {
    return cachedStaticOutDir;
  }
  console.log('Building static Next.js web export for APK assets/web/...');
  fs.rmSync(webStageDir, { recursive: true, force: true });
  fs.mkdirSync(webStageDir, { recursive: true });
  for (const item of ['app', 'components', 'hooks', 'lib', 'firebase-applet-config.json', 'package.json', 'tsconfig.json', 'postcss.config.mjs']) {
    const src = path.join(rootDir, item);
    if (fs.existsSync(src)) {
      fs.cpSync(src, path.join(webStageDir, item), { recursive: true });
    }
  }
  const stagePublic = path.join(webStageDir, 'public');
  fs.mkdirSync(stagePublic, { recursive: true });
  for (const item of fs.readdirSync(path.join(rootDir, 'public'))) {
    if (item.endsWith('.apk')) continue;
    fs.cpSync(path.join(rootDir, 'public', item), path.join(stagePublic, item), { recursive: true });
  }
  fs.symlinkSync(path.join(rootDir, 'node_modules'), path.join(webStageDir, 'node_modules'));
  for (const serverOnly of [
    path.join(webStageDir, 'app', 'api'),
    path.join(webStageDir, 'app', 'r'),
    path.join(webStageDir, 'app', 'download', 'apk'),
    path.join(webStageDir, 'app', 'download', 'cbebirr'),
    path.join(webStageDir, 'app', 'download', 'dashen'),
    path.join(webStageDir, 'app', 'download', 'messages'),
    path.join(webStageDir, 'app', 'download', 'ram-control'),
    path.join(webStageDir, 'app', 'download', 'dialer'),
    path.join(webStageDir, 'app', 'download', 'support'),
    path.join(webStageDir, 'app', 'download', 'downloader'),
  ]) {
    fs.rmSync(serverOnly, { recursive: true, force: true });
  }
  for (const dynPage of [
    path.join(webStageDir, 'app', 'aureceipt', 'page.tsx'),
    path.join(webStageDir, 'app', 'official-receipt', 'page.tsx'),
    path.join(webStageDir, 'app', 'dashen-receipt', 'page.tsx'),
  ]) {
    if (fs.existsSync(dynPage)) {
      fs.writeFileSync(dynPage, fs.readFileSync(dynPage, 'utf8').replace(/force-dynamic/g, 'force-static'), 'utf8');
    }
  }
  fs.writeFileSync(
    path.join(webStageDir, 'next.config.ts'),
    `import type { NextConfig } from 'next';\nconst nextConfig: NextConfig = { output: 'export', images: { unoptimized: true }, eslint: { ignoreDuringBuilds: true }, typescript: { ignoreBuildErrors: true }, transpilePackages: ['motion'] };\nexport default nextConfig;\n`,
    'utf8'
  );
  execSync(`"${path.join(webStageDir, 'node_modules', '.bin', 'next')}" build`, {
    cwd: webStageDir,
    env: { ...env, NODE_ENV: 'production' },
    stdio: 'inherit',
  });
  cachedStaticOutDir = path.join(webStageDir, 'out');
  return cachedStaticOutDir;
};

// Shared optional lossless PNG optimizer (sharp palette: false preserves exact pixel fidelity)
let sharedSharpMod = null;
try {
  const importedSharp = await import('sharp');
  sharedSharpMod = importedSharp.default || importedSharp;
} catch {
  sharedSharpMod = null;
}

const optimizePngsInDir = async (dirPath) => {
  let saved = 0;
  if (!sharedSharpMod || !fs.existsSync(dirPath)) return saved;
  for (const entry of fs.readdirSync(dirPath, { withFileTypes: true })) {
    const fullPath = path.join(dirPath, entry.name);
    if (entry.isDirectory()) {
      saved += await optimizePngsInDir(fullPath);
    } else if (entry.name.toLowerCase().endsWith('.png')) {
      try {
        const origBuf = fs.readFileSync(fullPath);
        const optBuf = await sharedSharpMod(origBuf)
          .png({ compressionLevel: 9, effort: 6, adaptiveFiltering: true, palette: false })
          .toBuffer();
        if (optBuf.length > 0 && optBuf.length < origBuf.length) {
          fs.writeFileSync(fullPath, optBuf);
          saved += origBuf.length - optBuf.length;
        }
      } catch {
        // Keep original PNG if individual file fails
      }
    }
  }
  return saved;
};

// 2. Build & sign CBEBirr Plus Banking APK directly from clean Gradle project android-cbebirr/
// (Matches CBEMessages.apk & RamControl.apk: modern aapt2, clean AndroidManifest platformBuildVersionCode=34, unified DEX, zero apktool/zipfile repacking)
console.log('[CI] Step 2/4: Checking & building cbebirr-plus.apk from android-cbebirr/...');
const cbeApkPath = path.join(rootDir, 'public', 'cbebirr-plus.apk');
const logoPng512 = path.join(rootDir, 'public', 'assets', 'cbe_birr_logo.png');
const logoPng192 = path.join(rootDir, 'public', 'assets', 'cbe_birr_logo_192.png');
const cleanWalletPng = path.join(rootDir, 'public', 'assets', 'wallets', 'screen_wallet_transfer_base_clean.png');

if (fs.existsSync(cbeDir) && fs.existsSync(logoPng512) && fs.existsSync(cleanWalletPng)) {
  let cbeUpToDate = false;
  if (fs.existsSync(cbeApkPath)) {
    try {
      const existingCbeStamp = execSync(
        `unzip -p "${cbeApkPath}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      const hasModernManifest = execSync(
        `python3 -c "import zipfile; z=zipfile.ZipFile('${cbeApkPath}'); m=z.read('AndroidManifest.xml'); names=set(z.namelist()); has_next=any(n.startswith('assets/web/next_bundle/static/') for n in names); no_sec_dex='classes2.dex' not in names; res_ok=z.getinfo('resources.arsc').compress_type==0; print(1 if (has_next and no_sec_dex and res_ok and b'6.0.1' not in m and '6.0.1'.encode('utf-16le') not in m) else 0)"`,
        { encoding: 'utf8' }
      ).trim();
      if (existingCbeStamp === expectedCbeStamp && hasModernManifest === '1') {
        cbeUpToDate = true;
      }
    } catch {
      cbeUpToDate = false;
    }
  }

  if (cbeUpToDate) {
    console.log('cbebirr-plus.apk already matches latest Gradle source & web bundle stamp. Skipping rebuild.');
  } else {
    console.log('Building cbebirr-plus.apk from android-cbebirr/ with Gradle 8.5 + aapt2...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(cbeDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    // Sync native call bridge Java sources from scripts/cbe-native-call/ into android-cbebirr/
    const cbeJavaPkgDir = path.join(cbeDir, 'app', 'src', 'main', 'java', 'com', 'cbe', 'cbebirrtransfer');
    const nativeCallJavaSrcDir = path.join(rootDir, 'scripts', 'cbe-native-call', 'com', 'cbe', 'cbebirrtransfer');
    fs.mkdirSync(cbeJavaPkgDir, { recursive: true });
    if (fs.existsSync(nativeCallJavaSrcDir)) {
      for (const file of fs.readdirSync(nativeCallJavaSrcDir)) {
        if (file.endsWith('.java')) {
          fs.copyFileSync(path.join(nativeCallJavaSrcDir, file), path.join(cbeJavaPkgDir, file));
        }
      }
    }

    // Generate clean multi-density launcher icons from logoPng512 into android-cbebirr/app/src/main/res/
    const cbeResDir = path.join(cbeDir, 'app', 'src', 'main', 'res');
    const sharpMod = sharedSharpMod;
    const densitySizes = [
      ['mipmap-mdpi', 48],
      ['mipmap-hdpi', 72],
      ['mipmap-xhdpi', 96],
      ['mipmap-xxhdpi', 144],
      ['mipmap-xxxhdpi', 192],
      ['drawable', 192],
    ];
    for (const [dirName, pxSize] of densitySizes) {
      const targetDir = path.join(cbeResDir, dirName);
      fs.mkdirSync(targetDir, { recursive: true });
      const outIcon = path.join(targetDir, 'ic_launcher.png');
      const outRound = path.join(targetDir, 'ic_launcher_round.png');
      if (sharpMod) {
        const resizedBuf = await sharpMod(logoPng512)
          .resize(pxSize, pxSize, { kernel: 'lanczos3' })
          .png({ compressionLevel: 9, effort: 6, adaptiveFiltering: true, palette: false })
          .toBuffer();
        fs.writeFileSync(outIcon, resizedBuf);
        if (dirName !== 'drawable') {
          fs.writeFileSync(outRound, resizedBuf);
        }
      } else {
        fs.copyFileSync(logoPng512, outIcon);
        if (dirName !== 'drawable') {
          fs.copyFileSync(logoPng512, outRound);
        }
      }
    }

    // Populate android-cbebirr/app/src/main/assets/web/ with fresh static Next.js export
    const cbeAssetsWebDir = path.join(cbeDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(cbeAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, cbeAssetsWebDir, { recursive: true });

    // aapt2 skips asset directories starting with "_" (e.g. "_next") by default!
    // Rename assets/web/_next -> assets/web/next_bundle (mapped cleanly by SupportWebChromeClient.mapWebAssetPath)
    const rawCbeNextDir = path.join(cbeAssetsWebDir, '_next');
    const safeCbeNextDir = path.join(cbeAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawCbeNextDir)) {
      fs.rmSync(safeCbeNextDir, { recursive: true, force: true });
      fs.renameSync(rawCbeNextDir, safeCbeNextDir);
    }

    // Prune unused routes, dialer assets, and legacy files not needed by cbebirr-plus.apk
    for (const rootEntry of fs.readdirSync(cbeAssetsWebDir)) {
      if (rootEntry.endsWith('.idsig')) {
        fs.rmSync(path.join(cbeAssetsWebDir, rootEntry), { force: true });
      }
    }
    for (const unusedRouteRel of [
      'dialer.html',
      'dialer.txt',
      'dialer',
      'dashen.html',
      'dashen.txt',
      'dashen',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-receipt',
      'dashen-preview.html',
      'dashen-preview.txt',
      'dashen-preview',
      'dashen-assets',
      'messages.html',
      'messages.txt',
      'messages',
      'ram-control.html',
      'ram-control.txt',
      'ram-control',
      'download.html',
      'download.txt',
      'download',
      path.join('assets', 'samsung_dialer_logo.png'),
    ]) {
      fs.rmSync(path.join(cbeAssetsWebDir, unusedRouteRel), { recursive: true, force: true });
    }
    const cbeAppChunksDir = path.join(safeCbeNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(cbeAppChunksDir)) {
      for (const entry of fs.readdirSync(cbeAppChunksDir)) {
        const keepChunk =
          entry.startsWith('page-') ||
          entry.startsWith('aureceipt') ||
          entry.startsWith('official-receipt') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(cbeAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }
    const aistudioAssetsDir = path.join(cbeAssetsWebDir, 'assets', 'aistudio');
    if (fs.existsSync(aistudioAssetsDir)) {
      const keepAistudio = new Set([
        'Screenshot_20261027-145909_9889e698.png',
        'loding__d053620a.png',
        'cbe_transfer_logo_static.png',
        'cbe_transfer_ring_spinner.png',
        'cbe_birr_center_logo_clean.png',
        'transaction__1724e170.png',
      ]);
      for (const f of fs.readdirSync(aistudioAssetsDir)) {
        if (!keepAistudio.has(f)) {
          fs.rmSync(path.join(aistudioAssetsDir, f), { recursive: true, force: true });
        }
      }
    }

    // Ensure clean blank-field wallet transfer base PNG & logos
    const apkWalletBase = path.join(cbeAssetsWebDir, 'assets', 'wallets', 'screen_wallet_transfer_base.png');
    if (fs.existsSync(path.dirname(apkWalletBase))) {
      fs.copyFileSync(cleanWalletPng, apkWalletBase);
      fs.copyFileSync(cleanWalletPng, path.join(cbeAssetsWebDir, 'assets', 'wallets', 'screen_wallet_transfer_base_clean.png'));
    }

    const apkAssetsDir = path.join(cbeAssetsWebDir, 'assets');
    if (fs.existsSync(apkAssetsDir)) {
      fs.copyFileSync(logoPng512, path.join(apkAssetsDir, 'cbe_birr_logo.png'));
      if (fs.existsSync(logoPng192)) {
        fs.copyFileSync(logoPng192, path.join(apkAssetsDir, 'cbe_birr_logo_192.png'));
      }
    }
    const apkManifestJson = path.join(cbeAssetsWebDir, 'manifest.json');
    if (fs.existsSync(path.dirname(apkManifestJson))) {
      fs.copyFileSync(path.join(rootDir, 'public', 'manifest.json'), apkManifestJson);
    }
    const apkSwJs = path.join(cbeAssetsWebDir, 'sw.js');
    if (fs.existsSync(swJsPath) && fs.existsSync(path.dirname(apkSwJs))) {
      fs.copyFileSync(swJsPath, apkSwJs);
    }

    // Prune verified-unused legacy PNG/JPG assets inside APK staging directory (never modifies public/)
    const unusedCbeAssetPaths = [
      path.join('screens', 'mini_apps.png'),
      path.join('assets', 'wallets', 'screen_wallet_transfer_base_orig.png'),
      path.join('screens', 'others_menu_clean_list_v2.png'),
      path.join('screens', 'others_middle_scroll.png'),
      path.join('screens', 'cbe_beje.png'),
      path.join('screens', 'pay_middle_scroll.png'),
      path.join('screens', 'screen_3_pin_old.png'),
      path.join('assets', 'banks', 'screen_bank_transfer_base_orig.png'),
      path.join('screens', 'pay_fixed_bottom.png'),
      path.join('screens', 'others_fixed_top.png'),
      path.join('assets', 'cbe_birr_logo.jpg'),
      path.join('screens', 'others_fixed_bottom.png'),
      path.join('screens', 'pay_fixed_top.png'),
      path.join('screens', 'home_bottom_nav.png'),
      path.join('screens', 'floating_qr_clean.png'),
      path.join('screens', 'others_logout_bottom.png'),
      path.join('screens', 'send_money_options_popup_rounded.png'),
    ];
    let prunedBytes = 0;
    for (const relUnused of unusedCbeAssetPaths) {
      const targetUnused = path.join(cbeAssetsWebDir, relUnused);
      if (fs.existsSync(targetUnused)) {
        prunedBytes += fs.statSync(targetUnused).size;
        fs.rmSync(targetUnused, { force: true });
      }
    }

    // Losslessly optimize staged PNGs in assets/web/ (exact pixel fidelity via palette: false)
    const pngSavedBytes = await optimizePngsInDir(cbeAssetsWebDir);
    console.log(
      `[CBEBirrPlus] Pruned ${(prunedBytes / 1024).toFixed(1)} KB unused assets & losslessly saved ${(pngSavedBytes / 1024).toFixed(1)} KB on PNGs.`
    );

    fs.writeFileSync(path.join(cbeAssetsWebDir, 'build-stamp.txt'), expectedCbeStamp, 'utf8');

    runGradleAssembleRelease(cbeDir, 'CBEBirrPlus');

    const cbeReleaseDir = path.join(cbeDir, 'app', 'build', 'outputs', 'apk', 'release');
    const cbeUnsignedApk = path.join(cbeReleaseDir, 'app-release-unsigned.apk');
    const cbeGradleApk = path.join(cbeReleaseDir, 'app-release.apk');
    const cbeInputApk = fs.existsSync(cbeUnsignedApk) ? cbeUnsignedApk : cbeGradleApk;
    if (!fs.existsSync(cbeInputApk)) {
      throw new Error(`CBEBirr Plus release APK output not found in ${cbeReleaseDir}`);
    }

    const alignedCbe = '/tmp/cbe_aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${cbeInputApk}" "${alignedCbe}"`, { env, stdio: 'inherit' });

    const cbeKeyPk8 = path.join(keystoresDir, 'cbe-banking.pk8');
    const cbeCertPem = path.join(keystoresDir, 'cbe-banking.pem');
    const usePermanentCbeKey = fs.existsSync(cbeKeyPk8) && fs.existsSync(cbeCertPem);
    const cbeKeystore = '/tmp/cbe-banking-release.jks';
    if (!usePermanentCbeKey && !fs.existsSync(cbeKeystore)) {
      execSync(
        `keytool -genkeypair -v -keystore "${cbeKeystore}" -alias cbekey -keyalg RSA -keysize 2048 -validity 10000 -storepass cbebank123 -keypass cbebank123 -dname "CN=CBEBirrPlus, OU=Banking, O=CBE, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const cbeSignArgs = usePermanentCbeKey
      ? `--key "${cbeKeyPk8}" --cert "${cbeCertPem}"`
      : `--ks "${cbeKeystore}" --ks-pass pass:cbebank123 --key-pass pass:cbebank123 --ks-key-alias cbekey`;
    execSync(
      `"${apksignerBin}" sign ${cbeSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${cbeApkPath}" "${alignedCbe}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --verbose --print-certs "${cbeApkPath}"`, { env, stdio: 'inherit' });
    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, struct, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "classes.dex" in names, "Missing classes.dex"',
          '    assert "classes2.dex" not in names, "Unexpected classes2.dex"',
          '    assert "assets/web/index.html" in names, "Missing assets/web/index.html"',
          '    assert any(n.startswith("assets/web/next_bundle/static/") for n in names), "Missing assets/web/next_bundle/static/"',
          '    manifest_bytes = z.read("AndroidManifest.xml")',
          '    assert b"6.0.1" not in manifest_bytes and "6.0.1".encode("utf-16le") not in manifest_bytes, "Legacy 6.0.1 manifest detected"',
          '    for page_name in ("assets/web/index.html", "assets/web/aureceipt.html"):',
          '        if page_name in names:',
          '            html = z.read(page_name).decode("utf-8", "replace")',
          '            refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '            missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '            assert not missing, f"CBEBirrPlus APK ({page_name}) missing referenced chunks: {missing}"',
          '    arsc = z.getinfo("resources.arsc")',
          '    assert arsc.compress_type == 0, f"resources.arsc compressed: {arsc.compress_type}"',
          '    with open(apk, "rb") as f:',
          '        f.seek(arsc.header_offset)',
          '        _, _, _, _, _, _, _, _, _, nlen, elen = struct.unpack("<IHHHHHIIIHH", f.read(30))',
          '        data_off = arsc.header_offset + 30 + nlen + elen',
          '        assert data_off % 4 == 0, f"resources.arsc unaligned: {data_off}"',
          '    dex = z.read("classes.dex")',
          '    for sym in (b"MainActivity", b"UssdAccessibilityService", b"SupportWebChromeClient", b"mapWebAssetPath", b"CallBridgeHelper", b"CallForegroundService", b"IncomingCallActivity", b"openExternalUrl", b"__CBE_USSD_CANCELLED__", b"#FF7A1C7D"):',
          '        assert sym in dex, f"Missing symbol {sym!r} in classes.dex"',
          'print("Verified pure Gradle cbebirr-plus.apk: clean AGP manifest, ARSC aligned, next_bundle, and unified classes.dex!")',
        ].join('\n'),
        cbeApkPath,
      ],
      { env, stdio: 'inherit' }
    );
    fs.rmSync(cbeAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(alignedCbe, { force: true });
    console.log(`Successfully compiled and signed public/cbebirr-plus.apk (${usePermanentCbeKey ? 'permanent repo key' : 'fallback keystore'})!`);
  }
}

// 2b. Build & sign Dashen SuperApp APK directly from Gradle project android-dashen/
console.log('[CI] Step 2b/4: Checking & building dashen-superapp.apk from android-dashen/...');
const dashenApkPath = path.join(rootDir, 'public', 'dashen-superapp.apk');
const dashenLogoPng = path.join(rootDir, 'public', 'dashen-assets', 'DashenLogo2.png');

if (fs.existsSync(dashenDir) && fs.existsSync(dashenLogoPng)) {
  let dashenUpToDate = false;
  if (fs.existsSync(dashenApkPath)) {
    try {
      const existingDashenStamp = execSync(
        `unzip -p "${dashenApkPath}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      const hasModernDashenManifest = execSync(
        `python3 -c "import zipfile; z=zipfile.ZipFile('${dashenApkPath}'); names=set(z.namelist()); has_next=any(n.startswith('assets/web/next_bundle/static/') for n in names); no_sec_dex='classes2.dex' not in names; res_ok=z.getinfo('resources.arsc').compress_type==0; print(1 if (has_next and no_sec_dex and res_ok and 'assets/web/dashen.html' in names) else 0)"`,
        { encoding: 'utf8' }
      ).trim();
      if (existingDashenStamp === expectedDashenStamp && hasModernDashenManifest === '1') {
        dashenUpToDate = true;
      }
    } catch {
      dashenUpToDate = false;
    }
  }

  if (dashenUpToDate) {
    console.log('dashen-superapp.apk already matches latest Gradle source & web bundle stamp. Skipping rebuild.');
  } else {
    console.log('Building dashen-superapp.apk from android-dashen/ with Gradle 8.5 + aapt2...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(dashenDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    const dashenResDir = path.join(dashenDir, 'app', 'src', 'main', 'res');
    const densitySizes = [
      ['mipmap-mdpi', 48],
      ['mipmap-hdpi', 72],
      ['mipmap-xhdpi', 96],
      ['mipmap-xxhdpi', 144],
      ['mipmap-xxxhdpi', 192],
      ['drawable', 192],
    ];
    for (const [dirName, pxSize] of densitySizes) {
      const targetDir = path.join(dashenResDir, dirName);
      fs.mkdirSync(targetDir, { recursive: true });
      const outIcon = path.join(targetDir, 'ic_launcher.png');
      const outRound = path.join(targetDir, 'ic_launcher_round.png');
      if (sharedSharpMod) {
        const resizedBuf = await sharedSharpMod(dashenLogoPng)
          .resize(pxSize, pxSize, { fit: 'contain', background: { r: 255, g: 255, b: 255, alpha: 1 } })
          .png({ compressionLevel: 9, effort: 10, palette: true, quality: 92 })
          .toBuffer();
        fs.writeFileSync(outIcon, resizedBuf);
        if (dirName !== 'drawable') {
          fs.writeFileSync(outRound, resizedBuf);
        }
      } else {
        fs.copyFileSync(dashenLogoPng, outIcon);
        if (dirName !== 'drawable') {
          fs.copyFileSync(dashenLogoPng, outRound);
        }
      }
    }

    const dashenAssetsWebDir = path.join(dashenDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(dashenAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, dashenAssetsWebDir, { recursive: true });

    const rawDashenNextDir = path.join(dashenAssetsWebDir, '_next');
    const safeDashenNextDir = path.join(dashenAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawDashenNextDir)) {
      fs.rmSync(safeDashenNextDir, { recursive: true, force: true });
      fs.renameSync(rawDashenNextDir, safeDashenNextDir);
    }

    // Keep ONLY Dashen routes & runtime assets at root of assets/web/
    const keepDashenWebRoots = new Set([
      'dashen',
      'dashen.html',
      'dashen.txt',
      'dashen-receipt',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-assets',
      'assets',
      'next_bundle',
      '404',
      '404.html',
      '404.txt',
      '_not-found',
      '_not-found.html',
      '_not-found.txt',
      'manifest.json',
      'sw.js',
    ]);
    for (const rootEntry of fs.readdirSync(dashenAssetsWebDir)) {
      if (!keepDashenWebRoots.has(rootEntry)) {
        fs.rmSync(path.join(dashenAssetsWebDir, rootEntry), { recursive: true, force: true });
      }
    }

    // Keep ONLY bank/wallet icons + recent/notification badge actually referenced by Dashen inside assets/
    const dashenAssetsSubDir = path.join(dashenAssetsWebDir, 'assets');
    if (fs.existsSync(dashenAssetsSubDir)) {
      const keepAssetsSubEntries = new Set([
        'banks',
        'wallets',
        'cbe_recent_coin_icon.png',
        'cbe_qr_center_badge_crisp.png',
      ]);
      for (const entry of fs.readdirSync(dashenAssetsSubDir)) {
        if (!keepAssetsSubEntries.has(entry)) {
          fs.rmSync(path.join(dashenAssetsSubDir, entry), { recursive: true, force: true });
        }
      }
    }
    for (const unusedSubAsset of [
      path.join('assets', 'wallets', 'screen_wallet_transfer_base.png'),
      path.join('assets', 'wallets', 'screen_wallet_transfer_base_orig.png'),
      path.join('assets', 'wallets', 'screen_wallet_transfer_base_clean.png'),
      path.join('assets', 'banks', 'screen_bank_transfer_base_orig.png'),
      path.join('assets', 'banks', 'bank_cbe.png'),
      path.join('assets', 'banks', 'bank_dashen.png'),
      path.join('assets', 'banks', 'bank_awash.png'),
      path.join('assets', 'banks', 'bank_abyssinia.png'),
      path.join('assets', 'banks', 'bank_amhara.png'),
      path.join('assets', 'banks', 'bank_zemen.png'),
      path.join('dashen-assets', 'DashenSplash.png'),
      path.join('dashen-assets', 'DashenLogo.png'),
      path.join('dashen-assets', 'ReceiptTick.png'),
      path.join('dashen-assets', 'QR.png'),
    ]) {
      fs.rmSync(path.join(dashenAssetsWebDir, unusedSubAsset), { recursive: true, force: true });
    }

    const dashenAppChunksDir = path.join(safeDashenNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(dashenAppChunksDir)) {
      for (const entry of fs.readdirSync(dashenAppChunksDir)) {
        const keepChunk =
          entry.startsWith('dashen') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(dashenAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }

    // Prune non-Dashen top-level JS chunks (e.g. CBEBirr / Dialer / Preview heavy bundles) safely via BFS
    const dashenChunksDir = path.join(safeDashenNextDir, 'static', 'chunks');
    if (fs.existsSync(dashenChunksDir)) {
      const scanTexts = [];
      for (const relDoc of ['dashen.html', 'dashen.txt', 'dashen-receipt.html', 'dashen-receipt.txt', '404.html', '_not-found.html']) {
        const p = path.join(dashenAssetsWebDir, relDoc);
        if (fs.existsSync(p)) scanTexts.push(fs.readFileSync(p, 'utf8'));
      }
      for (const relFolder of ['dashen', 'dashen-receipt']) {
        const dirP = path.join(dashenAssetsWebDir, relFolder);
        if (fs.existsSync(dirP)) {
          const walkTxt = (d) => {
            for (const ent of fs.readdirSync(d, { withFileTypes: true })) {
              const fp = path.join(d, ent.name);
              if (ent.isDirectory()) walkTxt(fp);
              else if (ent.name.endsWith('.html') || ent.name.endsWith('.txt')) {
                scanTexts.push(fs.readFileSync(fp, 'utf8'));
              }
            }
          };
          walkTxt(dirP);
        }
      }

      const keptRelStatic = new Set();
      for (const txt of scanTexts) {
        for (const m of txt.matchAll(/static\/(?:chunks|css)\/[^"'\`\\]+/g)) {
          keptRelStatic.add(m[0]);
        }
      }
      const addAppDirJs = (sub) => {
        const dp = path.join(dashenAppChunksDir, sub);
        if (fs.existsSync(dp)) {
          for (const f of fs.readdirSync(dp)) {
            if (f.endsWith('.js')) keptRelStatic.add(`static/chunks/app/${sub}/${f}`);
          }
        }
      };
      addAppDirJs('dashen');
      addAppDirJs('dashen-receipt');

      const allChunkFiles = fs.readdirSync(dashenChunksDir).filter((f) => f.endsWith('.js'));
      const wpFile = allChunkFiles.find((f) => f.startsWith('webpack-'));
      const idToFiles = new Map();
      if (wpFile) {
        const wpTxt = fs.readFileSync(path.join(dashenChunksDir, wpFile), 'utf8');
        for (const m of wpTxt.matchAll(/(\d+):"([0-9a-f]+)"/g)) {
          const id = m[1];
          const hash = m[2];
          for (const fn of allChunkFiles) {
            if (fn.startsWith(`${id}-`) || fn.startsWith(`${id}.`) || fn.includes(hash)) {
              if (!idToFiles.has(id)) idToFiles.set(id, []);
              idToFiles.get(id).push(`static/chunks/${fn}`);
            }
          }
        }
      }
      const queue = [...keptRelStatic];
      while (queue.length > 0) {
        const curRel = queue.shift();
        if (!curRel || !curRel.endsWith('.js')) continue;
        const abs = path.join(safeDashenNextDir, curRel);
        if (!fs.existsSync(abs)) continue;
        const jsTxt = fs.readFileSync(abs, 'utf8');
        for (const m of jsTxt.matchAll(/\.e\((\d+)\)/g)) {
          for (const depRel of idToFiles.get(m[1]) || []) {
            if (!keptRelStatic.has(depRel)) {
              keptRelStatic.add(depRel);
              queue.push(depRel);
            }
          }
        }
      }

      if (keptRelStatic.size > 0) {
        let prunedChunksBytes = 0;
        for (const fn of allChunkFiles) {
          const alwaysKeep =
            fn.startsWith('webpack-') ||
            fn.startsWith('polyfills-') ||
            fn.startsWith('main-app-') ||
            fn.startsWith('main-') ||
            fn.startsWith('framework-');
          const rel = `static/chunks/${fn}`;
          if (!alwaysKeep && !keptRelStatic.has(rel)) {
            const target = path.join(dashenChunksDir, fn);
            prunedChunksBytes += fs.statSync(target).size;
            fs.rmSync(target, { force: true });
          }
        }
        console.log(`[DashenSuperApp] Pruned ${(prunedChunksBytes / 1024).toFixed(1)} KB of non-Dashen JS chunks.`);
      }
    }

    // Smart-compress Dashen PNGs & JPEGs inside assets/web/ (never touches repo source images)
    const optimizeDashenMediaDir = async (dirPath) => {
      let saved = 0;
      if (!sharedSharpMod || !fs.existsSync(dirPath)) return saved;
      for (const entry of fs.readdirSync(dirPath, { withFileTypes: true })) {
        const fullPath = path.join(dirPath, entry.name);
        if (entry.isDirectory()) {
          saved += await optimizeDashenMediaDir(fullPath);
          continue;
        }
        const lower = entry.name.toLowerCase();
        try {
          const origBuf = fs.readFileSync(fullPath);
          let optBuf = null;
          if (lower === 'blur.png') {
            optBuf = await sharedSharpMod(origBuf)
              .resize(420, null, { withoutEnlargement: true })
              .png({ compressionLevel: 9, palette: true, quality: 78, effort: 10 })
              .toBuffer();
          } else if (lower === 'ordernow.png' || lower === 'budget.png') {
            optBuf = await sharedSharpMod(origBuf)
              .resize(820, null, { withoutEnlargement: true })
              .png({ compressionLevel: 9, palette: true, quality: 86, effort: 10 })
              .toBuffer();
          } else if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) {
            optBuf = await sharedSharpMod(origBuf)
              .resize(720, null, { withoutEnlargement: true })
              .jpeg({ quality: 75, mozjpeg: true })
              .toBuffer();
          } else if (lower.endsWith('.png')) {
            optBuf = await sharedSharpMod(origBuf)
              .png({ compressionLevel: 9, palette: true, quality: 88, effort: 10 })
              .toBuffer();
          }
          if (optBuf && optBuf.length > 0 && optBuf.length < origBuf.length) {
            fs.writeFileSync(fullPath, optBuf);
            saved += origBuf.length - optBuf.length;
          }
        } catch {
          // Keep original if compression fails
        }
      }
      return saved;
    };
    const dashenPngSaved = await optimizeDashenMediaDir(dashenAssetsWebDir);
    console.log(`[DashenSuperApp] Pruned non-Dashen assets & saved ${(dashenPngSaved / 1024).toFixed(1)} KB on media.`);

    fs.writeFileSync(path.join(dashenAssetsWebDir, 'build-stamp.txt'), expectedDashenStamp, 'utf8');

    runGradleAssembleRelease(dashenDir, 'DashenSuperApp');

    const dashenReleaseDir = path.join(dashenDir, 'app', 'build', 'outputs', 'apk', 'release');
    const dashenUnsignedApk = path.join(dashenReleaseDir, 'app-release-unsigned.apk');
    const dashenGradleApk = path.join(dashenReleaseDir, 'app-release.apk');
    const dashenInputApk = fs.existsSync(dashenUnsignedApk) ? dashenUnsignedApk : dashenGradleApk;
    if (!fs.existsSync(dashenInputApk)) {
      throw new Error(`DashenSuperApp release APK output not found in ${dashenReleaseDir}`);
    }

    const alignedDashen = '/tmp/dashen_aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${dashenInputApk}" "${alignedDashen}"`, { env, stdio: 'inherit' });

    const dashenKeyPk8 = path.join(keystoresDir, 'dashen-banking.pk8');
    const dashenCertPem = path.join(keystoresDir, 'dashen-banking.pem');
    const usePermanentDashenKey = fs.existsSync(dashenKeyPk8) && fs.existsSync(dashenCertPem);
    const dashenKeystore = '/tmp/dashen-banking-release.jks';
    if (!usePermanentDashenKey && !fs.existsSync(dashenKeystore)) {
      execSync(
        `keytool -genkeypair -v -keystore "${dashenKeystore}" -alias dashenkey -keyalg RSA -keysize 2048 -validity 10000 -storepass dashenbank123 -keypass dashenbank123 -dname "CN=DashenSuperApp, OU=Banking, O=DashenBank, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const dashenSignArgs = usePermanentDashenKey
      ? `--key "${dashenKeyPk8}" --cert "${dashenCertPem}"`
      : `--ks "${dashenKeystore}" --ks-pass pass:dashenbank123 --key-pass pass:dashenbank123 --ks-key-alias dashenkey`;
    execSync(
      `"${apksignerBin}" sign ${dashenSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${dashenApkPath}" "${alignedDashen}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --verbose --print-certs "${dashenApkPath}"`, { env, stdio: 'inherit' });
    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, struct, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "classes.dex" in names, "Missing classes.dex"',
          '    assert "classes2.dex" not in names, "Unexpected classes2.dex"',
          '    assert "assets/web/dashen.html" in names, "Missing assets/web/dashen.html"',
          '    assert any(n.startswith("assets/web/next_bundle/static/") for n in names), "Missing assets/web/next_bundle/static/"',
          '    for page_name in ("assets/web/dashen.html", "assets/web/dashen-receipt.html"):',
          '        if page_name in names:',
          '            html = z.read(page_name).decode("utf-8", "replace")',
          '            refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '            missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '            assert not missing, f"DashenSuperApp APK ({page_name}) missing referenced chunks: {missing}"',
          '    arsc = z.getinfo("resources.arsc")',
          '    assert arsc.compress_type == 0, f"resources.arsc compressed: {arsc.compress_type}"',
          '    dex = z.read("classes.dex")',
          '    for sym in (b"MainActivity", b"UssdAccessibilityService", b"SupportWebChromeClient", b"mapWebAssetPath", b"CallBridgeHelper", b"CallForegroundService", b"IncomingCallActivity", b"#FF012169"):',
          '        assert sym in dex, f"Missing symbol {sym!r} in classes.dex"',
          'print("Verified pure Gradle dashen-superapp.apk!")',
        ].join('\n'),
        dashenApkPath,
      ],
      { env, stdio: 'inherit' }
    );
    fs.rmSync(dashenAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(alignedDashen, { force: true });
    console.log('Successfully compiled and signed public/dashen-superapp.apk!');
  }
}

// 3. Build & sign standalone Ram control APK from android-ram-control/
console.log('[CI] Step 3/4: Checking & building RamControl.apk...');
const ramControlOutApk = path.join(rootDir, 'public', 'RamControl.apk');
if (fs.existsSync(ramControlDir)) {
  let ramControlUpToDate = false;
  if (fs.existsSync(ramControlOutApk)) {
    try {
      const existingRamStamp = execSync(
        `unzip -p "${ramControlOutApk}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      if (existingRamStamp === expectedRamControlStamp) {
        ramControlUpToDate = true;
      }
    } catch {
      ramControlUpToDate = false;
    }
  }

  if (ramControlUpToDate) {
    console.log('RamControl.apk already matches latest stamp. Skipping rebuild.');
  } else {
    console.log('Building RamControl.apk from android-ram-control/...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(ramControlDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    const ramAssetsWebDir = path.join(ramControlDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(ramAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, ramAssetsWebDir, { recursive: true });

    // Android Gradle / aapt2 ignores asset directories starting with "_" (e.g. "_next") by default!
    // Rename assets/web/_next -> assets/web/next_bundle so MainActivity serves all Next.js JS & CSS chunks reliably.
    const rawNextDir = path.join(ramAssetsWebDir, '_next');
    const safeNextDir = path.join(ramAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawNextDir)) {
      fs.rmSync(safeNextDir, { recursive: true, force: true });
      fs.renameSync(rawNextDir, safeNextDir);
    }

    // Prune unused customer banking routes, screenshots, logos, and route-specific JS bundles not needed by RamControl.apk
    // (Keeps ram-control.html/txt, layout, CSS, shared vendor chunks, and next_bundle/static/chunks/app/ram-control/)
    for (const rootEntry of fs.readdirSync(ramAssetsWebDir)) {
      if (rootEntry.endsWith('.idsig')) {
        fs.rmSync(path.join(ramAssetsWebDir, rootEntry), { force: true });
      }
    }
    for (const unusedRel of [
      'screens',
      'dashen-assets',
      'index.html',
      'index.txt',
      'dashen.html',
      'dashen.txt',
      'dashen',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-receipt',
      'dashen-preview.html',
      'dashen-preview.txt',
      'dashen-preview',
      'messages.html',
      'messages.txt',
      'messages',
      'aureceipt.html',
      'aureceipt.txt',
      'aureceipt',
      'official-receipt.html',
      'official-receipt.txt',
      'official-receipt',
      'download.html',
      'download.txt',
      'download',
      'sw.js',
    ]) {
      fs.rmSync(path.join(ramAssetsWebDir, unusedRel), { recursive: true, force: true });
    }
    const ramAssetsPublicDir = path.join(ramAssetsWebDir, 'assets');
    if (fs.existsSync(ramAssetsPublicDir)) {
      const keepRamAssets = new Set(['cbe_birr_logo.png', 'cbe_birr_logo_192.png']);
      for (const entry of fs.readdirSync(ramAssetsPublicDir)) {
        if (!keepRamAssets.has(entry)) {
          fs.rmSync(path.join(ramAssetsPublicDir, entry), { recursive: true, force: true });
        }
      }
    }
    const ramAppChunksDir = path.join(safeNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(ramAppChunksDir)) {
      for (const entry of fs.readdirSync(ramAppChunksDir)) {
        const keepChunk =
          entry.startsWith('ram-control') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(ramAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }
    const ramPngSaved = await optimizePngsInDir(ramAssetsWebDir);
    console.log(`[RamControl] Pruned unused routes/assets & saved ${(ramPngSaved / 1024).toFixed(1)} KB on PNGs.`);

    fs.writeFileSync(path.join(ramAssetsWebDir, 'build-stamp.txt'), expectedRamControlStamp, 'utf8');

    runGradleAssembleRelease(ramControlDir, 'RamControl');

    const ramReleaseDir = path.join(ramControlDir, 'app', 'build', 'outputs', 'apk', 'release');
    const ramUnsignedApk = path.join(ramReleaseDir, 'app-release-unsigned.apk');
    const ramGradleApk = path.join(ramReleaseDir, 'app-release.apk');
    const ramInputApk = fs.existsSync(ramUnsignedApk) ? ramUnsignedApk : ramGradleApk;
    if (!fs.existsSync(ramInputApk)) {
      throw new Error(`Ram control release APK output not found in ${ramReleaseDir}`);
    }

    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "assets/web/ram-control.html" in names, "Missing assets/web/ram-control.html"',
          '    html = z.read("assets/web/ram-control.html").decode("utf-8", "replace")',
          '    refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '    assert refs, "No static chunks found in ram-control.html"',
          '    missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '    assert not missing, f"RamControl APK missing referenced chunks: {missing}"',
          'print(f"Verified RamControl APK: all {len(refs)} referenced Next.js chunks/CSS present.")',
        ].join('\n'),
        ramInputApk,
      ],
      { env, stdio: 'inherit' }
    );

    const ramAlignedApk = '/tmp/ramcontrol-aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${ramInputApk}" "${ramAlignedApk}"`, { env, stdio: 'inherit' });

    const usePermanentRamKey = fs.existsSync(ramKeyPk8) && fs.existsSync(ramCertPem);
    const ramFallbackKs = '/tmp/ram-control-release.jks';
    if (!usePermanentRamKey && !fs.existsSync(ramFallbackKs)) {
      execSync(
        `keytool -genkeypair -v -keystore "${ramFallbackKs}" -alias ramcontrol -keyalg RSA -keysize 2048 -validity 10000 -storepass ramcontrol123 -keypass ramcontrol123 -dname "CN=RamControl, OU=Owner, O=RamControl, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const ramSignArgs = usePermanentRamKey
      ? `--key "${ramKeyPk8}" --cert "${ramCertPem}"`
      : `--ks "${ramFallbackKs}" --ks-pass pass:ramcontrol123 --key-pass pass:ramcontrol123 --ks-key-alias ramcontrol`;
    execSync(
      `"${apksignerBin}" sign ${ramSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${ramControlOutApk}" "${ramAlignedApk}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --print-certs "${ramControlOutApk}"`, { env, stdio: 'inherit' });
    fs.rmSync(ramAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(ramAlignedApk, { force: true });
    console.log(`Successfully compiled and signed public/RamControl.apk (${usePermanentRamKey ? 'permanent repo key' : 'fallback keystore'})!`);
  }
}

// 3b. Build & sign standalone Samsung One UI Phone Dialer APK from android-dialer/
console.log('[CI] Step 3b/4: Checking & building SamsungDialer.apk...');
const dialerOutApk = path.join(rootDir, 'public', 'SamsungDialer.apk');
const cbeDialerAliasApk = path.join(rootDir, 'public', 'CBEDialer.apk');
const dialerLogoPng = path.join(rootDir, 'public', 'assets', 'samsung_dialer_logo.png');
if (fs.existsSync(dialerDir)) {
  let dialerUpToDate = false;
  if (fs.existsSync(dialerOutApk)) {
    try {
      const existingDialerStamp = execSync(
        `unzip -p "${dialerOutApk}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      if (existingDialerStamp === expectedDialerStamp) {
        dialerUpToDate = true;
      }
    } catch {
      dialerUpToDate = false;
    }
  }

  if (dialerUpToDate) {
    console.log('SamsungDialer.apk already matches latest stamp. Skipping rebuild.');
    if (!fs.existsSync(cbeDialerAliasApk)) {
      fs.copyFileSync(dialerOutApk, cbeDialerAliasApk);
    }
  } else {
    console.log('Building SamsungDialer.apk from android-dialer/...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(dialerDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    // Generate clean multi-density launcher icons from samsung_dialer_logo.png
    const dialerResDir = path.join(dialerDir, 'app', 'src', 'main', 'res');
    if (sharedSharpMod && fs.existsSync(dialerLogoPng)) {
      const densitySizes = [
        ['mipmap-mdpi', 48],
        ['mipmap-hdpi', 72],
        ['mipmap-xhdpi', 96],
        ['mipmap-xxhdpi', 144],
        ['mipmap-xxxhdpi', 192],
      ];
      for (const [folder, size] of densitySizes) {
        const outMipDir = path.join(dialerResDir, folder);
        fs.mkdirSync(outMipDir, { recursive: true });
        await sharedSharpMod(dialerLogoPng).resize(size, size).png().toFile(path.join(outMipDir, 'ic_launcher.png'));
        await sharedSharpMod(dialerLogoPng).resize(size, size).png().toFile(path.join(outMipDir, 'ic_launcher_round.png'));
      }
    }

    const dialerAssetsWebDir = path.join(dialerDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(dialerAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, dialerAssetsWebDir, { recursive: true });

    const rawNextDir = path.join(dialerAssetsWebDir, '_next');
    const safeNextDir = path.join(dialerAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawNextDir)) {
      fs.rmSync(safeNextDir, { recursive: true, force: true });
      fs.renameSync(rawNextDir, safeNextDir);
    }

    for (const rootEntry of fs.readdirSync(dialerAssetsWebDir)) {
      if (rootEntry.endsWith('.idsig')) {
        fs.rmSync(path.join(dialerAssetsWebDir, rootEntry), { force: true });
      }
    }
    for (const unusedRel of [
      'screens',
      'dashen-assets',
      'index.html',
      'index.txt',
      'dashen.html',
      'dashen.txt',
      'dashen',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-receipt',
      'dashen-preview.html',
      'dashen-preview.txt',
      'dashen-preview',
      'messages.html',
      'messages.txt',
      'messages',
      'ram-control.html',
      'ram-control.txt',
      'ram-control',
      'aureceipt.html',
      'aureceipt.txt',
      'aureceipt',
      'official-receipt.html',
      'official-receipt.txt',
      'official-receipt',
      'download.html',
      'download.txt',
      'download',
      'sw.js',
    ]) {
      fs.rmSync(path.join(dialerAssetsWebDir, unusedRel), { recursive: true, force: true });
    }
    const dialerAssetsPublicDir = path.join(dialerAssetsWebDir, 'assets');
    if (fs.existsSync(dialerAssetsPublicDir)) {
      const keepDialerAssets = new Set(['samsung_dialer_logo.png', 'cbe_birr_logo.png', 'cbe_birr_logo_192.png', 'aistudio']);
      for (const entry of fs.readdirSync(dialerAssetsPublicDir)) {
        if (!keepDialerAssets.has(entry)) {
          fs.rmSync(path.join(dialerAssetsPublicDir, entry), { recursive: true, force: true });
        }
      }
      const dialerAistudioDir = path.join(dialerAssetsPublicDir, 'aistudio');
      if (fs.existsSync(dialerAistudioDir)) {
        const keepMp3s = new Set([
          'cbe_951_welcome_lang.mp3',
          'cbe_951_amharic_menu.mp3',
          'cbe_951_amharic_menu_repeat.mp3',
          '951and_4_ferst__3__c0d8a32c.mp3',
          'Custmersuportlast_0d3b0df8.mp3',
        ]);
        for (const f of fs.readdirSync(dialerAistudioDir)) {
          if (!keepMp3s.has(f)) {
            fs.rmSync(path.join(dialerAistudioDir, f), { recursive: true, force: true });
          }
        }
      }
    }
    const dialerAppChunksDir = path.join(safeNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(dialerAppChunksDir)) {
      for (const entry of fs.readdirSync(dialerAppChunksDir)) {
        const keepChunk =
          entry.startsWith('dialer') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(dialerAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }
    await optimizePngsInDir(dialerAssetsWebDir);
    fs.writeFileSync(path.join(dialerAssetsWebDir, 'build-stamp.txt'), expectedDialerStamp, 'utf8');

    runGradleAssembleRelease(dialerDir, 'SamsungDialer');

    const dialerReleaseDir = path.join(dialerDir, 'app', 'build', 'outputs', 'apk', 'release');
    const dialerUnsignedApk = path.join(dialerReleaseDir, 'app-release-unsigned.apk');
    const dialerGradleApk = path.join(dialerReleaseDir, 'app-release.apk');
    const dialerInputApk = fs.existsSync(dialerUnsignedApk) ? dialerUnsignedApk : dialerGradleApk;
    if (!fs.existsSync(dialerInputApk)) {
      throw new Error(`SamsungDialer release APK output not found in ${dialerReleaseDir}`);
    }

    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "classes.dex" in names, "Missing classes.dex"',
          '    assert "classes2.dex" not in names, "Unexpected classes2.dex"',
          '    assert "assets/web/dialer.html" in names, "Missing assets/web/dialer.html"',
          '    html = z.read("assets/web/dialer.html").decode("utf-8", "replace")',
          '    refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '    assert refs, "No static chunks found in dialer.html"',
          '    missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '    assert not missing, f"SamsungDialer APK missing referenced chunks: {missing}"',
          'print(f"Verified SamsungDialer APK: all {len(refs)} referenced Next.js chunks/CSS present.")',
        ].join('\n'),
        dialerInputApk,
      ],
      { env, stdio: 'inherit' }
    );

    const dialerAlignedApk = '/tmp/samsung-dialer-aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${dialerInputApk}" "${dialerAlignedApk}"`, { env, stdio: 'inherit' });

    const cbeKeyPk8D = path.join(keystoresDir, 'cbe-banking.pk8');
    const cbeCertPemD = path.join(keystoresDir, 'cbe-banking.pem');
    const usePermanentDialerKey = fs.existsSync(cbeKeyPk8D) && fs.existsSync(cbeCertPemD);
    const dialerFallbackKs = '/tmp/samsung-dialer-release.jks';
    if (!usePermanentDialerKey && !fs.existsSync(dialerFallbackKs)) {
      execSync(
        `keytool -genkeypair -v -keystore "${dialerFallbackKs}" -alias dialerkey -keyalg RSA -keysize 2048 -validity 10000 -storepass dialer123 -keypass dialer123 -dname "CN=SamsungDialer, OU=Phone, O=CBE, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const dialerSignArgs = usePermanentDialerKey
      ? `--key "${cbeKeyPk8D}" --cert "${cbeCertPemD}"`
      : `--ks "${dialerFallbackKs}" --ks-pass pass:dialer123 --key-pass pass:dialer123 --ks-key-alias dialerkey`;
    execSync(
      `"${apksignerBin}" sign ${dialerSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${dialerOutApk}" "${dialerAlignedApk}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --print-certs "${dialerOutApk}"`, { env, stdio: 'inherit' });
    fs.copyFileSync(dialerOutApk, cbeDialerAliasApk);
    fs.rmSync(dialerAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(dialerAlignedApk, { force: true });
    console.log('Successfully compiled and signed public/SamsungDialer.apk and public/CBEDialer.apk!');
  }
}

// 3c. Build & sign standalone CBE Support Desk APK from android-support/
console.log('[CI] Step 3c/4: Checking & building CBESupport.apk...');
const supportOutApk = path.join(rootDir, 'public', 'CBESupport.apk');
if (fs.existsSync(supportDir)) {
  let supportUpToDate = false;
  if (fs.existsSync(supportOutApk)) {
    try {
      const existingSupportStamp = execSync(
        `unzip -p "${supportOutApk}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      if (existingSupportStamp === expectedSupportStamp) {
        supportUpToDate = true;
      }
    } catch {
      supportUpToDate = false;
    }
  }

  if (supportUpToDate) {
    console.log('CBESupport.apk already matches latest stamp. Skipping rebuild.');
  } else {
    console.log('Building CBESupport.apk from android-support/...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(supportDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    const supportAssetsWebDir = path.join(supportDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(supportAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, supportAssetsWebDir, { recursive: true });

    const rawNextDir = path.join(supportAssetsWebDir, '_next');
    const safeNextDir = path.join(supportAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawNextDir)) {
      fs.rmSync(safeNextDir, { recursive: true, force: true });
      fs.renameSync(rawNextDir, safeNextDir);
    }

    for (const rootEntry of fs.readdirSync(supportAssetsWebDir)) {
      if (rootEntry.endsWith('.idsig')) {
        fs.rmSync(path.join(supportAssetsWebDir, rootEntry), { force: true });
      }
    }
    for (const unusedRel of [
      'screens',
      'index.html',
      'index.txt',
      'dashen.html',
      'dashen.txt',
      'dashen',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-receipt',
      'dashen-preview.html',
      'dashen-preview.txt',
      'dashen-preview',
      'dialer.html',
      'dialer.txt',
      'dialer',
      'messages.html',
      'messages.txt',
      'messages',
      'ram-control.html',
      'ram-control.txt',
      'ram-control',
      'aureceipt.html',
      'aureceipt.txt',
      'aureceipt',
      'official-receipt.html',
      'official-receipt.txt',
      'official-receipt',
      'download.html',
      'download.txt',
      'download',
      'sw.js',
    ]) {
      fs.rmSync(path.join(supportAssetsWebDir, unusedRel), { recursive: true, force: true });
    }
    const supportDashenAssetsDir = path.join(supportAssetsWebDir, 'dashen-assets');
    if (fs.existsSync(supportDashenAssetsDir)) {
      for (const entry of fs.readdirSync(supportDashenAssetsDir)) {
        if (entry !== 'DashenLogo2.png') {
          fs.rmSync(path.join(supportDashenAssetsDir, entry), { recursive: true, force: true });
        }
      }
    }
    const supportAssetsPublicDir = path.join(supportAssetsWebDir, 'assets');
    if (fs.existsSync(supportAssetsPublicDir)) {
      const keepSupportAssets = new Set(['cbe_birr_logo.png', 'cbe_birr_logo_192.png']);
      for (const entry of fs.readdirSync(supportAssetsPublicDir)) {
        if (!keepSupportAssets.has(entry)) {
          fs.rmSync(path.join(supportAssetsPublicDir, entry), { recursive: true, force: true });
        }
      }
    }
    const supportAppChunksDir = path.join(safeNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(supportAppChunksDir)) {
      for (const entry of fs.readdirSync(supportAppChunksDir)) {
        const keepChunk =
          entry.startsWith('support') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(supportAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }
    await optimizePngsInDir(supportAssetsWebDir);
    fs.writeFileSync(path.join(supportAssetsWebDir, 'build-stamp.txt'), expectedSupportStamp, 'utf8');

    runGradleAssembleRelease(supportDir, 'CBESupport');

    const supportReleaseDir = path.join(supportDir, 'app', 'build', 'outputs', 'apk', 'release');
    const supportUnsignedApk = path.join(supportReleaseDir, 'app-release-unsigned.apk');
    const supportGradleApk = path.join(supportReleaseDir, 'app-release.apk');
    const supportInputApk = fs.existsSync(supportUnsignedApk) ? supportUnsignedApk : supportGradleApk;
    if (!fs.existsSync(supportInputApk)) {
      throw new Error(`CBESupport release APK output not found in ${supportReleaseDir}`);
    }

    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "classes.dex" in names, "Missing classes.dex"',
          '    assert "assets/web/support.html" in names, "Missing assets/web/support.html"',
          '    html = z.read("assets/web/support.html").decode("utf-8", "replace")',
          '    refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '    assert refs, "No static chunks found in support.html"',
          '    missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '    assert not missing, f"CBESupport APK missing referenced chunks: {missing}"',
          'print(f"Verified CBESupport APK: all {len(refs)} referenced Next.js chunks/CSS present.")',
        ].join('\n'),
        supportInputApk,
      ],
      { env, stdio: 'inherit' }
    );

    const supportAlignedApk = '/tmp/cbe-support-aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${supportInputApk}" "${supportAlignedApk}"`, { env, stdio: 'inherit' });

    const cbeKeyPk8S = path.join(keystoresDir, 'cbe-banking.pk8');
    const cbeCertPemS = path.join(keystoresDir, 'cbe-banking.pem');
    const usePermanentSupportKey = fs.existsSync(cbeKeyPk8S) && fs.existsSync(cbeCertPemS);
    const supportFallbackKs = '/tmp/cbe-support-release.jks';
    if (!usePermanentSupportKey && !fs.existsSync(supportFallbackKs)) {
      execSync(
        `keytool -genkeypair -v -keystore "${supportFallbackKs}" -alias supportkey -keyalg RSA -keysize 2048 -validity 10000 -storepass support123 -keypass support123 -dname "CN=CBESupport, OU=Support, O=CBE, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const supportSignArgs = usePermanentSupportKey
      ? `--key "${cbeKeyPk8S}" --cert "${cbeCertPemS}"`
      : `--ks "${supportFallbackKs}" --ks-pass pass:support123 --key-pass pass:support123 --ks-key-alias supportkey`;
    execSync(
      `"${apksignerBin}" sign ${supportSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${supportOutApk}" "${supportAlignedApk}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --print-certs "${supportOutApk}"`, { env, stdio: 'inherit' });
    fs.rmSync(supportAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(supportAlignedApk, { force: true });
    console.log('Successfully compiled and signed public/CBESupport.apk!');
  }
}

// 3d. Build & sign standalone Download APK store from android-downloader/
console.log('[CI] Step 3d/4: Checking & building DownloadAPK.apk...');
const downloaderOutApk = path.join(rootDir, 'public', 'DownloadAPK.apk');
if (fs.existsSync(downloaderDir)) {
  let downloaderUpToDate = false;
  if (fs.existsSync(downloaderOutApk)) {
    try {
      const existingDownloaderStamp = execSync(
        `unzip -p "${downloaderOutApk}" assets/web/build-stamp.txt 2>/dev/null || true`,
        { encoding: 'utf8' }
      ).trim();
      if (existingDownloaderStamp === expectedDownloaderStamp) {
        downloaderUpToDate = true;
      }
    } catch {
      downloaderUpToDate = false;
    }
  }

  if (downloaderUpToDate) {
    console.log('DownloadAPK.apk already matches latest stamp. Skipping rebuild.');
  } else {
    console.log('Building DownloadAPK.apk from android-downloader/...');
    const outWebDir = ensureStaticWebExport();
    fs.writeFileSync(path.join(downloaderDir, 'local.properties'), `sdk.dir=${sdkDir}\n`);

    const dlAssetsWebDir = path.join(downloaderDir, 'app', 'src', 'main', 'assets', 'web');
    fs.rmSync(dlAssetsWebDir, { recursive: true, force: true });
    fs.cpSync(outWebDir, dlAssetsWebDir, { recursive: true });

    const rawNextDir = path.join(dlAssetsWebDir, '_next');
    const safeNextDir = path.join(dlAssetsWebDir, 'next_bundle');
    if (fs.existsSync(rawNextDir)) {
      fs.rmSync(safeNextDir, { recursive: true, force: true });
      fs.renameSync(rawNextDir, safeNextDir);
    }

    for (const rootEntry of fs.readdirSync(dlAssetsWebDir)) {
      if (rootEntry.endsWith('.idsig')) {
        fs.rmSync(path.join(dlAssetsWebDir, rootEntry), { force: true });
      }
    }
    for (const unusedRel of [
      'screens',
      'index.html',
      'index.txt',
      'dashen.html',
      'dashen.txt',
      'dashen',
      'dashen-receipt.html',
      'dashen-receipt.txt',
      'dashen-receipt',
      'dashen-preview.html',
      'dashen-preview.txt',
      'dashen-preview',
      'dialer.html',
      'dialer.txt',
      'dialer',
      'messages.html',
      'messages.txt',
      'messages',
      'ram-control.html',
      'ram-control.txt',
      'ram-control',
      'support.html',
      'support.txt',
      'support',
      'aureceipt.html',
      'aureceipt.txt',
      'aureceipt',
      'official-receipt.html',
      'official-receipt.txt',
      'official-receipt',
      'sw.js',
    ]) {
      fs.rmSync(path.join(dlAssetsWebDir, unusedRel), { recursive: true, force: true });
    }
    const dlDashenAssetsDir = path.join(dlAssetsWebDir, 'dashen-assets');
    if (fs.existsSync(dlDashenAssetsDir)) {
      for (const entry of fs.readdirSync(dlDashenAssetsDir)) {
        if (entry !== 'DashenLogo2.png') {
          fs.rmSync(path.join(dlDashenAssetsDir, entry), { recursive: true, force: true });
        }
      }
    }
    const dlAssetsPublicDir = path.join(dlAssetsWebDir, 'assets');
    if (fs.existsSync(dlAssetsPublicDir)) {
      const keepDlAssets = new Set(['cbe_birr_logo.png', 'cbe_birr_logo_192.png']);
      for (const entry of fs.readdirSync(dlAssetsPublicDir)) {
        if (!keepDlAssets.has(entry)) {
          fs.rmSync(path.join(dlAssetsPublicDir, entry), { recursive: true, force: true });
        }
      }
    }
    const dlAppChunksDir = path.join(safeNextDir, 'static', 'chunks', 'app');
    if (fs.existsSync(dlAppChunksDir)) {
      for (const entry of fs.readdirSync(dlAppChunksDir)) {
        const keepChunk =
          entry.startsWith('download') ||
          entry.startsWith('layout-') ||
          entry.startsWith('error-') ||
          entry.startsWith('global-error-') ||
          entry.startsWith('not-found-') ||
          entry.startsWith('_not-found');
        if (!keepChunk) {
          fs.rmSync(path.join(dlAppChunksDir, entry), { recursive: true, force: true });
        }
      }
    }
    await optimizePngsInDir(dlAssetsWebDir);
    fs.writeFileSync(path.join(dlAssetsWebDir, 'build-stamp.txt'), expectedDownloaderStamp, 'utf8');

    runGradleAssembleRelease(downloaderDir, 'DownloadAPK');

    const dlReleaseDir = path.join(downloaderDir, 'app', 'build', 'outputs', 'apk', 'release');
    const dlUnsignedApk = path.join(dlReleaseDir, 'app-release-unsigned.apk');
    const dlGradleApk = path.join(dlReleaseDir, 'app-release.apk');
    const dlInputApk = fs.existsSync(dlUnsignedApk) ? dlUnsignedApk : dlGradleApk;
    if (!fs.existsSync(dlInputApk)) {
      throw new Error(`DownloadAPK release APK output not found in ${dlReleaseDir}`);
    }

    execFileSync(
      'python3',
      [
        '-c',
        [
          'import re, sys, zipfile',
          'apk = sys.argv[1]',
          'with zipfile.ZipFile(apk, "r") as z:',
          '    names = set(z.namelist())',
          '    assert "classes.dex" in names, "Missing classes.dex"',
          '    assert "assets/web/download.html" in names, "Missing assets/web/download.html"',
          '    html = z.read("assets/web/download.html").decode("utf-8", "replace")',
          '    refs = set(re.findall(r"static/(?:chunks|css)/[^\\\"\\\'\\\\\\\\]+", html))',
          '    assert refs, "No static chunks found in download.html"',
          '    missing = [r for r in sorted(refs) if f"assets/web/next_bundle/{r}" not in names]',
          '    assert not missing, f"DownloadAPK missing referenced chunks: {missing}"',
          'print(f"Verified DownloadAPK: all {len(refs)} referenced Next.js chunks/CSS present.")',
        ].join('\n'),
        dlInputApk,
      ],
      { env, stdio: 'inherit' }
    );

    const dlAlignedApk = '/tmp/cbe-downloader-aligned.apk';
    execSync(`"${zipalignBin}" -f -p 4 "${dlInputApk}" "${dlAlignedApk}"`, { env, stdio: 'inherit' });

    const cbeKeyPk8Dl = path.join(keystoresDir, 'cbe-banking.pk8');
    const cbeCertPemDl = path.join(keystoresDir, 'cbe-banking.pem');
    const usePermanentDlKey = fs.existsSync(cbeKeyPk8Dl) && fs.existsSync(cbeCertPemDl);
    const dlFallbackKs = '/tmp/cbe-downloader-release.jks';
    if (!usePermanentDlKey && !fs.existsSync(dlFallbackKs)) {
      execSync(
        `keytool -genkeypair -v -keystore "${dlFallbackKs}" -alias downloaderkey -keyalg RSA -keysize 2048 -validity 10000 -storepass downloader123 -keypass downloader123 -dname "CN=DownloadAPK, OU=Store, O=CBE, L=AddisAbaba, C=ET"`,
        { env, stdio: 'inherit' }
      );
    }
    const dlSignArgs = usePermanentDlKey
      ? `--key "${cbeKeyPk8Dl}" --cert "${cbeCertPemDl}"`
      : `--ks "${dlFallbackKs}" --ks-pass pass:downloader123 --key-pass pass:downloader123 --ks-key-alias downloaderkey`;
    execSync(
      `"${apksignerBin}" sign ${dlSignArgs} --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "${downloaderOutApk}" "${dlAlignedApk}"`,
      { env, stdio: 'inherit' }
    );
    execSync(`"${apksignerBin}" verify --print-certs "${downloaderOutApk}"`, { env, stdio: 'inherit' });
    fs.rmSync(dlAssetsWebDir, { recursive: true, force: true });
    fs.rmSync(dlAlignedApk, { force: true });
    console.log('Successfully compiled and signed public/DownloadAPK.apk!');
  }
}

fs.rmSync(webStageDir, { recursive: true, force: true });

const aapt2Bin = path.join(latestBuildTools, 'aapt2');
const readApkVersionMeta = (apkFile, fallbackCode, fallbackName) => {
  if (!fs.existsSync(apkFile) || !fs.existsSync(aapt2Bin)) {
    return { versionCode: fallbackCode, versionName: fallbackName };
  }
  try {
    const out = execFileSync(aapt2Bin, ['dump', 'badging', apkFile], {
      env,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    });
    const codeMatch = out.match(/versionCode='(\d+)'/);
    const nameMatch = out.match(/versionName='([^']+)'/);
    const parsedCode = codeMatch ? Number.parseInt(codeMatch[1], 10) : NaN;
    return {
      versionCode: Number.isFinite(parsedCode) && parsedCode > 0 ? parsedCode : fallbackCode,
      versionName: nameMatch && nameMatch[1] ? nameMatch[1] : fallbackName,
    };
  } catch {
    return { versionCode: fallbackCode, versionName: fallbackName };
  }
};

// 4. Write consolidated public/apk-version.json metadata
const apkVersionPath = path.join(rootDir, 'public', 'apk-version.json');
const ciRunNumMeta = Number.parseInt(process.env.GITHUB_RUN_NUMBER || '', 10);
const versionCodeMeta = Number.isFinite(ciRunNumMeta) ? ciRunNumMeta + 1000 : 1005;
const versionNameMeta = Number.isFinite(ciRunNumMeta) ? `1.0.${ciRunNumMeta + 90}` : '1.0.95';
const msgVersionNameFallback = Number.isFinite(ciRunNumMeta) ? `1.2.${ciRunNumMeta + 90}` : '1.2.95';
const cbeVersionCodeMeta = Number.isFinite(ciRunNumMeta) ? ciRunNumMeta + 1000 : 1005;
const cbeVersionNameMeta = Number.isFinite(ciRunNumMeta) ? `1.0.${ciRunNumMeta + 190}` : '1.0.195';

const cbeMetaInfo = readApkVersionMeta(cbeApkPath, cbeVersionCodeMeta, cbeVersionNameMeta);
const dashenMetaInfo = readApkVersionMeta(dashenApkPath, cbeVersionCodeMeta, cbeVersionNameMeta);
const msgMetaInfo = readApkVersionMeta(cbeOutApk, versionCodeMeta, msgVersionNameFallback);
const ramMetaInfo = readApkVersionMeta(ramControlOutApk, versionCodeMeta, versionNameMeta);
const dialerMetaInfo = readApkVersionMeta(dialerOutApk, versionCodeMeta, versionNameMeta);
const supportMetaInfo = readApkVersionMeta(supportOutApk, versionCodeMeta, versionNameMeta);
const downloaderMetaInfo = readApkVersionMeta(downloaderOutApk, versionCodeMeta, versionNameMeta);

const cbeBuf = fs.existsSync(cbeApkPath) ? fs.readFileSync(cbeApkPath) : null;
const dashenBuf = fs.existsSync(dashenApkPath) ? fs.readFileSync(dashenApkPath) : null;
const msgBuf = fs.existsSync(cbeOutApk) ? fs.readFileSync(cbeOutApk) : null;
const ramBuf = fs.existsSync(ramControlOutApk) ? fs.readFileSync(ramControlOutApk) : null;
const dialerBuf = fs.existsSync(dialerOutApk) ? fs.readFileSync(dialerOutApk) : null;
const supportBuf = fs.existsSync(supportOutApk) ? fs.readFileSync(supportOutApk) : null;
const downloaderBuf = fs.existsSync(downloaderOutApk) ? fs.readFileSync(downloaderOutApk) : null;
const cbeApkSha256 = cbeBuf ? crypto.createHash('sha256').update(cbeBuf).digest('hex') : '';
const dashenApkSha256 = dashenBuf ? crypto.createHash('sha256').update(dashenBuf).digest('hex') : '';
const msgApkSha256 = msgBuf ? crypto.createHash('sha256').update(msgBuf).digest('hex') : '';
const ramControlApkSha256 = ramBuf ? crypto.createHash('sha256').update(ramBuf).digest('hex') : '';
const dialerApkSha256 = dialerBuf ? crypto.createHash('sha256').update(dialerBuf).digest('hex') : '';
const supportApkSha256 = supportBuf ? crypto.createHash('sha256').update(supportBuf).digest('hex') : '';
const downloaderApkSha256 = downloaderBuf ? crypto.createHash('sha256').update(downloaderBuf).digest('hex') : '';
let prevMeta = null;
try {
  if (fs.existsSync(apkVersionPath)) {
    prevMeta = JSON.parse(fs.readFileSync(apkVersionPath, 'utf8'));
  }
} catch {
  prevMeta = null;
}
const prevRunNum =
  prevMeta && typeof prevMeta.runNumber === 'number' && Number.isFinite(prevMeta.runNumber)
    ? prevMeta.runNumber
    : null;
const nextRunNum = Number.isFinite(ciRunNumMeta) ? ciRunNumMeta : prevRunNum;
const previousRunNumber =
  nextRunNum !== null
    ? prevRunNum !== null && prevRunNum !== nextRunNum
      ? prevRunNum
      : typeof prevMeta?.previousRunNumber === 'number' && Number.isFinite(prevMeta.previousRunNumber)
      ? prevMeta.previousRunNumber
      : nextRunNum > 1
      ? nextRunNum - 1
      : null
    : null;
const ciCommitSha = (process.env.GITHUB_SHA || '').slice(0, 12);

if (
  !prevMeta ||
  prevMeta.cbeApkSha256 !== cbeApkSha256 ||
  prevMeta.dashenApkSha256 !== dashenApkSha256 ||
  prevMeta.msgApkSha256 !== msgApkSha256 ||
  prevMeta.ramControlApkSha256 !== ramControlApkSha256 ||
  prevMeta.dialerApkSha256 !== dialerApkSha256 ||
  prevMeta.supportApkSha256 !== supportApkSha256 ||
  prevMeta.downloaderApkSha256 !== downloaderApkSha256 ||
  prevMeta.cbeVersionCode !== cbeMetaInfo.versionCode ||
  prevMeta.dashenVersionCode !== dashenMetaInfo.versionCode ||
  prevMeta.msgVersionCode !== msgMetaInfo.versionCode ||
  prevMeta.ramControlVersionCode !== ramMetaInfo.versionCode ||
  prevMeta.dialerVersionCode !== dialerMetaInfo.versionCode ||
  prevMeta.supportVersionCode !== supportMetaInfo.versionCode ||
  prevMeta.downloaderVersionCode !== downloaderMetaInfo.versionCode ||
  prevMeta.webStamp !== expectedCbeStamp ||
  prevMeta.dashenStamp !== expectedDashenStamp ||
  prevMeta.ramControlStamp !== expectedRamControlStamp ||
  prevMeta.dialerStamp !== expectedDialerStamp ||
  prevMeta.supportStamp !== expectedSupportStamp ||
  prevMeta.downloaderStamp !== expectedDownloaderStamp ||
  (nextRunNum !== null && prevRunNum !== nextRunNum)
) {
  const versionMeta = {
    cbeVersionCode: cbeMetaInfo.versionCode,
    cbeVersionName: cbeMetaInfo.versionName,
    cbeApkSha256,
    cbeApkSize: cbeBuf ? cbeBuf.length : 0,
    dashenVersionCode: dashenMetaInfo.versionCode,
    dashenVersionName: dashenMetaInfo.versionName,
    dashenApkSha256,
    dashenApkSize: dashenBuf ? dashenBuf.length : 0,
    msgVersionCode: msgMetaInfo.versionCode,
    msgVersionName: msgMetaInfo.versionName,
    msgApkSha256,
    msgApkSize: msgBuf ? msgBuf.length : 0,
    ramControlVersionCode: ramMetaInfo.versionCode,
    ramControlVersionName: ramMetaInfo.versionName,
    ramControlApkSha256,
    ramControlApkSize: ramBuf ? ramBuf.length : 0,
    dialerVersionCode: dialerMetaInfo.versionCode,
    dialerVersionName: dialerMetaInfo.versionName,
    dialerApkSha256,
    dialerApkSize: dialerBuf ? dialerBuf.length : 0,
    supportVersionCode: supportMetaInfo.versionCode,
    supportVersionName: supportMetaInfo.versionName,
    supportApkSha256,
    supportApkSize: supportBuf ? supportBuf.length : 0,
    downloaderVersionCode: downloaderMetaInfo.versionCode,
    downloaderVersionName: downloaderMetaInfo.versionName,
    downloaderApkSha256,
    downloaderApkSize: downloaderBuf ? downloaderBuf.length : 0,
    webStamp: expectedCbeStamp,
    dashenStamp: expectedDashenStamp,
    ramControlStamp: expectedRamControlStamp,
    dialerStamp: expectedDialerStamp,
    supportStamp: expectedSupportStamp,
    downloaderStamp: expectedDownloaderStamp,
    previousRunNumber,
    runNumber: nextRunNum,
    ...(ciCommitSha ? { commitSha: ciCommitSha } : {}),
    updatedAt: new Date().toISOString(),
  };
  fs.writeFileSync(apkVersionPath, JSON.stringify(versionMeta, null, 2) + '\n', 'utf8');
  console.log('Wrote public/apk-version.json:', JSON.stringify(versionMeta));
}

