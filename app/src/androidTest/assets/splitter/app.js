const PEOPLE = { a: 'Asha', b: 'Bilal', c: 'Chitra' };
const $ = (id) => document.querySelector(`[data-testid="${id}"]`);
const rupees = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
let items = JSON.parse(localStorage.getItem('items') || '[]');

function draw() {
  const total = items.reduce((sum, i) => sum + i.amount, 0);
  $('total').textContent = rupees.format(total);
  $('share').textContent = rupees.format(total / SHARE_BY);
  $('empty').hidden = items.length > 0;
  $('list').replaceChildren(...items.map((i) => {
    const li = document.createElement('li');
    li.dataset.testid = 'item';
    li.textContent = `${i.what}: ${rupees.format(i.amount)}, paid by ${PEOPLE[i.payer]}${i.shared ? '' : ', not shared'}`;
    return li;
  }));
}
const SHARE_BY = 3;
$('form').addEventListener('submit', (e) => {
  e.preventDefault();
  const amount = parseFloat($('amount').value);
  if (!(amount > 0)) return;
  items.push({ what: $('what').value || 'Expense', amount, payer: $('payer').value, shared: $('shared').checked });
  localStorage.setItem('items', JSON.stringify(items));
  $('what').value = $('amount').value = '';
  draw();
});
$('details-toggle').addEventListener('click', () => document.querySelector('.fold').classList.toggle('open'));
draw();
