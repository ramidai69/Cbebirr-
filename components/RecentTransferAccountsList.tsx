'use client';

import React from 'react';
import { ChevronRight } from 'lucide-react';

export interface RecentTransferRecipient {
  id: string;
  name: string;
  accountNumber: string;
  subtitle?: string;
}

interface RecentTransferAccountsListProps {
  items: RecentTransferRecipient[];
  onSelect: (item: RecentTransferRecipient) => void;
  onDelete: (item: RecentTransferRecipient) => void;
  title?: string;
}

/**
 * Authentic "Recent" previous-transfer accounts list displayed cleanly below the transfer card:
 * - Strictly populated from real completed transfers (never saved accounts)
 * - Matches exact CBEBirr Recent row layout: round gold CBE icon, uppercase bold name,
 *   account number below, delete-with-lines icon & right chevron.
 */
export default function RecentTransferAccountsList({
  items,
  onSelect,
  onDelete,
  title = 'Recent',
}: RecentTransferAccountsListProps) {
  if (!items || items.length === 0) return null;

  return (
    <div className="w-full px-[4.6cqw] pt-[3.6cqw] pb-[5.5cqw] select-none">
      <div
        style={{ fontSize: '2.75cqw', fontWeight: 500 }}
        className="text-[#18181b] mb-[2.4cqw] pl-[1cqw] leading-none"
      >
        {title}
      </div>

      <div className="space-y-[2.2cqw]">
        {items.map((item) => (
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
            {/* Left Round CBE Emblem */}
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img
              src="/assets/cbe_recent_coin_icon.png"
              alt=""
              style={{ width: '5.5cqw', height: '5.5cqw' }}
              className="object-contain shrink-0 pointer-events-none select-none"
              draggable={false}
            />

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
