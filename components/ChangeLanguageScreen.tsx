'use client';

import React from 'react';
import { ArrowLeft, ChevronRight } from 'lucide-react';
import { CbeLang } from '@/lib/cbe-ui-i18n';

interface ChangeLanguageScreenProps {
  currentLang: CbeLang;
  onSelectLang: (lang: CbeLang) => void;
  onBack: () => void;
}

/**
 * Authentic CBEBirr Plus "Change Language" screen matching the real app UI:
 * - Purple header (#8d288e) with rounded outline back arrow & centered title
 * - Light grey body (#e1e1e3) with two crisp white rounded cards (English & Amharic)
 */
export default function ChangeLanguageScreen({
  currentLang,
  onSelectLang,
  onBack,
}: ChangeLanguageScreenProps) {
  const options: Array<{
    lang: CbeLang;
    title: string;
    subtitle: string;
  }> = [
    {
      lang: 'en',
      title: 'English',
      subtitle: 'Change the app language to english',
    },
    {
      lang: 'am',
      title: 'Amharic',
      subtitle: 'Change the app language to amharic',
    },
  ];

  return (
    <div className="w-full h-full bg-[#e1e1e3] flex flex-col overflow-hidden select-none">
      {/* Purple Top Bar */}
      <div className="shrink-0 w-full bg-[#8d288e] px-[3.2cqw] py-[2.8cqw] flex items-center justify-between">
        <button
          type="button"
          onClick={onBack}
          aria-label="Back"
          className="w-[10.8cqw] h-[6.8cqw] rounded-[2.2cqw] border border-white/40 bg-white/10 flex items-center justify-center text-white active:opacity-60 transition-opacity cursor-pointer"
        >
          <ArrowLeft style={{ width: '4.4cqw', height: '4.4cqw' }} strokeWidth={2.2} />
        </button>

        <h1
          style={{ fontSize: '3.05cqw', fontWeight: 500 }}
          className="text-white tracking-tight text-center leading-none"
        >
          {currentLang === 'am' ? 'ቋንቋ ቀይር' : 'Change Language'}
        </h1>

        {/* Symmetry spacer matching back button width */}
        <div className="w-[10.8cqw]" aria-hidden="true" />
      </div>

      {/* Language Option Cards */}
      <div className="flex-1 min-h-0 w-full px-[4.6cqw] pt-[4.6cqw] space-y-[3.2cqw] overflow-y-auto">
        {options.map((opt) => (
          <button
            key={opt.lang}
            type="button"
            onClick={() => onSelectLang(opt.lang)}
            className="w-full bg-white rounded-[3.2cqw] px-[4.2cqw] py-[3.8cqw] shadow-[0_1px_5px_rgba(0,0,0,0.06)] flex items-center justify-between gap-[3.5cqw] text-left active:scale-[0.99] transition-transform cursor-pointer border-0 outline-none"
          >
            {/* Purple Circle Translate Glyph Icon */}
            <div className="w-[8.6cqw] h-[8.6cqw] rounded-full bg-[#8d288e] flex items-center justify-center shrink-0">
              <svg
                viewBox="0 0 24 24"
                style={{ width: '4.8cqw', height: '4.8cqw' }}
                fill="none"
                stroke="#ffffff"
                strokeWidth="1.9"
                strokeLinecap="round"
                strokeLinejoin="round"
                aria-hidden="true"
              >
                <path d="M5 8l6 6" />
                <path d="M4 14l6-6 2-3" />
                <path d="M2 5h12" />
                <path d="M7 2h1" />
                <path d="M22 22l-5-10-5 10" />
                <path d="M14 18h6" />
              </svg>
            </div>

            {/* Label & Subtitle */}
            <div className="flex-1 min-w-0">
              <div
                style={{ fontSize: '2.95cqw', fontWeight: 700 }}
                className="text-[#18181b] leading-tight"
              >
                {opt.title}
              </div>
              <div
                style={{ fontSize: '2.35cqw', fontWeight: 400 }}
                className="text-[#52525b] mt-[0.6cqw] leading-snug"
              >
                {opt.subtitle}
              </div>
            </div>

            {/* Right Chevron */}
            <ChevronRight
              style={{ width: '4.0cqw', height: '4.0cqw' }}
              className="text-[#8d288e] shrink-0"
              strokeWidth={2}
            />
          </button>
        ))}
      </div>
    </div>
  );
}
