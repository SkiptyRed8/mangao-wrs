// Customer feedback (added Nov 29, 2026): customers and guests rate the app and the station's service
// (1 to 5 stars) with an optional review; the owner sees the averages and every review and gets an alert.
const { test, before, after, describe } = require('node:test');
const assert = require('node:assert/strict');
const { freshDb, api, closeDb, loginAs, setNow } = require('./helpers');
const { one } = require('../src/db');

const as = (t, r) => r.set('Authorization', `Bearer ${t}`);
const typed = { mode: 'typed', house: '12', street: 'Sampaguita St.', barangay: 'Commonwealth' };
const GUEST = 'guest-' + 'f'.repeat(24);

let owner, staff, ana;
before(async () => {
  await freshDb();
  owner = await loginAs('09170000001', 'owner123');
  staff = await loginAs('09170000002', 'staff123');
  ana = await loginAs('09172001111', 'ana123');
});
after(async () => {
  setNow(null);
  await closeDb();
});

/** Ana orders, the owner accepts with himself as the rider, staff send it out, the owner delivers it. */
async function deliveredOrder() {
  const o = await as(ana, api().post('/api/orders')).send({ type: 'Refill', quantity: 2, address: typed });
  const id = o.body.order.id;
  await as(owner, api().post('/api/admin/orders/accept')).send({ ids: [id], riderId: 1 });
  await as(staff, api().post('/api/work/out')).send({ ids: [id] });
  const d = await as(owner, api().post(`/api/admin/orders/${id}/delivered`)).send({ paid: true });
  assert.equal(d.status, 200, JSON.stringify(d.body));
  return id;
}

describe('Customer feedback', () => {
  test('a customer rates the app and the station; the owner is told', async () => {
    const r = await as(ana, api().post('/api/feedback')).send({ appRating: 5, appReview: 'Easy to order', serviceRating: 4, serviceFeedback: 'Fast delivery, friendly rider' });
    assert.equal(r.status, 201, JSON.stringify(r.body));
    assert.equal(r.body.message, 'Thank you for your feedback!');
    assert.equal(r.body.feedback.appRating, 5);
    const n = await one("SELECT title, message FROM notifications WHERE user_id = 1 AND notification_type = 'Feedback' ORDER BY notification_id DESC LIMIT 1");
    assert.equal(n.title, 'New customer feedback');
    assert.equal(n.message, 'Ana Lim: app 5 of 5, service 4 of 5. "Fast delivery, friendly rider"');
  });

  test('both ratings are required and must be 1 to 5', async () => {
    const a = await as(ana, api().post('/api/feedback')).send({ serviceRating: 4 });
    assert.equal(a.body.error.title, 'Rate the app');
    const b = await as(ana, api().post('/api/feedback')).send({ appRating: 6, serviceRating: 4 });
    assert.equal(b.body.error.title, 'Rate the app');
    const c = await as(ana, api().post('/api/feedback')).send({ appRating: 4 });
    assert.equal(c.body.error.title, 'Rate our service');
  });

  test('an order can be rated once, only after it is delivered', async () => {
    const o = await as(ana, api().post('/api/orders')).send({ type: 'Refill', quantity: 1, address: typed });
    const early = await as(ana, api().post('/api/feedback')).send({ appRating: 4, serviceRating: 4, orderId: o.body.order.id });
    assert.equal(early.body.error.title, 'Not delivered yet');
    await as(owner, api().post(`/api/admin/orders/${o.body.order.id}/decline`)).send({ reason: 'Too many orders' });
    const id = await deliveredOrder();
    const first = await as(ana, api().post('/api/feedback')).send({ appRating: 4, serviceRating: 5, orderId: id });
    assert.equal(first.status, 201);
    const again = await as(ana, api().post('/api/feedback')).send({ appRating: 3, serviceRating: 3, orderId: id });
    assert.equal(again.body.error.title, 'Already rated');
    const mine = await as(ana, api().get('/api/feedback/mine'));
    assert.ok(mine.body.items.some((f) => f.orderId === id));
  });

  test('guests can rate; staff and the owner cannot post feedback', async () => {
    const g = await api().post('/api/feedback').set('X-Guest-Token', GUEST).send({ appRating: 3, serviceRating: 5 });
    assert.equal(g.status, 201);
    assert.equal((await as(staff, api().post('/api/feedback')).send({ appRating: 5, serviceRating: 5 })).status, 403);
    assert.equal((await api().post('/api/feedback').send({ appRating: 5, serviceRating: 5 })).status, 401);
  });

  test('the owner sees the averages and every review; staff cannot', async () => {
    const r = await as(owner, api().get('/api/feedback'));
    assert.equal(r.status, 200);
    assert.equal(r.body.summary.count, 3);
    assert.equal(r.body.summary.appAverage, 4);
    assert.equal(r.body.summary.serviceAverage, 4.7);
    assert.deepEqual(r.body.summary.appStars, [0, 0, 1, 1, 1]);
    assert.equal(r.body.items[0].name, 'Guest');
    assert.equal(r.body.items.at(-1).name, 'Ana Lim');
    assert.equal(r.body.items.at(-1).serviceFeedback, 'Fast delivery, friendly rider');
    assert.equal((await as(staff, api().get('/api/feedback'))).status, 403);
  });
});
