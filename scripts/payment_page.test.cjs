const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const script = fs.readFileSync('hosting/payment-page/index.html', 'utf8').match(/<script>([\s\S]*?)<\/script>/)[1];
function run(extra) {
  const elements = new Map();
  const document = {getElementById(id) {
    if (!elements.has(id)) elements.set(id, {style:{},classList:{add(){}},addEventListener(){}});
    return elements.get(id);
  }};
  vm.runInNewContext(script, {window:{location:{search:'?rid=rf_abcdefghijklmnop&pa=alice@upi&cu=INR&'+extra}},document,URLSearchParams,setTimeout(){}});
  return document;
}
test('exact maximum integer paise survives browser formatting', () => {
  assert.equal(run('am=92233720368547758.07').getElementById('amountDisplay').textContent, '₹92233720368547758.07');
});
test('ambiguous, fractional and malformed amounts fail closed', () => {
  for (const input of ['am=1e2','am=1.001','am=Infinity','am=0','am=100&am=1','am=1&pa=evil@upi','am=1&exp=bad','am=92233720368547758.08']) {
    assert.equal(run(input).getElementById('errorBox').style.display, 'block',input);
  }
});
