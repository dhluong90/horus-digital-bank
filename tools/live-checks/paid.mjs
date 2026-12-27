// After the app sent a PayNow payment, a QR payment and a bill (acceptance steps AT-03, AT-04, AT-13): what the bank itself says about them.
// Each one is COMPLETED, there are exactly three, and Everyday went down once by each amount. Exit 1 on any difference.
const edge = 'http://localhost:8080';
const s = await fetch(edge + '/v1/sessions', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'satish', password: 'Satish-demo-1' }) });
if (!s.ok) { console.log('sign-in did not answer:', s.status); process.exit(4); }
const cookie = s.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
const read = async (path) => { const r = await fetch(edge + path, { headers: { cookie } }); if (!r.ok) throw new Error(`${path} ${r.status}`); return r.json(); };
const everyday = (await read('/v1/accounts')).data.find((a) => a.name === 'Everyday');
const ids = [...new Set(JSON.stringify(await read(`/v1/payments/accounts/${everyday.accountId}/activity`)).match(/pmt_[A-Za-z0-9]+/g) ?? [])].filter((id) => !/SEED/.test(id)); // the sample payments of the stack are not this run's
const today = [];
for (const id of ids) { const p = await read(`/v1/payments/${id}`); today.push([p.amount?.amountMinor, p.status, p.channelType ?? p.type]); }
today.sort((a, b) => b[0] - a[0]);
console.log('payments:', JSON.stringify(today));
console.log('Everyday:', everyday.balance.amountMinor, 'available', everyday.availableBalance.amountMinor);
const ok = JSON.stringify(today.map((x) => x.slice(0, 2))) === JSON.stringify([[2500, 'COMPLETED'], [1300, 'COMPLETED'], [1250, 'COMPLETED']]) && everyday.balance.amountMinor === 500000 - 5050 && everyday.availableBalance.amountMinor === 500000 - 5050;
console.log('THREE PAYMENTS COMPLETED, BALANCE DOWN ONCE BY EACH:', ok ? 'PASS' : 'FAIL');
process.exit(ok ? 0 : 1);
