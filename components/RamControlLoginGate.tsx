'use client';

import React, { useCallback, useEffect, useState } from 'react';
import { motion } from 'motion/react';
import { Delete, ShieldCheck } from 'lucide-react';
import { RAM_CONTROL_PIN } from '@/lib/owner-types';
import {
  clearSupportNativeSession,
  getSupportNativeSavedToken,
  loginSupportAgent,
  requestSupportNativeBackgroundPermissions,
  saveSupportNativeSession,
} from '@/lib/support-client';

interface RamControlLoginGateProps {
  children: (controls: { lockSession: () => void; supportToken: string }) => React.ReactNode;
}

const SESSION_UNLOCK_KEY = 'ram_control_unlocked_v1';
const PIN_LENGTH = 6;

export default function RamControlLoginGate({ children }: RamControlLoginGateProps) {
  const [hydrated, setHydrated] = useState(false);
  const [unlocked, setUnlocked] = useState(false);
  const [supportToken, setSupportToken] = useState('');
  const [pin, setPin] = useState('');
  const [errorMsg, setErrorMsg] = useState('');
  const [shakeTick, setShakeTick] = useState(0);

  const ensureSupportSession = useCallback(async () => {
    const existing = getSupportNativeSavedToken();
    if (existing) {
      setSupportToken(existing);
    }
    try {
      const res = await loginSupportAgent(RAM_CONTROL_PIN);
      if (res.ok && res.token) {
        setSupportToken(res.token);
        saveSupportNativeSession(res.token);
        requestSupportNativeBackgroundPermissions();
      }
    } catch {
      // Offline — Support tab will retry automatically when online
    }
  }, []);

  useEffect(() => {
    queueMicrotask(() => {
      try {
        const saved = sessionStorage.getItem(SESSION_UNLOCK_KEY) === '1';
        setUnlocked(saved);
        if (saved) {
          const existing = getSupportNativeSavedToken();
          if (existing) setSupportToken(existing);
          void ensureSupportSession();
        }
      } catch {
        setUnlocked(false);
      } finally {
        setHydrated(true);
      }
    });
  }, [ensureSupportSession]);

  const lockSession = useCallback(() => {
    try {
      sessionStorage.removeItem(SESSION_UNLOCK_KEY);
    } catch {}
    clearSupportNativeSession();
    setSupportToken('');
    setPin('');
    setErrorMsg('');
    setUnlocked(false);
  }, []);

  const submitPin = useCallback(
    (candidate: string) => {
      if (candidate !== RAM_CONTROL_PIN) {
        setErrorMsg('የተሳሳተ PIN ነው');
        setShakeTick((n) => n + 1);
        window.setTimeout(() => {
          setPin('');
        }, 260);
        return;
      }
      try {
        sessionStorage.setItem(SESSION_UNLOCK_KEY, '1');
      } catch {}
      setErrorMsg('');
      setPin('');
      setUnlocked(true);
      void ensureSupportSession();
    },
    [ensureSupportSession]
  );

  const appendDigit = useCallback(
    (digit: string) => {
      if (pin.length >= PIN_LENGTH) return;
      const next = pin + digit;
      setPin(next);
      if (errorMsg) setErrorMsg('');
      if (next.length === PIN_LENGTH) {
        submitPin(next);
      }
    },
    [errorMsg, pin, submitPin]
  );

  const handleBackspace = useCallback(() => {
    setPin((prev) => prev.slice(0, -1));
    if (errorMsg) setErrorMsg('');
  }, [errorMsg]);

  const handleClear = useCallback(() => {
    setPin('');
    if (errorMsg) setErrorMsg('');
  }, [errorMsg]);

  useEffect(() => {
    if (!hydrated || unlocked) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key >= '0' && e.key <= '9') {
        appendDigit(e.key);
      } else if (e.key === 'Backspace') {
        handleBackspace();
      } else if (e.key === 'Escape') {
        handleClear();
      } else if (e.key === 'Enter' && pin.length > 0) {
        submitPin(pin);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [appendDigit, handleBackspace, handleClear, hydrated, pin, submitPin, unlocked]);

  if (!hydrated) {
    return (
      <div className="relative w-full h-[100dvh] bg-[#030806] flex items-center justify-center overflow-hidden" />
    );
  }

  if (unlocked) {
    return <>{children({ lockSession, supportToken })}</>;
  }

  return (
    <div
      className="relative w-full h-[100dvh] bg-[#030806] text-emerald-100 flex items-center justify-center p-4 overflow-hidden select-none"
      style={{
        backgroundImage:
          'radial-gradient(circle at 50% 30%, rgba(16, 185, 129, 0.16) 0%, rgba(3, 8, 6, 0.96) 60%, #020504 100%)',
      }}
    >
      <motion.div
        key={shakeTick}
        initial={{ opacity: 0, y: 10, scale: 0.98 }}
        animate={
          shakeTick > 0
            ? { opacity: 1, y: 0, scale: 1, x: [0, -8, 8, -5, 5, 0] }
            : { opacity: 1, y: 0, scale: 1, x: 0 }
        }
        transition={{ duration: shakeTick > 0 ? 0.34 : 0.24 }}
        className="relative z-10 w-full max-w-[336px] rounded-3xl bg-[#07110d]/95 border border-emerald-500/30 shadow-[0_0_48px_rgba(16,185,129,0.14)] p-6 space-y-6 backdrop-blur-md"
      >
        <div className="flex flex-col items-center text-center gap-2.5">
          <div className="w-12 h-12 rounded-2xl bg-emerald-500/15 border border-emerald-400/35 flex items-center justify-center text-emerald-300">
            <ShieldCheck className="w-6 h-6" />
          </div>
          <div>
            <h1 className="text-lg font-bold text-white tracking-tight">Ram Control</h1>
            <p className="text-xs text-emerald-300/75 mt-0.5">6-Digit PIN ያስገቡ</p>
          </div>
        </div>

        <div className="flex items-center justify-center gap-2.5 py-1">
          {Array.from({ length: PIN_LENGTH }).map((_, idx) => {
            const filled = idx < pin.length;
            return (
              <div
                key={idx}
                className={`w-10 h-11 rounded-xl border flex items-center justify-center transition-all ${
                  errorMsg
                    ? 'border-rose-400 bg-rose-500/15'
                    : filled
                      ? 'border-emerald-400 bg-emerald-500/20'
                      : 'border-white/15 bg-white/[0.04]'
                }`}
              >
                <div
                  className={`w-3 h-3 rounded-full transition-all ${
                    errorMsg
                      ? 'bg-rose-400 scale-100'
                      : filled
                        ? 'bg-emerald-300 scale-100'
                        : 'bg-white/20 scale-75'
                  }`}
                />
              </div>
            );
          })}
        </div>

        {errorMsg && (
          <p className="text-center text-xs font-bold text-rose-400 -mt-2">{errorMsg}</p>
        )}

        <div className="grid grid-cols-3 gap-2.5">
          {['1', '2', '3', '4', '5', '6', '7', '8', '9'].map((digit) => (
            <button
              key={digit}
              type="button"
              onClick={() => appendDigit(digit)}
              className="h-14 rounded-2xl bg-white/[0.06] hover:bg-emerald-500/20 active:scale-95 border border-white/10 text-xl font-bold text-white transition cursor-pointer"
            >
              {digit}
            </button>
          ))}
          <button
            type="button"
            onClick={handleClear}
            className="h-14 rounded-2xl bg-white/[0.04] hover:bg-white/[0.1] active:scale-95 border border-white/10 text-xs font-semibold text-slate-300 transition cursor-pointer"
          >
            Clear
          </button>
          <button
            type="button"
            onClick={() => appendDigit('0')}
            className="h-14 rounded-2xl bg-white/[0.06] hover:bg-emerald-500/20 active:scale-95 border border-white/10 text-xl font-bold text-white transition cursor-pointer"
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
      </motion.div>
    </div>
  );
}
