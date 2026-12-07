import { NextRequest, NextResponse } from 'next/server';
import path from 'path';
import fs from 'fs';
import sharp from 'sharp';
import { jsPDF } from 'jspdf';

export const dynamic = 'force-dynamic';
import { getReceiptAsync } from '@/lib/receipt-store';
import { generateMatchedSquareQrPngBuffer } from '@/lib/styled-qr';
import { amountToWords, formatReceiptDateDisplay, wrapReceiptLines } from '@/lib/receipt-format';

function escapeXml(unsafe: string): string {
  if (!unsafe) return '';
  return String(unsafe)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

export async function GET(req: NextRequest) {
  try {
    const { searchParams } = req.nextUrl;
    const ref = searchParams.get('TID') || searchParams.get('ref') || searchParams.get('tid') || '-';
    const stored = await getReceiptAsync(ref);

    if (
      stored?.brand === 'dashen' &&
      (searchParams.get('brand') || '').trim().toLowerCase() !== 'cbebirr'
    ) {
      const dashenUrl = req.nextUrl.clone();
      dashenUrl.pathname = `/r/${encodeURIComponent(ref)}`;
      dashenUrl.searchParams.set('brand', 'dashen');
      dashenUrl.searchParams.set('view', 'html');
      return NextResponse.redirect(dashenUrl);
    }

    const rawAmt = searchParams.get('amt') || (stored && stored.amt) || '0.00';
    const date = formatReceiptDateDisplay(searchParams.get('date') || (stored && stored.date) || '-');
    const rec = searchParams.get('rec') || searchParams.get('receiverAccount') || (stored && stored.rec) || '-';
    const recName = searchParams.get('name') || searchParams.get('receiverName') || (stored ? (stored.name || '') : '');
    const user = searchParams.get('user') || searchParams.get('fullName') || (stored && stored.user) || 'CBEBIRR CUSTOMER';
    let rawAcc = searchParams.get('PH') || searchParams.get('acc') || searchParams.get('userAcc') || (stored && stored.acc) || '';
    if (rawAcc.startsWith('251')) {
      rawAcc = rawAcc.slice(3);
    }
    const userAcc = rawAcc;
    const bank = searchParams.get('bank') || searchParams.get('destBank') || (stored && stored.bank) || '';
    const cleanDestBank = bank && !/^(all banks|cbebirr|cbe birr|cbe)$/i.test(bank.trim()) ? bank.trim() : '';
    const reason = searchParams.get('reason') || (stored && stored.reason) || (cleanDestBank ? 'Customer transfer to other banks via IPS' : 'Customer transfer to CBE account');
    const format = searchParams.get('format') || 'pdf';
    const inline = searchParams.get('inline') === '1' || searchParams.get('inline') === 'true';

    const parsedAmt = parseFloat(rawAmt);
    const numericAmt = !isNaN(parsedAmt) && parsedAmt >= 0 ? parsedAmt : 0;
    const formattedAmt = numericAmt.toFixed(2);
    const resolvedRef = stored?.ref || ref;
    const orderId = searchParams.get('orderId') || stored?.orderId || resolvedRef;
    const feeParam = searchParams.get('fee') || searchParams.get('serviceCharge') || (stored && stored.serviceCharge);
    const vatParam = searchParams.get('vat') || (stored && stored.vat);
    const totalPaidParam = searchParams.get('totalPaid') || (stored && stored.totalPaidAmount);

    const isBankOrWallet =
      Boolean(cleanDestBank) ||
      Boolean(feeParam && parseFloat(String(feeParam)) > 0) ||
      (reason && (reason.toLowerCase().includes('bank') || reason.toLowerCase().includes('wallet') || reason.toLowerCase().includes('ips')));

    let serviceCharge = '0.00';
    let vatAmount = '0.00';
    let totalPaid = formattedAmt;
    // Strictly convert ONLY the actual transferred principal amount (excluding transaction fee & VAT)
    const amountInWordsString = amountToWords(numericAmt);

    if (isBankOrWallet) {
      if (feeParam && !isNaN(parseFloat(feeParam)) && parseFloat(feeParam) > 0) {
        const sc = parseFloat(feeParam);
        const v = vatParam && !isNaN(parseFloat(vatParam)) ? parseFloat(vatParam) : +(sc * 0.15).toFixed(5);
        const td = totalPaidParam && !isNaN(parseFloat(totalPaidParam)) ? parseFloat(totalPaidParam) : +(numericAmt + sc + v).toFixed(2);
        serviceCharge = sc >= 0.005 && sc < 0.01 ? '0.01' : sc.toFixed(2);
        vatAmount = v.toFixed(2);
        totalPaid = td.toFixed(2);
      } else {
        const sc = Math.max(0.005, +(numericAmt * 0.005).toFixed(5));
        const v = +(sc * 0.15).toFixed(5);
        const td = +(numericAmt + sc + v).toFixed(2);
        serviceCharge = sc >= 0.005 && sc < 0.01 ? '0.01' : sc.toFixed(2);
        vatAmount = v.toFixed(2);
        totalPaid = td.toFixed(2);
      }
    }

    const forwardedHost = req.headers.get('x-forwarded-host') || req.headers.get('host') || '';
    const forwardedProto = req.headers.get('x-forwarded-proto') || 'https';
    const reqOrigin = forwardedHost ? `${forwardedProto}://${forwardedHost}` : req.nextUrl.origin;
    const qrBase =
      reqOrigin &&
      reqOrigin.startsWith('https://') &&
      reqOrigin.length <= 50 &&
      !reqOrigin.includes('run.app') &&
      !reqOrigin.includes('localhost') &&
      !reqOrigin.includes('127.0.0.1') &&
      !reqOrigin.includes('0.0.0.0')
        ? reqOrigin.replace(/\/$/, '')
        : 'https://cbebirrplusbank.vercel.app';
    const qrTargetUrl = `${qrBase}/r/${encodeURIComponent(resolvedRef)}`;
    const qrBuffer = await generateMatchedSquareQrPngBuffer(qrTargetUrl, 208);

    const upperUser = user.toUpperCase();
    const debitAccountText = userAcc ? `${userAcc} - ${upperUser}` : upperUser;
    const isPhoneRec = rec.startsWith('09') || rec.startsWith('07') || (rec.startsWith('251') && rec.length >= 11);
    const creditLabel = cleanDestBank
      ? cleanDestBank
      : (isPhoneRec ? 'Customer E-money Account' : 'CBE Bank Account');
    const creditAccountText = `${rec} - ${creditLabel}`;

    const customerLines = wrapReceiptLines(upperUser, 25, 2);
    const creditLines = wrapReceiptLines(creditAccountText, 29, 2);
    const recvLines = recName ? wrapReceiptLines(recName, 29, 2) : [];
    const wordsLines = wrapReceiptLines(amountInWordsString, 66, 2);
    const wordsWrapped = wordsLines.length > 1;
    const reasonY = wordsWrapped ? 1488 : 1474;
    const channelY = wordsWrapped ? 1520 : 1506;

    // High-resolution SVG text overlay mapped onto 1330 x 1824 (2x of 665 x 912)
    const svgOverlay = Buffer.from(`
      <svg width="1330" height="1824" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <filter id="png-text-softness-dl" filterUnits="userSpaceOnUse" x="0" y="0" width="1330" height="1824">
            <feGaussianBlur in="SourceGraphic" stdDeviation="0.56" />
          </filter>
        </defs>

        <!-- LAYER 1: CRISP BACKGROUND-MATCHED MASKS -->
        <g>
          <rect x="472" y="0" width="412" height="34" fill="#800080" />
          <rect x="472" y="62" width="412" height="36" fill="#800080" />
          <rect x="616" y="112" width="120" height="32" fill="#800080" />

          <rect x="8" y="166" width="550" height="450" fill="#ffffff" />
          <rect x="692" y="166" width="628" height="408" fill="#ffffff" />

          <rect x="510" y="636.4" width="320" height="30" fill="#ffffff" />
          <rect x="8" y="710" width="230" height="264" fill="#ffffff" />
          <rect x="870" y="708" width="450" height="268" fill="#ffffff" />

          <rect x="520" y="1004" width="264" height="28" fill="#800080" />

          <rect x="1" y="1071" width="210" height="33" fill="#800080" />
          <rect x="570" y="1071" width="230" height="33" fill="#800080" />
          <rect x="1072" y="1071" width="120" height="33" fill="#800080" />

          <rect x="28" y="1121" width="500" height="44" fill="#ffffff" />
          <rect x="550" y="1121" width="400" height="44" fill="#ffffff" />
          <rect x="1076" y="1121" width="240" height="44" fill="#ffffff" />

          <rect x="876" y="1172" width="444" height="252" fill="#ffffff" />

          <rect x="8" y="1414" width="280" height="116" fill="#ffffff" />
          <rect x="350" y="1414" width="960" height="116" fill="#ffffff" />

          <rect x="264" y="1546" width="508" height="34.4" fill="#ffffff" />
          <rect x="224" y="1600" width="596" height="34" fill="#ffffff" />

          <rect x="1034" y="1536" width="216" height="216" fill="#ffffff" />
        </g>

        <!-- LAYER 2: 100% SCREENSHOT-MATCHED LAYOUT + BOLD 700 + PNG SOFTNESS -->
        <g
          filter="url(#png-text-softness-dl)"
          font-family="'Liberation Sans', 'DejaVu Sans', 'Noto Sans Ethiopic', 'Noto Sans', Arial, Helvetica, sans-serif"
          fill="#141414"
          font-size="22.2"
          font-weight="700"
        >
          <g fill="#ffffff" font-weight="700" text-anchor="middle">
            <text x="680" y="26" font-size="28.4">Commercial Bank of Ethiopia</text>
            <text x="680" y="90" font-size="26.4">VAT Invoice/ Customer Receipt</text>
            <text x="680" y="138" font-size="25">CBEBirr</text>
          </g>

          <text x="13" y="191" font-size="25.2" font-weight="700" fill="#080808">Company Address &amp; Other Information</text>
          <text x="13" y="238">Country: Ethiopia</text>
          <text x="13" y="269.6">City: Addis Ababa</text>
          <text x="13" y="302.8">Address: Ras Desta Damtew St, 01, Kirkos</text>
          <text x="13" y="336">Postal code: 255</text>
          <text x="13" y="369.2">SWIFT Code: CBETETAA</text>
          <text x="13" y="402.4">Email: info@cbe.com.et</text>
          <text x="13" y="435.6">Tel: 251-551-50-04</text>
          <text x="13" y="468.8">Fax: 251-551-45-22</text>
          <text x="13" y="502">TIN 0000006966</text>
          <text x="13" y="533.2">VAT Invoice No:</text>
          <text x="13" y="570.4">VAT Registration No:011140</text>
          <text x="13" y="603.6">VAT Registration Date: 01/01/2003</text>

          <text x="704" y="191" font-size="25.2" font-weight="700" fill="#080808">Customer Information</text>
          <text x="704" y="238">Customer Name:</text>
          ${customerLines.map((line, i) => `<text x="954" y="${238 + i * 24}">${escapeXml(line)}</text>`).join('')}
          <text x="704" y="269.6">Region:</text>
          <text x="704" y="302.8">City:</text>
          <text x="704" y="336">Sub city:</text>
          <text x="704" y="369.2">Wereda/kebele:</text>
          <text x="704" y="402.4">VAT Registration No:</text>
          <text x="704" y="435.6">VAT Registration Date:</text>
          <text x="704" y="468.8">TIN (TAX ID):</text>
          <text x="704" y="502">Branch:</text>
          <text x="708" y="545">TIN (TAX ID):</text>

          <text x="671" y="656" font-size="25" font-weight="700" fill="#141414" text-anchor="middle">Transaction Information</text>

          <text x="13" y="735">Debit Account</text>
          <text x="887" y="735" font-size="${debitAccountText.length > 33 ? 19.8 : 22.2}">${escapeXml(debitAccountText)}</text>

          <text x="13" y="771">Credit Account</text>
          ${creditLines.map((line, i) => `<text x="887" y="${771 + i * 25.6}" font-size="${line.length > 32 ? 19.8 : 22.2}">${escapeXml(line)}</text>`).join('')}

          <text x="13" y="826">Receiver Name</text>
          ${recvLines.map((line, i) => `<text x="887" y="${826 + i * 25.6}" font-size="${line.length > 32 ? 19.8 : 22.2}">${escapeXml(line)}</text>`).join('')}

          <text x="13" y="895">Order ID</text>
          <text x="887" y="895">${escapeXml(orderId)}</text>

          <text x="13" y="927">Transaction Status</text>
          <text x="887" y="927">Completed</text>

          <text x="13" y="960">Reference</text>

          <text x="657" y="1025" fill="#ffffff" font-size="25" font-weight="700" text-anchor="middle">Transaction Details</text>

          <g fill="#ffffff" font-size="24.4" font-weight="700">
            <text x="5" y="1093">Receipt Number</text>
            <text x="589" y="1093">Transaction Date</text>
            <text x="1085" y="1093">Amount</text>
          </g>

          <text x="39" y="1143">${escapeXml(resolvedRef)}</text>
          <text x="604" y="1143">${escapeXml(date)}</text>
          <text x="1120" y="1143" text-anchor="start">${escapeXml(formattedAmt)}</text>

          <text x="884" y="1202">Paid amount</text>
          <text x="1100" y="1202" text-anchor="start">${escapeXml(formattedAmt)}</text>

          <text x="884" y="1236">Service Charge</text>
          <text x="1100" y="1236" text-anchor="start">${escapeXml(serviceCharge)}</text>

          <text x="884" y="1270">Disaster Response</text>
          <text x="884" y="1294">Contribution</text>
          <text x="1100" y="1280" text-anchor="start">0.00</text>

          <text x="884" y="1336">VAT</text>
          <text x="1100" y="1336" text-anchor="start">${escapeXml(vatAmount)}</text>

          <text x="884" y="1370">Tip</text>
          <text x="1100" y="1370" text-anchor="start">0.00</text>

          <text x="884" y="1404">Total Paid Amount</text>
          <text x="1100" y="1404" text-anchor="start">${escapeXml(totalPaid)}</text>

          <text x="13" y="1440">Total Amount in word</text>
          ${wordsLines.map((line, i) => `<text x="371" y="${1440 + i * 23}" font-size="${line.length > 52 ? 19.6 : 21.8}">${escapeXml(line)}</text>`).join('')}

          <text x="13" y="${reasonY}">Payment Reason</text>
          <text x="371" y="${reasonY}">${escapeXml(reason)}</text>

          <text x="13" y="${channelY}">Payment Channel</text>
          <text x="371" y="${channelY}">API</text>

          <text x="522" y="1574" font-size="27" font-weight="700" fill="#881288" text-anchor="middle">The Bank you can always rely on!</text>
          <text x="522" y="1626" font-size="21.6" font-weight="700" text-anchor="middle">© 2026 Commercial Bank of Ethiopia. All rights reserved</text>
        </g>
      </svg>
    `);

    const templatePath = path.join(process.cwd(), 'public', 'screens', 'official_receipt_hq.png');
    if (!fs.existsSync(templatePath)) {
      return NextResponse.json({ error: 'Official receipt template not found' }, { status: 404 });
    }

    const compositedPngBuffer = await sharp(templatePath)
      .composite([
        { input: svgOverlay, top: 0, left: 0 },
        { input: qrBuffer, top: 1540, left: 1038 },
      ])
      .png({ quality: 95 })
      .toBuffer();

    if (format === 'png') {
      const uint8 = new Uint8Array(compositedPngBuffer);
      return new NextResponse(uint8, {
        headers: {
          'Content-Type': 'image/png',
          'Content-Disposition': `attachment; filename="CBEBirr_Receipt_${ref}.png"`,
          'Cache-Control': 'public, max-age=3600',
        },
      });
    }

    const doc = new jsPDF({ orientation: 'portrait', unit: 'mm', format: 'a4' });
    const base64Data = compositedPngBuffer.toString('base64');
    doc.addImage(`data:image/png;base64,${base64Data}`, 'PNG', 0, 0, 210, 288, undefined, 'FAST');

    const pdfArrayBuffer = doc.output('arraybuffer');
    const pdfUint8 = new Uint8Array(pdfArrayBuffer);

    const dispositionType = inline ? 'inline' : 'attachment';
    return new NextResponse(pdfUint8, {
      headers: {
        'Content-Type': 'application/pdf',
        'Content-Disposition': `${dispositionType}; filename="CBEBirr_Receipt_${ref}.pdf"`,
        'Cache-Control': 'public, max-age=3600',
      },
    });
  } catch (error) {
    console.error('Error generating official receipt file:', error);
    return NextResponse.json({ error: 'Failed to generate official receipt' }, { status: 500 });
  }
}
