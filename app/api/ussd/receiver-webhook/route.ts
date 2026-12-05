import { NextRequest, NextResponse } from 'next/server';

export const dynamic = 'force-dynamic';

interface ReceiverEvent {
  account: string;
  name: string;
  amount?: string;
  rawText?: string;
  timestamp: number;
}

// In-memory store for recent receiver events (retained for 10 minutes)
const receiverStore: Map<string, ReceiverEvent> = new Map();
let latestEvent: ReceiverEvent | null = null;

function sanitizeAccountNamePrefix(raw: string): string {
  let s = raw
    .replace(/\b99\s*(?:ቀጣይ(?:\s*ገጽ)?|Next(?:\s*Page)?).*$/i, '')
    .replace(/\s*ይላኩ.*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
  if (!s) return '';
  s = s
    .replace(
      /^(?:የኢትዮጵያ\s*ንግድ\s*ባንክ\s*(?:ወደ|ለ)?|Commercial\s*Bank\s*of\s*Ethiopia\s*(?:to|for)?|CBE\s*(?:to|ወደ|ለ))\s*[:\-–—]?\s*/i,
      ''
    )
    .trim();
  const lower = s.toLowerCase();
  if (
    !s ||
    s === 'ወደ' ||
    s === 'ለ' ||
    lower === 'to' ||
    lower === 'for' ||
    lower === 'cbe' ||
    lower.includes('bank account') ||
    lower.includes('accountname') ||
    lower.includes('account name') ||
    lower.includes('account number')
  ) {
    return '';
  }
  return s;
}

export async function POST(req: NextRequest) {
  try {
    const body = await req.json().catch(() => ({}));

    // Support flexible field names from MacroDroid HTTP Post Action
    const name = (
      body.name ||
      body.receiverName ||
      body.fullName ||
      body.recipient ||
      body.customerName ||
      ''
    ).trim();

    let account = (
      body.account ||
      body.accountNumber ||
      body.receiverAccount ||
      body.phone ||
      body.phoneNumber ||
      body.acc ||
      ''
    ).replace(/\D/g, '');

    const amount = (body.amount || body.amt || '').toString().trim();
    const rawText = (body.text || body.message || body.ussdText || '').trim();

    if (!name && !rawText) {
      return NextResponse.json(
        { success: false, error: 'Recipient name or ussdText is required' },
        { status: 400 }
      );
    }

    // Extract receiver name from CBEBirr (*847#), Safaricom M-PESA (*733#), or Telebirr (*127#) USSD text
    let resolvedName = sanitizeAccountNamePrefix(name);
    if (!resolvedName && rawText) {
      const isTelebirrMenuScreen =
        /2\s*\.?\s*ገንዘብ\s*መላክ/i.test(rawText) ||
        /ወደ\s*ቴሌብር/i.test(rawText) ||
        /የተቀባዩ?\s*ቁጥር/i.test(rawText) ||
        /ስልክ\s*ቁጥር/i.test(rawText) ||
        /ሚስጥር\s*ቁጥር/i.test(rawText) ||
        /ፋይናንሺያል/i.test(rawText) ||
        /ዋና\s*ማውጫ/i.test(rawText);

      const telebirrMatch = !isTelebirrMenuScreen
        ? rawText.match(
            /(?:^|\r?\n|\s)(?:ለ|To)\s+(?:\+?251|0)?\d{9,12}\s+([A-Za-z\u1200-\u137F][A-Za-z\u1200-\u137F\s.'-]{1,80}?)(?=\s*(?:\r?\n|እባክዎ|ያረጋግጡ|1\.?\s*አዎ|0\.?\s*ሰርዝ|Please\s+confirm|1\.?\s*Yes|0\.?\s*Cancel|Cancel|Send|OK|Reply|ላክ|ይቅር|$))/i
          )
        : null;

      const mpesaMatch =
        rawText.match(
          /(?:ቁጥር|account(?:\s*number)?|acc\.?\s*no\.?)\s*:?\s*\d{6,18}\s*[-–—−\u2010-\u2015]\s*([A-Za-z\u1200-\u137F][A-Za-z\u1200-\u137F\s.'-]{1,80}?)(?=\s*(?:99\s*(?:ቀጣይ|Next)|ይላኩ|1\.?\s*(?:ያረጋግጡ|Confirm)|2\.?\s*የአካውንት|0\.?\s*(?:ለመሰረዝ|Cancel)|00\s*ለመመለስ|Cancel|Send|OK|Reply|ላክ|ይቅር|\r?\n\s*(?:99|1\.|0\.|00|Cancel|Send)|$))/i
        ) ||
        rawText.match(
          /\b\d{6,18}\s*[-–—−\u2010-\u2015]\s*([A-Za-z\u1200-\u137F][A-Za-z\u1200-\u137F\s.'-]{1,80}?)(?=\s*(?:99\s*(?:ቀጣይ|Next)|ይላኩ|1\.?\s*(?:ያረጋግጡ|Confirm)|2\.?\s*የአካውንት|0\.?\s*(?:ለመሰረዝ|Cancel)|00\s*ለመመለስ|Cancel|Send|OK|Reply|ላክ|ይቅር|$))/i
        );

      const match =
        rawText.match(
          /Account\s*Name\s*:\s*([A-Za-z\u1200-\u137F\s.'-]+?)(?=\s*(?:Bank\s*Account|Account\s*(?:Number|No)|Mobile\s*(?:No|Number)|1\s*OK|0\s*Cancel|1\.?\s*አዎ|0\.?\s*ሰርዝ|$))/i
        ) ||
        telebirrMatch ||
        mpesaMatch ||
        (!isTelebirrMenuScreen
          ? rawText.match(/(?:Transfer\s+to|ወደ|ለ)\s+([A-Za-z\u1200-\u137F\s.'-]+?)(?:\?|\.|\r?\n|\s*\d:|$)/i)
          : null) ||
        rawText.match(/\b([A-Z]{3,15}\s+[A-Z]{3,15}(?:\s+[A-Z]{3,15})?)\b/);

      if (match && match[1]) {
        const candidate = sanitizeAccountNamePrefix(match[1]);
        if (candidate) {
          resolvedName = candidate;
        }
      }
    }

    if (!account && rawText) {
      const accMatch = rawText.match(
        /(?:Bank\s*Account|Mobile\s*No|Phone|ቁጥር|Account(?:\s*Number)?)\s*:?\s*(\d{9,16})/i
      );
      if (accMatch && accMatch[1]) {
        account = accMatch[1];
      }
    }

    const event: ReceiverEvent = {
      account,
      name: resolvedName,
      amount,
      rawText,
      timestamp: Date.now(),
    };

    latestEvent = event;
    if (account) {
      receiverStore.set(account, event);
    }

    return NextResponse.json({
      success: true,
      message: `Receiver name [${resolvedName}] received and broadcasted successfully`,
      data: event,
    });
  } catch (error: any) {
    return NextResponse.json(
      { success: false, error: error?.message || 'Failed to process receiver webhook' },
      { status: 500 }
    );
  }
}

export async function GET(req: NextRequest) {
  const { searchParams } = new URL(req.url);
  const account = (searchParams.get('account') || '').replace(/\D/g, '');
  const clear = searchParams.get('clear') === 'true';

  let found: ReceiverEvent | null = null;

  if (account && receiverStore.has(account)) {
    found = receiverStore.get(account)!;
    if (clear) receiverStore.delete(account);
  } else if (account && account.length >= 9) {
    const tail9 = account.slice(-9);
    for (const [k, ev] of receiverStore.entries()) {
      if (k.length >= 9 && k.slice(-9) === tail9) {
        found = ev;
        if (clear) receiverStore.delete(k);
        break;
      }
    }
  }
  if (!found && latestEvent && Date.now() - latestEvent.timestamp < 300000) {
    const latestAcc = (latestEvent.account || '').replace(/\D/g, '');
    const accountMatches =
      !account ||
      !latestAcc ||
      latestAcc === account ||
      (account.length >= 9 && latestAcc.length >= 9 && latestAcc.slice(-9) === account.slice(-9));
    if (accountMatches) {
      found = latestEvent;
      if (clear) latestEvent = null;
    }
  }

  return NextResponse.json({
    success: true,
    hasReceiver: !!found,
    event: found,
  });
}
