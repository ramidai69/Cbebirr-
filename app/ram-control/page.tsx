'use client';

import React, { useEffect, useState } from 'react';
import { Headphones, Shield } from 'lucide-react';
import OwnerControlDashboard from '@/components/OwnerControlDashboard';
import RamControlLoginGate from '@/components/RamControlLoginGate';
import SupportAgentApp from '@/components/SupportAgentApp';

type UnifiedTab = 'control' | 'support';

function UnifiedRamControlShell({ lockSession }: { lockSession: () => void }) {
  const [activeTab, setActiveTab] = useState<UnifiedTab>(() => {
    if (typeof window === 'undefined') return 'control';
    try {
      const params = new URLSearchParams(window.location.search);
      if (params.get('tab') === 'support') return 'support';
    } catch {}
    return 'control';
  });

  useEffect(() => {
    const handleSwitchTab = (e: Event) => {
      const detail = (e as CustomEvent<string>).detail;
      if (detail === 'support' || detail === 'control') {
        setActiveTab(detail);
      }
    };
    const handlePendingCall = () => {
      setActiveTab('support');
    };
    window.addEventListener('ram-control-switch-tab', handleSwitchTab as EventListener);
    window.addEventListener('cbe-support-pending-action', handlePendingCall);
    return () => {
      window.removeEventListener('ram-control-switch-tab', handleSwitchTab as EventListener);
      window.removeEventListener('cbe-support-pending-action', handlePendingCall);
    };
  }, []);

  return (
    <div className="flex flex-col w-full h-full overflow-hidden bg-[#0e1621]">
      {/* Compact Unified Switcher: Control + 951 Support */}
      <div className="shrink-0 flex items-center gap-1.5 px-2.5 py-1.5 bg-[#121b26] border-b border-white/10 z-[120]">
        <button
          type="button"
          onClick={() => setActiveTab('control')}
          className={`flex-1 flex items-center justify-center gap-1.5 h-8 rounded-lg text-[12px] font-semibold transition-colors cursor-pointer ${
            activeTab === 'control'
              ? 'bg-sky-500/20 text-sky-300 border border-sky-400/40'
              : 'bg-white/5 text-slate-300 border border-transparent hover:bg-white/10'
          }`}
        >
          <Shield className="w-3.5 h-3.5" />
          <span>Control</span>
        </button>
        <button
          type="button"
          onClick={() => setActiveTab('support')}
          className={`flex-1 flex items-center justify-center gap-1.5 h-8 rounded-lg text-[12px] font-semibold transition-colors cursor-pointer ${
            activeTab === 'support'
              ? 'bg-emerald-500/20 text-emerald-300 border border-emerald-400/40'
              : 'bg-white/5 text-slate-300 border border-transparent hover:bg-white/10'
          }`}
        >
          <Headphones className="w-3.5 h-3.5" />
          <span>Support 951</span>
        </button>
      </div>

      {/* Both views stay mounted so 951 calls still ring & switch tabs seamlessly */}
      <div
        className={
          activeTab === 'control'
            ? 'relative flex-1 min-h-0 overflow-hidden'
            : 'hidden'
        }
      >
        <OwnerControlDashboard standalone onClose={() => {}} onLockSession={lockSession} />
      </div>

      <div
        className={
          activeTab === 'support'
            ? 'relative flex-1 min-h-0 overflow-hidden [&>div]:!h-full [&>div]:!min-h-0'
            : 'hidden'
        }
      >
        <SupportAgentApp />
      </div>
    </div>
  );
}

export default function RamControlPage() {
  return (
    <main className="relative w-full h-[100dvh] bg-[#030806] overflow-hidden">
      <RamControlLoginGate>
        {({ lockSession }) => <UnifiedRamControlShell lockSession={lockSession} />}
      </RamControlLoginGate>
    </main>
  );
}
