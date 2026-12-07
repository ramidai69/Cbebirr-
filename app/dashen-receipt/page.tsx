import { Suspense } from 'react';
import OfficialDashenReceiptView from '@/components/OfficialDashenReceiptView';

export const dynamic = 'force-dynamic';

export default function DashenReceiptPage() {
  return (
    <Suspense
      fallback={
        <div className="min-h-screen bg-[#012169] flex items-center justify-center text-white text-sm font-medium">
          Loading Dashen Bank receipt...
        </div>
      }
    >
      <OfficialDashenReceiptView />
    </Suspense>
  );
}
