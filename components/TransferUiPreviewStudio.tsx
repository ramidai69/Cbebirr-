'use client';

import React, { useState } from 'react';
import { PngSlice, sliceHeightPct, sliceTopPct } from './PngSlice';
import ChangeLanguageScreen from './ChangeLanguageScreen';
import RecentTransferAccountsList, {
  RecentTransferRecipient,
} from './RecentTransferAccountsList';
import { CbeLang } from '@/lib/cbe-ui-i18n';

type PreviewTab = 'transfer' | 'change_language' | 'login_language';
type TransferPageKind = 'cbe' | 'phone' | 'bank' | 'wallet';

const INITIAL_SAMPLE_RECENT: Record<TransferPageKind, RecentTransferRecipient[]> = {
  cbe: [
    {
      id: 'rec-cbe-1',
      name: 'SAMUEL KEBEDE KAMA',
      accountNumber: '1000402251402',
    },
    {
      id: 'rec-cbe-2',
      name: 'ABDU SIRAJ SEID',
      accountNumber: '1000662711199',
    },
  ],
  phone: [
    {
      id: 'rec-phone-1',
      name: 'DAWIT MEKONNEN TADESSE',
      accountNumber: '0911223344',
    },
    {
      id: 'rec-phone-2',
      name: 'SARA TESFAYE ALEMU',
      accountNumber: '0912345678',
    },
  ],
  bank: [
    {
      id: 'rec-bank-1',
      name: 'BEKELE WORKU',
      accountNumber: '01320845123400',
    },
  ],
  wallet: [
    {
      id: 'rec-wallet-1',
      name: 'HASSEN AHMED',
      accountNumber: '0969096909',
    },
  ],
};

export default function TransferUiPreviewStudio() {
  const [activeTab, setActiveTab] = useState<PreviewTab>('transfer');
  const [transferKind, setTransferKind] = useState<TransferPageKind>('cbe');
  const [appLang, setAppLang] = useState<CbeLang>('en');

  // Login popover dropdown open/closed
  const [loginLangMenuOpen, setLoginLangMenuOpen] = useState<boolean>(true);

  // Reason input hidden by default on ALL transfer pages!
  const [showReason, setShowReason] = useState<boolean>(false);

  // Per-page interactive inputs
  const [cbeAcc, setCbeAcc] = useState<string>('');
  const [cbeName, setCbeName] = useState<string>('');
  const [cbeAmt, setCbeAmt] = useState<string>('');
  const [cbeReason, setCbeReason] = useState<string>('');

  const [phoneNum, setPhoneNum] = useState<string>('');
  const [phoneName, setPhoneName] = useState<string>('');
  const [phoneAmt, setPhoneAmt] = useState<string>('');
  const [phoneReason, setPhoneReason] = useState<string>('');

  const [bankAcc, setBankAcc] = useState<string>('');
  const [bankName, setBankName] = useState<string>('');
  const [bankAmt, setBankAmt] = useState<string>('');
  const [bankReason, setBankReason] = useState<string>('');

  const [walletAcc, setWalletAcc] = useState<string>('');
  const [walletName, setWalletName] = useState<string>('');
  const [walletAmt, setWalletAmt] = useState<string>('');
  const [walletReason, setWalletReason] = useState<string>('');

  const [recentByKind, setRecentByKind] = useState(INITIAL_SAMPLE_RECENT);

  const handleSelectRecent = (item: RecentTransferRecipient) => {
    if (transferKind === 'cbe') {
      setCbeAcc(item.accountNumber);
      setCbeName(
        item.name
          .toLowerCase()
          .replace(/\b\w/g, (c) => c.toUpperCase())
      );
    } else if (transferKind === 'phone') {
      setPhoneNum(item.accountNumber);
      setPhoneName(
        item.name
          .toLowerCase()
          .replace(/\b\w/g, (c) => c.toUpperCase())
      );
    } else if (transferKind === 'bank') {
      setBankAcc(item.accountNumber);
      setBankName(
        item.name
          .toLowerCase()
          .replace(/\b\w/g, (c) => c.toUpperCase())
      );
    } else {
      setWalletAcc(item.accountNumber);
      setWalletName(
        item.name
          .toLowerCase()
          .replace(/\b\w/g, (c) => c.toUpperCase())
      );
    }
  };

  const handleDeleteRecent = (item: RecentTransferRecipient) => {
    setRecentByKind((prev) => ({
      ...prev,
      [transferKind]: prev[transferKind].filter((x) => x.id !== item.id),
    }));
  };

  const renderCbeTransferPreview = () => {
    const topSliceH = showReason ? 820 : 500;
    return (
      <div className="min-h-full w-full flex flex-col bg-[#eeeeee]">
        <PngSlice
          src="/screens/screen_cbe_send_money_clean.png"
          alt="CBE Send Money"
          naturalWidth={720}
          naturalHeight={1527}
          sliceY={0}
          sliceHeight={topSliceH}
        >
          {/* Header Back */}
          <button
            type="button"
            onClick={() => {
              setCbeAcc('');
              setCbeName('');
              setCbeAmt('');
              setCbeReason('');
              setShowReason(false);
            }}
            style={{
              position: 'absolute',
              top: sliceTopPct(1.2, 1527, 0, topSliceH),
              left: '2.5%',
              width: '18.0%',
              height: sliceHeightPct(5.2, 1527, topSliceH),
            }}
            aria-label="Reset form"
            className="cursor-pointer bg-transparent border-0 outline-none z-20"
          />

          {/* Top Header EN / አማ Language Button -> Opens Change Language Screen */}
          <button
            type="button"
            onClick={() => setActiveTab('change_language')}
            style={{
              position: 'absolute',
              top: sliceTopPct(1.2, 1527, 0, topSliceH),
              left: '91.5%',
              width: '7.5%',
              height: sliceHeightPct(5.2, 1527, topSliceH),
            }}
            aria-label="Change Language"
            className="cursor-pointer bg-[#8d288e] border-0 outline-none z-30 flex items-center justify-center rounded-lg"
          >
            <span
              style={{ fontSize: '2.35cqw', fontWeight: 600 }}
              className="text-white leading-none"
            >
              {appLang === 'am' ? 'አማ' : 'EN'}
            </span>
          </button>

          {/* Receivers Account Input */}
          <input
            type="text"
            inputMode="numeric"
            maxLength={13}
            value={cbeAcc}
            onChange={(e) => {
              setCbeAcc(e.target.value.replace(/[^0-9]/g, '').slice(0, 13));
              setCbeName('');
            }}
            placeholder="Receivers Account Number"
            style={{
              position: 'absolute',
              top: sliceTopPct(15.0, 1527, 0, topSliceH),
              left: '21.5%',
              width: '60.0%',
              height: sliceHeightPct(3.0, 1527, topSliceH),
              fontSize: '2.68cqw',
            }}
            className="z-20 text-[#262626] outline-none px-[0.8cqw] bg-transparent placeholder-[#90869a]"
          />

          {/* Receiver Name */}
          {cbeName && (
            <div
              style={{
                position: 'absolute',
                top: sliceTopPct(20.9, 1527, 0, topSliceH),
                left: '5.0%',
                width: '90.0%',
                height: sliceHeightPct(2.4, 1527, topSliceH),
                fontSize: '2.85cqw',
                fontWeight: 500,
              }}
              className="flex items-center justify-center text-center text-[#18181b] z-20 pointer-events-none"
            >
              {cbeName}
            </div>
          )}

          {/* Amount Input */}
          <input
            type="number"
            inputMode="decimal"
            value={cbeAmt}
            onChange={(e) => setCbeAmt(e.target.value)}
            placeholder="Amount"
            style={{
              position: 'absolute',
              top: sliceTopPct(27.1, 1527, 0, topSliceH),
              left: '21.5%',
              width: '60.0%',
              height: sliceHeightPct(3.5, 1527, topSliceH),
              fontSize: '2.68cqw',
            }}
            className="z-20 text-[#262626] outline-none px-[0.8cqw] bg-transparent placeholder-[#90869a]"
          />

          {/* Expanded Reason Input + Clickable Reason Label to Collapse */}
          {showReason && (
            <>
              <button
                type="button"
                onClick={() => setShowReason(false)}
                title="Click to hide Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(33.8, 1527, 0, topSliceH),
                  left: '7.5%',
                  width: '22.0%',
                  height: sliceHeightPct(2.6, 1527, topSliceH),
                }}
                aria-label="Hide Reason"
                className="cursor-pointer bg-transparent border-0 outline-none z-30"
              />
              <input
                type="text"
                value={cbeReason}
                onChange={(e) => setCbeReason(e.target.value)}
                placeholder="Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(37.3, 1527, 0, topSliceH),
                  left: '21.5%',
                  width: '70.0%',
                  height: sliceHeightPct(3.5, 1527, topSliceH),
                  fontSize: '2.68cqw',
                }}
                className="z-20 text-[#262626] outline-none px-[0.8cqw] bg-transparent placeholder-[#90869a]"
              />
            </>
          )}
        </PngSlice>

        {/* When Reason is hidden: exact "⊕ Add Reason +" strip + bottom PNG slice of original Send Money button */}
        {!showReason && (
          <>
            <div className="w-full bg-[#eeeeee] flex justify-center">
              <div
                style={{ width: '92.639%', marginLeft: '-0.14%' }}
                className="bg-[#f7f2fa] px-[1.4cqw] pt-[1.2cqw] pb-[2.2cqw]"
              >
                <button
                  type="button"
                  onClick={() => setShowReason(true)}
                  className="inline-flex items-center gap-[1.8cqw] text-[#8c288e] hover:opacity-80 active:scale-[0.98] transition-all cursor-pointer bg-transparent border-0 outline-none py-[0.6cqw]"
                >
                  <svg
                    viewBox="0 0 24 24"
                    style={{ width: '4.6cqw', height: '4.6cqw' }}
                    fill="none"
                    stroke="#8c288e"
                    strokeWidth="2"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="12" cy="12" r="9.5" />
                    <path d="M12 8v8" />
                    <path d="M8 12h8" />
                  </svg>
                  <span style={{ fontSize: '2.95cqw', fontWeight: 400 }}>
                    Add Reason +
                  </span>
                </button>
              </div>
            </div>

            <PngSlice
              src="/screens/screen_cbe_send_money_clean.png"
              alt="Send Money Button"
              naturalWidth={720}
              naturalHeight={1527}
              sliceY={665}
              sliceHeight={155}
            />
          </>
        )}

        {/* Recent Transfers Section (ONLY previously transferred accounts - zero saved accounts!) */}
        <RecentTransferAccountsList
          items={recentByKind.cbe}
          onSelect={handleSelectRecent}
          onDelete={handleDeleteRecent}
        />
      </div>
    );
  };

  const renderPhoneTransferPreview = () => {
    const topSliceH = showReason ? 800 : 492;
    return (
      <div className="min-h-full w-full flex flex-col bg-[#eeeeee]">
        <PngSlice
          src="/screens/screen_send_money_phone.png"
          alt="Send Money Phone"
          naturalWidth={720}
          naturalHeight={1527}
          sliceY={0}
          sliceHeight={topSliceH}
        >
          <button
            type="button"
            onClick={() => setActiveTab('change_language')}
            style={{
              position: 'absolute',
              top: sliceTopPct(1.2, 1527, 0, topSliceH),
              left: '91.0%',
              width: '8.0%',
              height: sliceHeightPct(5.2, 1527, topSliceH),
            }}
            aria-label="Change Language"
            className="cursor-pointer bg-[#8d288e] border-0 outline-none z-30 flex items-center justify-center rounded-lg"
          >
            <span
              style={{ fontSize: '2.35cqw', fontWeight: 600 }}
              className="text-white leading-none"
            >
              {appLang === 'am' ? 'አማ' : 'EN'}
            </span>
          </button>

          <input
            type="tel"
            maxLength={10}
            value={phoneNum}
            onChange={(e) => setPhoneNum(e.target.value.replace(/\D/g, '').slice(0, 10))}
            placeholder="Receivers Phone"
            style={{
              position: 'absolute',
              top: sliceTopPct(12.9, 1527, 0, topSliceH),
              left: '21.4%',
              width: '59.7%',
              height: sliceHeightPct(5.4, 1527, topSliceH),
              fontSize: '2.68cqw',
            }}
            className="z-20 bg-transparent text-[#262626] outline-none px-1 placeholder:text-[#7c7784]"
          />

          {phoneName && (
            <div
              style={{
                position: 'absolute',
                top: sliceTopPct(19.2, 1527, 0, topSliceH),
                left: '5.0%',
                width: '90.0%',
                height: sliceHeightPct(2.4, 1527, topSliceH),
                fontSize: '2.85cqw',
                fontWeight: 500,
              }}
              className="flex items-center justify-center text-center text-[#18181b] z-20 pointer-events-none"
            >
              {phoneName}
            </div>
          )}

          <input
            type="text"
            inputMode="decimal"
            value={phoneAmt}
            onChange={(e) => setPhoneAmt(e.target.value.replace(/[^0-9.]/g, ''))}
            placeholder="Amount"
            style={{
              position: 'absolute',
              top: sliceTopPct(25.1, 1527, 0, topSliceH),
              left: '21.0%',
              width: '60.5%',
              height: sliceHeightPct(5.4, 1527, topSliceH),
              fontSize: '2.68cqw',
            }}
            className="z-20 bg-transparent text-[#262626] outline-none px-1 placeholder:text-[#7c7784]"
          />

          {showReason && (
            <>
              <button
                type="button"
                onClick={() => setShowReason(false)}
                title="Click to hide Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(32.8, 1527, 0, topSliceH),
                  left: '7.5%',
                  width: '22.0%',
                  height: sliceHeightPct(2.6, 1527, topSliceH),
                }}
                aria-label="Hide Reason"
                className="cursor-pointer bg-transparent border-0 outline-none z-30"
              />
              <input
                type="text"
                value={phoneReason}
                onChange={(e) => setPhoneReason(e.target.value)}
                placeholder="Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(35.2, 1527, 0, topSliceH),
                  left: '21.0%',
                  width: '69.5%',
                  height: sliceHeightPct(5.4, 1527, topSliceH),
                  fontSize: '2.68cqw',
                }}
                className="z-20 bg-transparent text-[#262626] outline-none px-1 placeholder:text-[#7c7784]"
              />
            </>
          )}
        </PngSlice>

        {!showReason && (
          <>
            <div className="w-full bg-[#eeeeee] flex justify-center">
              <div
                style={{ width: '92.639%', marginLeft: '-0.14%' }}
                className="bg-[#f7f2fa] px-[1.4cqw] pt-[1.2cqw] pb-[2.2cqw]"
              >
                <button
                  type="button"
                  onClick={() => setShowReason(true)}
                  className="inline-flex items-center gap-[1.8cqw] text-[#8c288e] hover:opacity-80 active:scale-[0.98] transition-all cursor-pointer bg-transparent border-0 outline-none py-[0.6cqw]"
                >
                  <svg
                    viewBox="0 0 24 24"
                    style={{ width: '4.6cqw', height: '4.6cqw' }}
                    fill="none"
                    stroke="#8c288e"
                    strokeWidth="2"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="12" cy="12" r="9.5" />
                    <path d="M12 8v8" />
                    <path d="M8 12h8" />
                  </svg>
                  <span style={{ fontSize: '2.95cqw', fontWeight: 400 }}>
                    Add Reason +
                  </span>
                </button>
              </div>
            </div>

            <PngSlice
              src="/screens/screen_send_money_phone.png"
              alt="Send Money Button"
              naturalWidth={720}
              naturalHeight={1527}
              sliceY={650}
              sliceHeight={150}
            />
          </>
        )}

        <RecentTransferAccountsList
          items={recentByKind.phone}
          onSelect={handleSelectRecent}
          onDelete={handleDeleteRecent}
        />
      </div>
    );
  };

  const renderBankTransferPreview = () => {
    const topSliceH = showReason ? 905 : 632;
    return (
      <div className="min-h-full w-full flex flex-col bg-[#eeeeee]">
        <PngSlice
          src="/assets/banks/screen_bank_transfer_base.png"
          alt="Bank Transfer"
          naturalWidth={720}
          naturalHeight={1527}
          sliceY={0}
          sliceHeight={topSliceH}
        >
          <button
            type="button"
            onClick={() => setActiveTab('change_language')}
            style={{
              position: 'absolute',
              top: sliceTopPct(0.8, 1527, 0, topSliceH),
              left: '91.0%',
              width: '8.0%',
              height: sliceHeightPct(5.2, 1527, topSliceH),
            }}
            aria-label="Change Language"
            className="cursor-pointer bg-[#8d288e] border-0 outline-none z-30 flex items-center justify-center rounded-lg"
          >
            <span
              style={{ fontSize: '2.35cqw', fontWeight: 600 }}
              className="text-white leading-none"
            >
              {appLang === 'am' ? 'አማ' : 'EN'}
            </span>
          </button>

          <input
            type="text"
            inputMode="numeric"
            value={bankAcc}
            onChange={(e) => setBankAcc(e.target.value)}
            placeholder="Bank Account"
            style={{
              position: 'absolute',
              top: sliceTopPct(23.0, 1527, 0, topSliceH),
              left: '21.5%',
              width: '69.0%',
              height: sliceHeightPct(5.8, 1527, topSliceH),
              fontSize: '2.55cqw',
            }}
            className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-1"
          />

          {bankName && (
            <div
              style={{
                position: 'absolute',
                top: sliceTopPct(29.6, 1527, 0, topSliceH),
                left: '5.0%',
                width: '90.0%',
                height: sliceHeightPct(2.4, 1527, topSliceH),
                fontSize: '2.85cqw',
                fontWeight: 500,
              }}
              className="flex items-center justify-center text-center text-[#18181b] z-20 pointer-events-none"
            >
              {bankName}
            </div>
          )}

          <input
            type="text"
            inputMode="decimal"
            value={bankAmt}
            onChange={(e) => setBankAmt(e.target.value)}
            placeholder="Amount"
            style={{
              position: 'absolute',
              top: sliceTopPct(34.0, 1527, 0, topSliceH),
              left: '21.5%',
              width: '60.0%',
              height: sliceHeightPct(5.8, 1527, topSliceH),
              fontSize: '2.55cqw',
            }}
            className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-1"
          />

          {showReason && (
            <>
              <button
                type="button"
                onClick={() => setShowReason(false)}
                title="Click to hide Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(41.8, 1527, 0, topSliceH),
                  left: '7.5%',
                  width: '22.0%',
                  height: sliceHeightPct(2.6, 1527, topSliceH),
                }}
                aria-label="Hide Reason"
                className="cursor-pointer bg-transparent border-0 outline-none z-30"
              />
              <input
                type="text"
                value={bankReason}
                onChange={(e) => setBankReason(e.target.value)}
                placeholder="Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(44.8, 1527, 0, topSliceH),
                  left: '21.5%',
                  width: '69.0%',
                  height: sliceHeightPct(5.8, 1527, topSliceH),
                  fontSize: '2.55cqw',
                }}
                className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-1"
              />
            </>
          )}
        </PngSlice>

        {!showReason && (
          <>
            <div className="w-full bg-[#eeeeee] flex justify-center">
              <div
                style={{ width: '94.861%' }}
                className="bg-white px-[2.4cqw] pt-[1.0cqw] pb-[2.2cqw]"
              >
                <button
                  type="button"
                  onClick={() => setShowReason(true)}
                  className="inline-flex items-center gap-[1.8cqw] text-[#8c288e] hover:opacity-80 active:scale-[0.98] transition-all cursor-pointer bg-transparent border-0 outline-none py-[0.6cqw]"
                >
                  <svg
                    viewBox="0 0 24 24"
                    style={{ width: '4.6cqw', height: '4.6cqw' }}
                    fill="none"
                    stroke="#8c288e"
                    strokeWidth="2"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="12" cy="12" r="9.5" />
                    <path d="M12 8v8" />
                    <path d="M8 12h8" />
                  </svg>
                  <span style={{ fontSize: '2.95cqw', fontWeight: 400 }}>
                    Add Reason +
                  </span>
                </button>
              </div>
            </div>

            <PngSlice
              src="/assets/banks/screen_bank_transfer_base.png"
              alt="Bank Transfer Button"
              naturalWidth={720}
              naturalHeight={1527}
              sliceY={772}
              sliceHeight={130}
            />
          </>
        )}

        <RecentTransferAccountsList
          items={recentByKind.bank}
          onSelect={handleSelectRecent}
          onDelete={handleDeleteRecent}
        />
      </div>
    );
  };

  const renderWalletTransferPreview = () => {
    const topSliceH = showReason ? 740 : 510;
    return (
      <div className="min-h-full w-full flex flex-col bg-[#eeeeee]">
        <PngSlice
          src="/assets/wallets/screen_wallet_transfer_base_clean.png"
          alt="Wallet Transfer"
          naturalWidth={604}
          naturalHeight={1280}
          sliceY={0}
          sliceHeight={topSliceH}
        >
          <button
            type="button"
            onClick={() => setActiveTab('change_language')}
            style={{
              position: 'absolute',
              top: sliceTopPct(0.8, 1280, 0, topSliceH),
              left: '91.0%',
              width: '8.0%',
              height: sliceHeightPct(5.2, 1280, topSliceH),
            }}
            aria-label="Change Language"
            className="cursor-pointer bg-[#8d288e] border-0 outline-none z-30 flex items-center justify-center rounded-lg"
          >
            <span
              style={{ fontSize: '2.35cqw', fontWeight: 600 }}
              className="text-white leading-none"
            >
              {appLang === 'am' ? 'አማ' : 'EN'}
            </span>
          </button>

          <input
            type="text"
            inputMode="numeric"
            value={walletAcc}
            onChange={(e) => setWalletAcc(e.target.value)}
            placeholder="Wallet Account"
            style={{
              position: 'absolute',
              top: sliceTopPct(22.66, 1280, 0, topSliceH),
              left: '23.51%',
              width: '65.56%',
              height: sliceHeightPct(5.0, 1280, topSliceH),
              fontSize: '2.55cqw',
            }}
            className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-0"
          />

          {walletName && (
            <div
              style={{
                position: 'absolute',
                top: sliceTopPct(28.8, 1280, 0, topSliceH),
                left: '5.0%',
                width: '90.0%',
                height: sliceHeightPct(2.8, 1280, topSliceH),
                fontSize: '2.85cqw',
                fontWeight: 500,
              }}
              className="flex items-center justify-center text-center text-[#18181b] z-20 pointer-events-none"
            >
              {walletName}
            </div>
          )}

          <input
            type="text"
            inputMode="decimal"
            value={walletAmt}
            onChange={(e) => setWalletAmt(e.target.value)}
            placeholder="Amount"
            style={{
              position: 'absolute',
              top: sliceTopPct(33.59, 1280, 0, topSliceH),
              left: '23.51%',
              width: '57.12%',
              height: sliceHeightPct(5.0, 1280, topSliceH),
              fontSize: '2.55cqw',
            }}
            className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-0"
          />

          {showReason && (
            <>
              <button
                type="button"
                onClick={() => setShowReason(false)}
                title="Click to hide Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(40.2, 1280, 0, topSliceH),
                  left: '7.5%',
                  width: '22.0%',
                  height: sliceHeightPct(2.6, 1280, topSliceH),
                }}
                aria-label="Hide Reason"
                className="cursor-pointer bg-transparent border-0 outline-none z-30"
              />
              <input
                type="text"
                value={walletReason}
                onChange={(e) => setWalletReason(e.target.value)}
                placeholder="Reason"
                style={{
                  position: 'absolute',
                  top: sliceTopPct(42.97, 1280, 0, topSliceH),
                  left: '23.51%',
                  width: '65.56%',
                  height: sliceHeightPct(5.0, 1280, topSliceH),
                  fontSize: '2.55cqw',
                }}
                className="z-20 bg-transparent border-none outline-none text-[#1c1b1f] placeholder:text-[#8c8291] px-0"
              />
            </>
          )}
        </PngSlice>

        {!showReason && (
          <>
            <div className="w-full bg-[#eeeeee] flex justify-center">
              <div
                style={{ width: '94.7%' }}
                className="bg-[#f7f2fa] px-[2.4cqw] pt-[1.0cqw] pb-[2.2cqw]"
              >
                <button
                  type="button"
                  onClick={() => setShowReason(true)}
                  className="inline-flex items-center gap-[1.8cqw] text-[#8c288e] hover:opacity-80 active:scale-[0.98] transition-all cursor-pointer bg-transparent border-0 outline-none py-[0.6cqw]"
                >
                  <svg
                    viewBox="0 0 24 24"
                    style={{ width: '4.6cqw', height: '4.6cqw' }}
                    fill="none"
                    stroke="#8c288e"
                    strokeWidth="2"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="12" cy="12" r="9.5" />
                    <path d="M12 8v8" />
                    <path d="M8 12h8" />
                  </svg>
                  <span style={{ fontSize: '2.95cqw', fontWeight: 400 }}>
                    Add Reason +
                  </span>
                </button>
              </div>
            </div>

            <PngSlice
              src="/assets/wallets/screen_wallet_transfer_base_clean.png"
              alt="Wallet Transfer Button"
              naturalWidth={604}
              naturalHeight={1280}
              sliceY={628}
              sliceHeight={112}
            />
          </>
        )}

        <RecentTransferAccountsList
          items={recentByKind.wallet}
          onSelect={handleSelectRecent}
          onDelete={handleDeleteRecent}
        />
      </div>
    );
  };

  return (
    <div className="min-h-screen w-full bg-[#111115] text-white flex flex-col items-center justify-center p-3 sm:p-5 select-none">
      {/* Studio Controls Outside Phone Frame */}
      <div className="w-full max-w-[420px] space-y-2 mb-3">
        <div className="grid grid-cols-3 gap-1.5 bg-[#1e1e26] border border-white/10 rounded-xl p-1.5">
          <button
            type="button"
            onClick={() => setActiveTab('transfer')}
            className={`py-2 px-2 rounded-lg text-[11px] font-semibold transition-colors cursor-pointer ${
              activeTab === 'transfer'
                ? 'bg-[#8d288e] text-white shadow-sm'
                : 'text-gray-300 hover:text-white'
            }`}
          >
            Transfer + Recent
          </button>
          <button
            type="button"
            onClick={() => setActiveTab('change_language')}
            className={`py-2 px-2 rounded-lg text-[11px] font-semibold transition-colors cursor-pointer ${
              activeTab === 'change_language'
                ? 'bg-[#8d288e] text-white shadow-sm'
                : 'text-gray-300 hover:text-white'
            }`}
          >
            Change Language
          </button>
          <button
            type="button"
            onClick={() => {
              setActiveTab('login_language');
              setLoginLangMenuOpen(true);
            }}
            className={`py-2 px-2 rounded-lg text-[11px] font-semibold transition-colors cursor-pointer ${
              activeTab === 'login_language'
                ? 'bg-[#8d288e] text-white shadow-sm'
                : 'text-gray-300 hover:text-white'
            }`}
          >
            Login Lang Menu
          </button>
        </div>

        {activeTab === 'transfer' && (
          <div className="flex items-center justify-between gap-1.5 bg-[#1e1e26] border border-white/10 rounded-xl p-1.5">
            {(
              [
                { id: 'cbe', label: 'CBE Send' },
                { id: 'phone', label: 'Send Phone' },
                { id: 'bank', label: 'Other Bank' },
                { id: 'wallet', label: 'Other Wallet' },
              ] as const
            ).map((opt) => (
              <button
                key={opt.id}
                type="button"
                onClick={() => {
                  setTransferKind(opt.id);
                  setShowReason(false);
                }}
                className={`flex-1 py-1.5 px-1.5 rounded-lg text-[10px] font-semibold transition-colors cursor-pointer ${
                  transferKind === opt.id
                    ? 'bg-white/15 text-white'
                    : 'text-gray-400 hover:text-white'
                }`}
              >
                {opt.label}
              </button>
            ))}
          </div>
        )}
      </div>

      {/* Phone Container (Exact 720:1527 CBEBirr Ratio) */}
      <div
        className="relative w-full max-w-[420px] rounded-2xl overflow-hidden shadow-2xl border border-white/10 bg-[#eeeeee]"
        style={{ aspectRatio: '720 / 1527', containerType: 'inline-size' }}
      >
        {activeTab === 'transfer' && (
          <div
            className="w-full h-full overflow-y-auto overflow-x-hidden"
            style={{ scrollbarWidth: 'none', msOverflowStyle: 'none' }}
          >
            {transferKind === 'cbe' && renderCbeTransferPreview()}
            {transferKind === 'phone' && renderPhoneTransferPreview()}
            {transferKind === 'bank' && renderBankTransferPreview()}
            {transferKind === 'wallet' && renderWalletTransferPreview()}
          </div>
        )}

        {activeTab === 'change_language' && (
          <ChangeLanguageScreen
            currentLang={appLang}
            onSelectLang={(lang) => {
              setAppLang(lang);
              setActiveTab('transfer');
            }}
            onBack={() => setActiveTab('transfer')}
          />
        )}

        {activeTab === 'login_language' && (
          <div
            className="w-full h-full overflow-y-auto overflow-x-hidden bg-[#e7e7e8] relative"
            onClick={() => {
              if (loginLangMenuOpen) setLoginLangMenuOpen(false);
            }}
          >
            <div className="w-full min-h-full flex flex-col justify-between">
              <PngSlice
                src="/screens/screen_2_phone_clean.png"
                alt="CBEBirr Phone Login Language Preview"
                naturalWidth={720}
                naturalHeight={1527}
                sliceY={0}
                sliceHeight={1065}
              >
                {/* Top-Left "English v" / "Amharic ^" interactive trigger matching screen_2_phone_clean.png */}
                <button
                  type="button"
                  onClick={(e) => {
                    e.stopPropagation();
                    setLoginLangMenuOpen((prev) => !prev);
                  }}
                  style={{
                    position: 'absolute',
                    top: sliceTopPct(5.1, 1527, 0, 1065),
                    left: '4.5%',
                    width: '28.5%',
                    height: sliceHeightPct(3.6, 1527, 1065),
                  }}
                  className="cursor-pointer bg-[#ebeaed] border-0 outline-none flex items-center gap-[5cqw] px-[1.2cqw] z-30 rounded-lg"
                >
                  <span
                    style={{ fontSize: '2.95cqw', fontWeight: 500 }}
                    className="text-[#8b278e] leading-none"
                  >
                    {appLang === 'am' ? 'Amharic' : 'English'}
                  </span>
                  <svg
                    viewBox="0 0 24 24"
                    style={{ width: '3.2cqw', height: '3.2cqw' }}
                    fill="none"
                    stroke="#8b278e"
                    strokeWidth="2.6"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    className={`transition-transform duration-150 ${
                      loginLangMenuOpen ? 'rotate-180' : ''
                    }`}
                    aria-hidden="true"
                  >
                    <path d="M6 9l6 6 6-6" />
                  </svg>
                </button>

                {/* Speech-Bubble Dropdown Popover (Matches IMG_20261203_145000_590_46a453f9.jpg 1:1) */}
                {loginLangMenuOpen && (
                  <div
                    onClick={(e) => e.stopPropagation()}
                    style={{
                      position: 'absolute',
                      top: sliceTopPct(13.8, 1527, 0, 1065),
                      left: '2.4%',
                      width: '48.8%',
                    }}
                    className="z-40"
                  >
                    {/* Upward Speech Bubble Pointer Triangle */}
                    <div
                      style={{
                        marginLeft: '16.5%',
                        width: 0,
                        height: 0,
                        borderLeft: '2.2cqw solid transparent',
                        borderRight: '2.2cqw solid transparent',
                        borderBottom: '3.2cqw solid #ffffff',
                      }}
                    />
                    <div className="w-full bg-white rounded-[2.4cqw] shadow-[0_6px_24px_rgba(0,0,0,0.12)] py-[1.8cqw] overflow-hidden">
                      <button
                        type="button"
                        onClick={() => {
                          setAppLang('en');
                          setLoginLangMenuOpen(false);
                        }}
                        style={{ fontSize: '2.95cqw', fontWeight: 400 }}
                        className={`w-full text-left px-[5.0cqw] py-[2.8cqw] transition-colors cursor-pointer bg-transparent border-0 outline-none hover:bg-[#f7f2fa] ${
                          appLang === 'en' ? 'text-[#8b278e] font-medium' : 'text-[#262626]'
                        }`}
                      >
                        English
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setAppLang('am');
                          setLoginLangMenuOpen(false);
                        }}
                        style={{ fontSize: '2.95cqw', fontWeight: 400 }}
                        className={`w-full text-left px-[5.0cqw] py-[2.8cqw] transition-colors cursor-pointer bg-transparent border-0 outline-none hover:bg-[#f7f2fa] ${
                          appLang === 'am' ? 'text-[#8b278e] font-medium' : 'text-[#262626]'
                        }`}
                      >
                        Amharic
                      </button>
                    </div>
                  </div>
                )}
              </PngSlice>

              <div
                className="flex-1 min-h-0 w-full"
                style={{ background: 'linear-gradient(180deg, #e9e9ea 0%, #e7e7e8 100%)' }}
              />
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
