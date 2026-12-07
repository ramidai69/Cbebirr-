'use client';

import React, { useEffect, useState } from 'react';
import { Arimo } from 'next/font/google';
import { generateMatchedSquareQrDataUrl } from '@/lib/styled-qr';
import { getShortQrBaseUrl } from '@/lib/sms-webhook';
import PinchZoomContainer from './PinchZoomContainer';

const arimo = Arimo({
  subsets: ['latin'],
  weight: ['400', '500', '600', '700'],
  display: 'swap',
});

type WeightPresetKey = 'regular-matched' | 'medium-matched' | 'semibold-matched' | 'bold-matched';
type SoftnessKey = 'subtle' | 'medium' | 'light' | 'off';
type SampleAmountKey = 'png-5' | 'large-birr';

interface WeightPreset {
  key: WeightPresetKey;
  label: string;
  desc: string;
  fontFamily: string;
  bodyWeight: string;
  headingWeight: string;
  bodySize: number;
  inkColor: string;
}

interface SoftnessPreset {
  key: SoftnessKey;
  label: string;
  stdDeviation: number;
}

const WEIGHT_PRESETS: WeightPreset[] = [
  {
    key: 'regular-matched',
    label: 'PNG Match (400)',
    desc: 'Matches uploaded CBE receipt PNG weight (400 body + 700 section titles)',
    fontFamily: `${arimo.style.fontFamily}, 'Liberation Sans', Arial, Helvetica, sans-serif`,
    bodyWeight: '400',
    headingWeight: '700',
    bodySize: 11.1,
    inkColor: '#222222',
  },
  {
    key: 'medium-matched',
    label: 'Medium (500)',
    desc: 'Slightly darker 500 body + 700 section titles',
    fontFamily: `${arimo.style.fontFamily}, 'Liberation Sans', Arial, Helvetica, sans-serif`,
    bodyWeight: '500',
    headingWeight: '700',
    bodySize: 11.1,
    inkColor: '#1a1a1a',
  },
  {
    key: 'semibold-matched',
    label: 'SemiBold (600)',
    desc: '600 body + 700 section titles',
    fontFamily: `${arimo.style.fontFamily}, 'Liberation Sans', Arial, Helvetica, sans-serif`,
    bodyWeight: '600',
    headingWeight: '700',
    bodySize: 11.1,
    inkColor: '#161616',
  },
  {
    key: 'bold-matched',
    label: 'Bold (700)',
    desc: 'Full 700 weight across body and headings',
    fontFamily: `${arimo.style.fontFamily}, 'Liberation Sans', Arial, Helvetica, sans-serif`,
    bodyWeight: '700',
    headingWeight: '700',
    bodySize: 11.1,
    inkColor: '#141414',
  },
];

const SOFTNESS_PRESETS: SoftnessPreset[] = [
  { key: 'subtle', label: 'PNG Soft (0.28)', stdDeviation: 0.28 },
  { key: 'medium', label: 'Softer (0.38)', stdDeviation: 0.38 },
  { key: 'light', label: 'Light (0.16)', stdDeviation: 0.16 },
  { key: 'off', label: 'Sharp (0)', stdDeviation: 0 },
];

const SAMPLES: Record<
  SampleAmountKey,
  {
    label: string;
    ref: string;
    orderId: string;
    amt: string;
    user: string;
    acc: string;
    rec: string;
    creditNameLines: string[];
    recvNameLines: string[];
    date: string;
    serviceCharge: string;
    vat: string;
    tip: string;
    totalPaid: string;
    words: string;
    reason: string;
    status: string;
    referenceVal: string;
    channel: string;
  }
> = {
  'png-5': {
    label: '5.00 ETB (Screenshot Match)',
    ref: 'DG831HZCWFB',
    orderId: 'DG831HZCWFB',
    amt: '5.00',
    user: 'Endale Wakijira Gudeto',
    acc: '0931325262',
    rec: '0987508140',
    creditNameLines: ['0987508140 - FRAOL ENDALE', 'WAGARI'],
    recvNameLines: ['0987508140 - FRAOL ENDALE', 'WAGARI'],
    date: '2026-07-08 13:52',
    serviceCharge: '0.00',
    vat: '0.00',
    tip: '0.00',
    totalPaid: '5.00',
    words: 'Five ETB and  zero Cents .',
    reason: 'Send Money',
    status: 'Completed',
    referenceVal: '',
    channel: 'API',
  },
  'large-birr': {
    label: '125,450.75 ETB (Bizu Birr Test)',
    ref: 'FT26336K8M2P',
    orderId: 'FT26336K8M2P',
    amt: '125450.75',
    user: 'Aymen Nigatu Yimam',
    acc: '0959754788',
    rec: '1000482910384',
    creditNameLines: ['1000482910384 - CBE Bank Account'],
    recvNameLines: ['ABEBE KEBEDE TESEMA'],
    date: '2026-12-02 14:35',
    serviceCharge: '627.25',
    vat: '94.09',
    tip: '0.00',
    totalPaid: '126172.09',
    words: 'One Hundred Twenty Five Thousand Four Hundred Fifty ETB and Seventy Five Cents .',
    reason: 'Customer transfer to CBE account',
    status: 'Completed',
    referenceVal: '',
    channel: 'API',
  },
};

export default function OfficialReceiptPreview() {
  const [weightKey, setWeightKey] = useState<WeightPresetKey>('bold-matched');
  const [softnessKey, setSoftnessKey] = useState<SoftnessKey>('subtle');
  const [sampleKey, setSampleKey] = useState<SampleAmountKey>('png-5');
  const [squareQrUrl, setSquareQrUrl] = useState<string>('');

  const preset = WEIGHT_PRESETS.find((p) => p.key === weightKey) || WEIGHT_PRESETS[0];
  const softness = SOFTNESS_PRESETS.find((s) => s.key === softnessKey) || SOFTNESS_PRESETS[0];
  const sample = SAMPLES[sampleKey];

  useEffect(() => {
    let active = true;
    const qrTarget = `${getShortQrBaseUrl()}/r/${encodeURIComponent(sample.ref)}`;
    generateMatchedSquareQrDataUrl(qrTarget, 240)
      .then((dataUrl) => {
        if (active) setSquareQrUrl(dataUrl);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [sample.ref]);

  const textFilterAttr = softness.stdDeviation > 0 ? 'url(#png-text-softness)' : undefined;

  return (
    <div
      className="w-full h-full min-h-screen bg-[#f0f2f5] text-slate-800 select-none flex flex-col items-center overflow-y-auto overflow-x-hidden pb-6"
      style={{ WebkitTextSizeAdjust: '100%', textSizeAdjust: '100%' }}
    >
      {/* Preview Controls (Preview Only — Live Receipt untouched) */}
      <div className="w-full max-w-[480px] px-2 pt-3 pb-2 shrink-0 z-30">
        <div className="bg-white/95 backdrop-blur border border-slate-200 rounded-xl shadow-sm p-2.5 space-y-2">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[11px] font-bold uppercase tracking-wider text-[#6b1d6b]">
              Receipt PNG Alignment Preview
            </span>
            <span className="text-[10px] font-medium text-slate-500">
              Pinch to zoom &amp; compare
            </span>
          </div>

          {/* Sample Amount Toggle (5.00 Screenshot vs Bizu Birr Right-Expand Test) */}
          <div className="grid grid-cols-2 gap-1.5">
            {(['png-5', 'large-birr'] as SampleAmountKey[]).map((key) => {
              const active = sampleKey === key;
              return (
                <button
                  key={key}
                  type="button"
                  onClick={() => setSampleKey(key)}
                  className={`px-2 py-1.5 rounded-lg text-[11px] font-semibold border transition-all text-center cursor-pointer ${
                    active
                      ? 'bg-emerald-700 text-white border-emerald-700 shadow-xs'
                      : 'bg-slate-50 text-slate-700 border-slate-200 hover:bg-slate-100'
                  }`}
                >
                  {SAMPLES[key].label}
                </button>
              );
            })}
          </div>

          {/* Font Weight Presets */}
          <div className="grid grid-cols-2 gap-1.5">
            {WEIGHT_PRESETS.map((item) => {
              const active = item.key === weightKey;
              return (
                <button
                  key={item.key}
                  type="button"
                  onClick={() => setWeightKey(item.key)}
                  className={`px-2 py-1.5 rounded-lg text-[11px] font-semibold border transition-all text-left cursor-pointer ${
                    active
                      ? 'bg-[#6b1d6b] text-white border-[#6b1d6b] shadow-xs'
                      : 'bg-slate-50 text-slate-700 border-slate-200 hover:bg-slate-100'
                  }`}
                >
                  {item.label}
                </button>
              );
            })}
          </div>

          {/* PNG Softness (Debzez) Presets */}
          <div className="grid grid-cols-4 gap-1">
            {SOFTNESS_PRESETS.map((item) => {
              const active = item.key === softnessKey;
              return (
                <button
                  key={item.key}
                  type="button"
                  onClick={() => setSoftnessKey(item.key)}
                  className={`px-1.5 py-1 rounded-md text-[10px] font-semibold border transition-all text-center cursor-pointer ${
                    active
                      ? 'bg-slate-900 text-white border-slate-900'
                      : 'bg-slate-50 text-slate-600 border-slate-200 hover:bg-slate-100'
                  }`}
                >
                  {item.label}
                </button>
              );
            })}
          </div>

          <p className="text-[10.5px] text-slate-600">{preset.desc}</p>
        </div>
      </div>

      {/* Exact Official Receipt Canvas with Pinch-to-Zoom */}
      <PinchZoomContainer
        resetKey={`${weightKey}-${softnessKey}-${sampleKey}`}
        className="w-full flex-1 flex flex-col items-center justify-start px-2 sm:px-4"
        contentClassName="w-full max-w-[440px] sm:max-w-[480px] bg-white shadow-2xl rounded-lg border border-slate-300/80 overflow-hidden font-sans relative"
      >
        <svg
          id="official-vat-receipt-preview-svg"
          viewBox="0 0 665 912"
          className="w-full h-auto block select-none pointer-events-none"
          style={{ shapeRendering: 'geometricPrecision', textRendering: 'geometricPrecision' }}
        >
          <defs>
            {softness.stdDeviation > 0 && (
              <filter
                id="png-text-softness"
                filterUnits="userSpaceOnUse"
                x="0"
                y="0"
                width="665"
                height="912"
              >
                <feGaussianBlur in="SourceGraphic" stdDeviation={softness.stdDeviation} />
              </filter>
            )}
          </defs>

          {/* Untouched authentic background graphics: CBE emblem, CBEBirr Plus icon, borders, circular stamp */}
          <image
            href="/screens/official_receipt_hq.png"
            width="665"
            height="912"
            preserveAspectRatio="none"
            style={{ imageRendering: '-webkit-optimize-contrast' }}
          />

          {/* ===================================================================== */}
          {/* LAYER 1: CRISP BACKGROUND-MATCHED MASKS (TEXT ONLY — ZERO GRAPHICS)   */}
          {/* ===================================================================== */}
          <g>
            {/* Header Banner Text Masks (#800080 — leaves top-left emblem & top-right CBEBirr Plus icon untouched) */}
            <rect x="236" y="0" width="206" height="17" fill="#800080" />
            <rect x="236" y="31" width="206" height="18" fill="#800080" />
            <rect x="308" y="56" width="60" height="16" fill="#800080" />

            {/* Left Column: Company Address & Other Information */}
            <rect x="4" y="83" width="275" height="225" fill="#ffffff" />

            {/* Right Column: Customer Information Labels & Customer Name Value */}
            <rect x="346" y="83" width="314" height="204" fill="#ffffff" />

            {/* Section 1 Heading ("Transaction Information" — cleanly between black lines y=317 & y=340) */}
            <rect x="255" y="318.2" width="160" height="15" fill="#ffffff" />

            {/* Transaction Info Left Labels (x=4..119, completely left of CBE Stamp) */}
            <rect x="4" y="355" width="115" height="132" fill="#ffffff" />

            {/* Transaction Info Right Values (x=435..660, completely right of CBE Stamp) */}
            <rect x="435" y="354" width="225" height="134" fill="#ffffff" />

            {/* Section 2 Heading ("Transaction Details" — strictly inside #800080 bar) */}
            <rect x="260" y="502" width="132" height="14" fill="#800080" />

            {/* Table Header Labels (strictly inside #800080 bar) */}
            <rect x="4" y="535.5" width="90" height="16" fill="#800080" />
            <rect x="285" y="535.5" width="115" height="15" fill="#800080" />
            <rect x="536" y="535.5" width="60" height="15" fill="#800080" />

            {/* Table Values Row */}
            <rect x="14" y="563" width="250" height="22" fill="#ffffff" />
            <rect x="275" y="563" width="200" height="22" fill="#ffffff" />
            <rect x="538" y="563" width="120" height="22" fill="#ffffff" />

            {/* Fee Summary Labels & Values (covers old rows completely) */}
            <rect x="438" y="586" width="222" height="122" fill="#ffffff" />

            {/* Bottom Summary Labels & Values (covers both old & screenshot Y positions cleanly) */}
            <rect x="4" y="688" width="125" height="72" fill="#ffffff" />
            <rect x="175" y="688" width="480" height="72" fill="#ffffff" />

            {/* Footer Slogan (stops strictly above purple divider line y=791.5..794) */}
            <rect x="132" y="773" width="254" height="17.2" fill="#ffffff" />

            {/* Footer Copyright (strictly below purple divider line) */}
            <rect x="112" y="800" width="298" height="17" fill="#ffffff" />

            {/* Crisp QR White Slot */}
            {squareQrUrl && <rect x="517" y="768" width="108" height="108" fill="#ffffff" />}
          </g>

          {/* ===================================================================== */}
          {/* LAYER 2: 100% SCREENSHOT-MATCHED LAYOUT + UNIFIED ARIMO + SOFTNESS    */}
          {/* ===================================================================== */}
          <g
            filter={textFilterAttr}
            fontFamily={preset.fontFamily}
            fill={preset.inkColor}
            fontSize={preset.bodySize}
            fontWeight={preset.bodyWeight}
          >
            {/* Header White Texts */}
            <g fill="#ffffff" fontWeight={preset.bodyWeight} textAnchor="middle">
              <text x="340" y="13" fontSize="14.2">
                Commercial Bank of Ethiopia
              </text>
              <text x="340" y="45" fontSize="13.2">
                VAT Invoice/ Customer Receipt
              </text>
              <text x="340" y="69" fontSize="12.5">
                CBEBirr
              </text>
            </g>

            {/* Left Column: Company Address & Other Information */}
            <text x="6.5" y="95.5" fontSize="12.6" fontWeight={preset.headingWeight} fill="#080808">
              Company Address &amp; Other Information
            </text>
            <text x="6.5" y="119">Country: Ethiopia</text>
            <text x="6.5" y="134.8">City: Addis Ababa</text>
            <text x="6.5" y="151.4">Address: Ras Desta Damtew St, 01, Kirkos</text>
            <text x="6.5" y="168">Postal code: 255</text>
            <text x="6.5" y="184.6">SWIFT Code: CBETETAA</text>
            <text x="6.5" y="201.2">Email: info@cbe.com.et</text>
            <text x="6.5" y="217.8">Tel: 251-551-50-04</text>
            <text x="6.5" y="234.4">Fax: 251-551-45-22</text>
            <text x="6.5" y="251">TIN 0000006966</text>
            <text x="6.5" y="266.6">VAT Invoice No:</text>
            <text x="6.5" y="285.2">VAT Registration No:011140</text>
            <text x="6.5" y="301.8">VAT Registration Date: 01/01/2003</text>

            {/* Right Column: Customer Information */}
            <text x="352" y="95.5" fontSize="12.6" fontWeight={preset.headingWeight} fill="#080808">
              Customer Information
            </text>
            <text x="352" y="119">Customer Name:</text>
            <text x="477" y="119">{sample.user}</text>
            <text x="352" y="134.8">Region:</text>
            <text x="352" y="151.4">City:</text>
            <text x="352" y="168">Sub city:</text>
            <text x="352" y="184.6">Wereda/kebele:</text>
            <text x="352" y="201.2">VAT Registration No:</text>
            <text x="352" y="217.8">VAT Registration Date:</text>
            <text x="352" y="234.4">TIN (TAX ID):</text>
            <text x="352" y="251">Branch:</text>
            <text x="354" y="272.5">TIN (TAX ID):</text>

            {/* Section 1 Heading */}
            <text x="335.5" y="328" fontSize="12.5" fontWeight={preset.bodyWeight} fill="#141414" textAnchor="middle">
              Transaction Information
            </text>

            {/* Transaction Information Labels & Values */}
            <text x="6.5" y="367.5">Debit Account</text>
            <text x="443.5" y="367.5">{`${sample.acc} - ${sample.user}`}</text>

            <text x="6.5" y="385.5">Credit Account</text>
            {sample.creditNameLines.map((line, i) => (
              <text key={`credit-${i}`} x="443.5" y={385.5 + i * 12.8}>
                {line}
              </text>
            ))}

            <text x="6.5" y="413">Receiver Name</text>
            {sample.recvNameLines.map((line, i) => (
              <text key={`recv-${i}`} x="443.5" y={413 + i * 12.8}>
                {line}
              </text>
            ))}

            <text x="6.5" y="447.5">Order ID</text>
            <text x="443.5" y="447.5">{sample.orderId}</text>

            <text x="6.5" y="463.5">Transaction Status</text>
            <text x="443.5" y="463.5">{sample.status}</text>

            <text x="6.5" y="480">Reference</text>
            <text x="443.5" y="480">{sample.referenceVal}</text>

            {/* Section 2 Heading */}
            <text
              x="328.5"
              y="512.5"
              fill="#ffffff"
              fontSize="12.5"
              fontWeight={preset.bodyWeight}
              textAnchor="middle"
            >
              Transaction Details
            </text>

            {/* Table Headers */}
            <g fill="#ffffff" fontSize="12.2" fontWeight={preset.bodyWeight}>
              <text x="4" y="546">Receipt Number</text>
              <text x="294.5" y="546">Transaction Date</text>
              <text x="542.5" y="546">Amount</text>
            </g>

            {/* Table Data Row — Amount starts at PNG's exact X (559) and grows RIGHTWARD for big amounts */}
            <text x="19.5" y="578">{sample.ref}</text>
            <text x="302" y="578">{sample.date}</text>
            <text x="559" y="578" textAnchor="start">
              {sample.amt}
            </text>

            {/* Fee Breakdown (6 rows) — Values right-aligned at PNG X=594 */}
            <text x="443.5" y="598">Paid amount</text>
            <text x="594" y="598" textAnchor="end">
              {sample.amt}
            </text>

            <text x="443.5" y="614">Service Charge</text>
            <text x="594" y="614" textAnchor="end">
              {sample.serviceCharge}
            </text>

            <text x="443.5" y="630" fontSize="9.1">Disaster Response Contribution</text>
            <text x="594" y="630" textAnchor="end">
              0.00
            </text>

            <text x="443.5" y="646">VAT</text>
            <text x="594" y="646" textAnchor="end">
              {sample.vat}
            </text>

            <text x="443.5" y="662">Tip</text>
            <text x="594" y="662" textAnchor="end">
              {sample.tip}
            </text>

            <text x="443.5" y="678">Total Paid Amount</text>
            <text x="594" y="678" textAnchor="end">
              {sample.totalPaid}
            </text>

            {/* Bottom Summary Rows */}
            <text x="6.5" y="700">Total Amount in word</text>
            <text x="185.5" y="700" fontSize={sample.words.length > 52 ? 9.8 : preset.bodySize - 0.1}>
              {sample.words}
            </text>

            <text x="6.5" y="718.5">Payment Reason</text>
            <text x="185.5" y="718.5">{sample.reason}</text>

            <text x="6.5" y="735">Payment Channel</text>
            <text x="185.5" y="735">{sample.channel}</text>

            {/* Footer Texts */}
            <text x="261" y="787" fontSize="13.5" fontWeight={preset.bodyWeight} fill="#881288" textAnchor="middle">
              The Bank you can always rely on!
            </text>
            <text x="261" y="813" fontSize="10.8" fontWeight={preset.bodyWeight} textAnchor="middle">
              © 2026 Commercial Bank of Ethiopia. All rights reserved
            </text>
          </g>

          {/* Crisp 33x33 Version 4 live QR code (kept sharp, never blurred) */}
          {squareQrUrl && (
            <image href={squareQrUrl} x="519" y="770" width="104" height="104" />
          )}
        </svg>
      </PinchZoomContainer>
    </div>
  );
}
