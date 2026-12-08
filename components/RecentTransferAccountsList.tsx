'use client';

import React from 'react';
import { ChevronRight } from 'lucide-react';

export interface RecentTransferRecipient {
  id: string;
  name: string;
  accountNumber: string;
  subtitle?: string;
  logoSrc?: string;
}

interface RecentTransferAccountsListProps {
  items: RecentTransferRecipient[];
  onSelect: (item: RecentTransferRecipient) => void;
  onDelete: (item: RecentTransferRecipient) => void;
  title?: string;
  maxItems?: number;
  showEmptyState?: boolean;
  topPaddingClass?: string;
}

function EmptyRecentRecordsCard() {
  return (
    <div className="flex-1 min-h-[42cqw] w-full flex flex-col items-center justify-center px-[6cqw] pb-[4cqw] select-none pointer-events-none">
      {/* Exact purple stacked-wallet + person badge icon matching reference PNG */}
      <div className="relative flex flex-col items-center">
        <svg
          viewBox="0 0 110 96"
          style={{ width: '22cqw', height: '19.2cqw' }}
          className="block"
          aria-hidden="true"
        >
          <rect x="30" y="6" width="52" height="6.5" rx="3.25" fill="#8b278e" />
          <rect x="23" y="16" width="66" height="7.5" rx="3.75" fill="#8b278e" />
          <rect x="16" y="27" width="80" height="58" rx="11" fill="#8b278e" />
          <circle cx="20" cy="73" r="17.5" fill="#eeeeee" />
          <circle cx="20" cy="73" r="14.2" fill="#8b278e" />
          <circle cx="20" cy="68.8" r="4.2" fill="#ffffff" />
          <path
            d="M11.8 80.5 C11.8 75.8 15.4 74.2 20 74.2 C24.6 74.2 28.2 75.8 28.2 80.5 Z"
            fill="#ffffff"
          />
        </svg>

        <div className="-mt-[1.4cqw] bg-white rounded-[2.6cqw] px-[5.4cqw] py-[2.8cqw] shadow-[0_2px_10px_rgba(0,0,0,0.08)]">
          <span
            style={{ fontSize: '2.95cqw', fontWeight: 400 }}
            className="text-[#1c1b1f] whitespace-nowrap leading-none block"
          >
            Empty recent records
          </span>
        </div>
      </div>
    </div>
  );
}

/**
 * Authentic "Recent" previous-transfer accounts list displayed below the transfer card:
 * - Strictly populated from real completed transfers (never saved accounts)
 * - Supports per-bank/wallet logos, max item cap, lower-centered spacing, and empty PNG state.
 */
export default function RecentTransferAccountsList({
  items,
  onSelect,
  onDelete,
  title = 'Recent',
  maxItems,
  showEmptyState = false,
  topPaddingClass = 'pt-[3.6cqw]',
}: RecentTransferAccountsListProps) {
  const safeItems = Array.isArray(items) ? items : [];
  const visibleItems =
    typeof maxItems === 'number' && maxItems >= 0
      ? safeItems.slice(0, maxItems)
      : safeItems;

  if (visibleItems.length === 0) {
    return showEmptyState ? <EmptyRecentRecordsCard /> : null;
  }

  return (
    <div className={`w-full px-[4.6cqw] ${topPaddingClass} pb-[5.5cqw] select-none`}>
      <div
        style={{ fontSize: '2.75cqw', fontWeight: 500 }}
        className="text-[#18181b] mb-[2.4cqw] pl-[1cqw] leading-none"
      >
        {title}
      </div>

      <div className="space-y-[2.2cqw]">
        {visibleItems.map((item) => (
          <div
            key={item.id}
            role="button"
            tabIndex={0}
            onClick={() => onSelect(item)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                onSelect(item);
              }
            }}
            className="w-full bg-white rounded-[2.6cqw] px-[3.6cqw] py-[3.1cqw] shadow-[0_1px_5px_rgba(0,0,0,0.07)] flex items-center gap-[3.4cqw] active:bg-[#faf8fb] transition-colors cursor-pointer"
          >
            {/* Bank / Wallet Specific Logo */}
            <div
              style={{ width: '5.8cqw', height: '5.8cqw' }}
              className="rounded-full overflow-hidden shrink-0 flex items-center justify-center bg-white pointer-events-none select-none"
            >
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img
                src={item.logoSrc || '/assets/cbe_recent_coin_icon.png'}
                alt=""
                className="w-full h-full object-contain pointer-events-none select-none"
                draggable={false}
              />
            </div>

            {/* Recipient Name & Account Number */}
            <div className="flex-1 min-w-0 text-left">
              <div
                style={{ fontSize: '2.45cqw', fontWeight: 700 }}
                className="text-[#18181b] uppercase tracking-wide truncate leading-tight"
              >
                {item.name}
              </div>
              <div
                style={{ fontSize: '2.4cqw', fontWeight: 400 }}
                className="text-[#27272a] mt-[0.55cqw] truncate leading-tight"
              >
                {item.accountNumber}
              </div>
            </div>

            {/* Right Actions: Delete Sweep Icon + Chevron */}
            <div className="flex items-center gap-[3.2cqw] shrink-0">
              <button
                type="button"
                onClick={(e) => {
                  e.preventDefault();
                  e.stopPropagation();
                  onDelete(item);
                }}
                aria-label={`Remove ${item.name} from recent`}
                className="p-[1cqw] text-[#7c7c85] hover:text-[#dc2626] active:scale-90 transition-all cursor-pointer bg-transparent border-0 outline-none flex items-center justify-center"
              >
                {/* Trash-with-lines icon matching CBEBirr screenshot */}
                <svg
                  viewBox="0 0 24 24"
                  style={{ width: '4.0cqw', height: '4.0cqw' }}
                  fill="currentColor"
                  aria-hidden="true"
                >
                  <path d="M9 3h6l1 1h3v2H5V4h3l1-1zm-3 5h9v11a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V8z" />
                  <rect x="17" y="9" width="5" height="2" rx="0.6" />
                  <rect x="17" y="13" width="4" height="2" rx="0.6" />
                  <rect x="17" y="17" width="3" height="2" rx="0.6" />
                </svg>
              </button>

              <ChevronRight
                style={{ width: '3.6cqw', height: '3.6cqw' }}
                className="text-[#71717a] pointer-events-none"
                strokeWidth={2}
              />
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}
