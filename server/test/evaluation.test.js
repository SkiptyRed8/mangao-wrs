// Changes after the client evaluation (Nov 15, 2026): alerts reach the right person only, staff and riders
// are told right away, no double orders, returning customers, temporary passwords, backup, and a peak day.
// Phone notifications are not sent to Firebase in tests: the server keeps what it would send (/__test/pushes).
const { test, before, after, describe } = require('node:test');
const assert = require('node:assert/strict');
const request = require('supertest');
const { freshDb, api, closeDb, loginAs, setNow, API_URL } = require('./helpers');
const { one, query } = require('../src/db');

const as = (t, r) => r.set('Authorization', `Bearer ${t}`);
const typed = { mode: 'typed', house: '12', street: 'Sampaguita St.', barangay: 'Commonwealth' };
const phoneToken = (name) => `fcm-${name}-`.padEnd(48, 'x');

async function pushes() {
  return (await request(API_URL).get('/__test/pushes')).body.items;
}
async function clearPushes() {
  await request(API_URL).post('/__test/pushes/clear').send({});
}
async function ids() {
  const rows = await query("SELECT user_id, phone_number FROM users WHERE phone_number IN ('09170000001','09170000002','09170000003','09172001111','09171234567')");
  const m = {};
  for (const r of rows) m[r.phone_number] = r.user_id;
  return { owner: m['09170000001'], staff: m['09170000002'], rider: m['09170000003'], ana: m['09172001111'], maria: m['09171234567'] };
}

let owner, staff, juan, ana, maria, who;
before(async () => {
  await freshDb();
  owner = await loginAs('09170000001', 'owner123');
  staff = await loginAs('09170000002', 'staff123');
  juan = await loginAs('09170000003', 'rider123');
  ana = await loginAs('09172001111', 'ana123');
  maria = await loginAs('09171234567', 'maria123');
  who = await ids();
});
after(async () => {
  setNow(null);
  await closeDb();
});

describe('Alerts go only to the person they are for', { skip: !API_URL && 'Java server only' }, () => {
  test('a phone used by the owner and then by a customer stops getting owner alerts after log out', async () => {
    const T = phoneToken('shared');
    await clearPushes();
    await as(owner, api().post('/api/notifications/device')).send({ token: T, platform: 'android' });
    const o1 = await as(ana, api().post('/api/orders')).send({ type: 'Refill', quantity: 1, address: typed });
    assert.equal(o1.status, 201);
    let p = (await pushes()).filter((x) => x.token === T);
    assert.deepEqual(p.map((x) => [x.type, x.role]), [['New Order', 'Owner']], 'the owner phone gets the new order');

    // Log out on that phone (the app unlinks the phone first), then Ana logs in on it.
    assert.equal((await as(owner, api().post('/api/notifications/device/remove')).send({ token: T })).body.ok, true);
    await as(ana, api().post('/api/notifications/device')).send({ token: T, platform: 'android' });
    await clearPushes();
    const o2 = await as(maria, api().post('/api/orders')).send({ type: 'Refill', quantity: 2, address: typed });
    p = (await pushes()).filter((x) => x.token === T);
    assert.equal(p.length, 0, 'no owner alert on the customer phone');

    const acc = await as(owner, api().post('/api/admin/orders/accept')).send({ ids: [o1.body.order.id], riderId: who.rider });
    assert.equal(acc.status, 200, JSON.stringify(acc.body));
    p = (await pushes()).filter((x) => x.token === T);
    assert.deepEqual(p.map((x) => [x.type, x.role]), [['Order Accepted', 'Customer']], 'only her own order update');
    await as(owner, api().post(`/api/admin/orders/${o2.body.order.id}/decline`)).send({ reason: 'Too many orders' });
  });

  test('a phone that logs in with another account moves to that account', async () => {
    const T = phoneToken('moved');
    await as(owner, api().post('/api/notifications/device')).send({ token: T });
    await as(maria, api().post('/api/notifications/device')).send({ token: T });
    const rows = await query('SELECT user_id FROM device_tokens WHERE push_token = ?', [T]);
    assert.deepEqual(rows.map((r) => r.user_id), [who.maria]);
    await clearPushes();
    await as(ana, api().post('/api/orders')).send({ type: 'Refill', quantity: 1, address: typed });
    assert.equal((await pushes()).filter((x) => x.token === T).length, 0);
  });

  test('every phone alert goes to an account with the matching role', async () => {
    const all = await pushes();
    const roleOf = {};
    for (const r of await query('SELECT d.push_token, u.role FROM device_tokens d JOIN users u ON u.user_id = d.user_id')) roleOf[r.push_token] = r.role;
    for (const x of all) assert.equal(roleOf[x.token], x.role, `${x.type} went to a ${roleOf[x.token]} phone`);
  });
});

describe('Staff and riders are told right away', () => {
  test('new order, accepted, sent out, rider changed and cancelled', async () => {
    const o = await as(ana, api().post('/api/orders')).send({ type: 'Refill', quantity: 3, address: typed });
    const id = o.body.order.id;
    const staffNew = await one("SELECT title, message FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'New Order'", [who.staff, id]);
    assert.equal(staffNew.title, 'New order');
    assert.match(staffNew.message, /Waiting for the owner to accept/);

    await as(owner, api().post('/api/admin/orders/accept')).send({ ids: [id], riderId: who.rider });
    const todo = await one("SELECT title, message FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'To Do'", [who.staff, id]);
    assert.equal(todo.title, 'Order to prepare');
    assert.match(todo.message, /^Ana Lim: 3 gallons refill\. Delivery /);
    const assigned = await one("SELECT title FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'Assigned'", [who.rider, id]);
    assert.equal(assigned.title, 'New delivery for you');

    // Owner takes it over, then gives it back to Juan: Juan is told when it is his again.
    await as(owner, api().post(`/api/admin/orders/${id}/rider`)).send({ riderId: who.owner });
    await as(owner, api().post(`/api/admin/orders/${id}/rider`)).send({ riderId: who.rider });
    const back = await query("SELECT title FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'Assigned' ORDER BY notification_id", [who.rider, id]);
    assert.deepEqual(back.map((r) => r.title), ['New delivery for you', 'Delivery assigned to you']);

    const out = await as(staff, api().post('/api/work/out')).send({ ids: [id] });
    assert.equal(out.status, 200, JSON.stringify(out.body));
    const ready = await one("SELECT title, message FROM notifications WHERE user_id = ? AND notification_type = 'Deliveries Ready' ORDER BY notification_id DESC LIMIT 1", [who.rider]);
    assert.equal(ready.title, 'Delivery ready');
    assert.match(ready.message, /Out for delivery now/);
    const customer = await one("SELECT message FROM notifications WHERE notification_type = 'Out for Delivery' ORDER BY notification_id DESC LIMIT 1");
    assert.equal(customer.message, 'Your rider is on the way.', 'the customer message is unchanged');

    const o2 = await as(maria, api().post('/api/orders')).send({ type: 'Refill', quantity: 2, address: typed });
    await as(owner, api().post('/api/admin/orders/accept')).send({ ids: [o2.body.order.id], riderId: who.rider });
    await as(owner, api().post(`/api/admin/orders/${o2.body.order.id}/cancel`)).send({ reason: 'Customer asked to cancel' });
    const sc = await one("SELECT message FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'Cancelled'", [who.staff, o2.body.order.id]);
    assert.match(sc.message, /Do not prepare it/);
    const rc = await one("SELECT title FROM notifications WHERE user_id = ? AND order_id = ? AND notification_type = 'Delivery Cancelled'", [who.rider, o2.body.order.id]);
    assert.equal(rc.title, 'Delivery cancelled');
  });

  test('staff and riders see their own alerts on the bell', async () => {
    const s = await as(staff, api().get('/api/notifications'));
    assert.equal(s.status, 200);
    assert.ok(s.body.items.length > 0);
    assert.ok(s.body.items.every((n) => ['New Order', 'To Do', 'Cancelled', 'Refill Tank'].includes(n.type)), JSON.stringify(s.body.items.map((n) => n.type)));
    const r = await as(juan, api().get('/api/notifications'));
    assert.ok(r.body.items.every((n) => ['Assigned', 'Deliveries Ready', 'Delivery Cancelled'].includes(n.type)));
  });
});

describe('No double orders from a double tap', () => {
  test('the same order form sent twice is saved once', async () => {
    const body = { type: 'Refill', quantity: 2, address: typed, requestId: 'form-ana-0001-abcdef' };
    const a = await as(ana, api().post('/api/orders')).send(body);
    const b = await as(ana, api().post('/api/orders')).send(body);
    assert.equal(a.status, 201);
    assert.equal(b.status, 200);
    assert.equal(b.body.repeat, true);
    assert.equal(b.body.order.id, a.body.order.id);
    assert.equal(b.body.message, 'Your order was already received. It was saved only once.');
    const c = await as(ana, api().post('/api/orders')).send({ ...body, requestId: 'form-ana-0002-abcdef' });
    assert.notEqual(c.body.order.id, a.body.order.id, 'a new form is a new order');
  });

  test('walk-in and logged delivery orders too', async () => {
    const w = { quantity: 2, paid: true, requestId: 'walkin-0001-abcdef' };
    const w1 = await as(staff, api().post('/api/work/walk-in')).send(w);
    const w2 = await as(staff, api().post('/api/work/walk-in')).send(w);
    assert.equal(w1.status, 201);
    assert.equal(w2.status, 200);
    assert.equal(w2.body.id, w1.body.id);
    assert.equal(w2.body.message, 'Already saved: 2 gallons, Paid');
    const d = { name: 'Lito Cruz', phone: '0918 777 1212', address: '7 Narra St., Commonwealth', quantity: 1, channel: 'Call', requestId: 'logged-0001-abcdef' };
    const d1 = await as(staff, api().post('/api/work/delivery')).send(d);
    const d2 = await as(staff, api().post('/api/work/delivery')).send(d);
    assert.equal(d1.status, 201);
    assert.equal(d2.status, 200);
    assert.equal(d2.body.order.id, d1.body.order.id);
    assert.equal((await one("SELECT COUNT(*) AS n FROM orders WHERE customer_name = 'Lito Cruz'")).n, 1);
  });
});

describe('Returning customers when logging an order', () => {
  test('part of a name or phone number suggests the customer with the last address', async () => {
    const byName = await as(staff, api().get('/api/work/customers?q=Lito'));
    assert.equal(byName.status, 200);
    assert.deepEqual(byName.body.items[0], { name: 'Lito Cruz', phone: '09187771212', address: '7 Narra St., Commonwealth' });
    const byPhone = await as(owner, api().get('/api/work/customers?q=0918 777'));
    assert.equal(byPhone.body.items[0].name, 'Lito Cruz');
    const account = await as(staff, api().get('/api/work/customers?q=Pedro'));
    assert.equal(account.body.items[0].phone, '09172221010');
    assert.deepEqual((await as(staff, api().get('/api/work/customers?q=L'))).body.items, [], 'needs 2 letters');
    assert.equal((await as(ana, api().get('/api/work/customers?q=Lito'))).status, 403);
  });
});

describe('Temporary passwords are changed at the first log in', () => {
  test('a new account and a reset password must be changed; the new one must be different', async () => {
    const r = await as(owner, api().post('/api/staff')).send({ name: 'Nina Cruz', phone: '0917 555 6666', email: 'nina@gmail.com', role: 'Rider', password: 'nina123' });
    assert.equal(r.status, 201);
    let login = await api().post('/api/auth/login').send({ phone: '09175556666', password: 'nina123' });
    assert.equal(login.body.user.mustChangePassword, true);
    const t = login.body.token;
    const same = await as(t, api().post('/api/account/password')).send({ oldPassword: 'nina123', newPassword: 'nina123' });
    assert.equal(same.body.error.title, 'Choose a new password');
    const ok = await as(t, api().post('/api/account/password')).send({ oldPassword: 'nina123', newPassword: 'nina456' });
    assert.equal(ok.body.message, 'Password changed');
    assert.equal((await as(t, api().get('/api/auth/me'))).body.user.mustChangePassword, false);
    const reset = await as(owner, api().post(`/api/staff/${r.body.account.id}/reset-password`)).send({});
    login = await api().post('/api/auth/login').send({ phone: '09175556666', password: reset.body.tempPassword });
    assert.equal(login.body.user.mustChangePassword, true);
    const demo = await api().post('/api/auth/login').send({ phone: '09170000002', password: 'staff123' });
    assert.equal(demo.body.user.mustChangePassword, false, 'existing accounts are not affected');
  });
});

describe('Back up data', () => {
  test('owner downloads a spreadsheet of the records; the date is remembered', async () => {
    assert.equal((await as(owner, api().get('/api/export/backup'))).body.lastBackupText, 'No backup yet');
    assert.equal((await as(staff, api().post('/api/export')).send({ report: 'backup' })).status, 403);
    const r = await as(owner, api().post('/api/export')).send({ report: 'backup' });
    assert.equal(r.status, 200, JSON.stringify(r.body));
    assert.equal(r.body.message, 'Backup ready');
    assert.match(r.body.fileName, /^mangao-backup-\d{4}-\d{2}-\d{2}\.xlsx$/);
    const f = await api().get(r.body.url).buffer(true).parse((res, cb) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => cb(null, Buffer.concat(chunks)));
    });
    assert.equal(f.status, 200);
    assert.equal(f.body.subarray(0, 2).toString(), 'PK', 'an .xlsx file');
    assert.notEqual((await as(owner, api().get('/api/export/backup'))).body.lastBackupText, 'No backup yet');
  });
});

describe('Peak day', { skip: !API_URL && 'Java server only' }, () => {
  test('100 orders in one hour: every order reaches the owner, staff and rider, and the server keeps up', async () => {
    await freshDb();
    owner = await loginAs('09170000001', 'owner123');
    staff = await loginAs('09170000002', 'staff123');
    who = await ids();
    await query("UPDATE orders SET status = 'Cancelled' WHERE status IN ('New','Processing','Out for Delivery')");
    await as(owner, api().put('/api/settings/tank-limit')).send({ tankLimit: 60 });
    const T = { owner: phoneToken('peak-owner'), staff: phoneToken('peak-staff'), rider: phoneToken('peak-rider') };
    await as(owner, api().post('/api/notifications/device')).send({ token: T.owner });
    await as(staff, api().post('/api/notifications/device')).send({ token: T.staff });
    await as(await loginAs('09170000003', 'rider123'), api().post('/api/notifications/device')).send({ token: T.rider });
    await clearPushes();

    const day = new Date(Date.now() + 8 * 3600e3).toISOString().slice(0, 10);
    const placed = [];
    const times = [];
    for (let i = 0; i < 100; i++) {
      const at = new Date(Date.parse(`${day}T09:00:00+08:00`) + i * 36e3); // one order every 36 seconds
      setNow(at);
      const guest = 'peakguest' + String(i).padStart(3, '0') + 'x'.repeat(10);
      const t0 = Date.now();
      const r = await api().post('/api/orders').set('X-Guest-Token', guest)
        .send({ type: 'Refill', quantity: 1, address: typed, name: `Customer ${i + 1}`, phone: '0917' + String(3000000 + i) });
      times.push(Date.now() - t0);
      assert.equal(r.status, 201, JSON.stringify(r.body));
      placed.push(r.body.order.id);
    }
    setNow(`${day}T10:00:00+08:00`);
    for (let k = 0; k < 100; k += 20) {
      const r = await as(owner, api().post('/api/admin/orders/accept')).send({ ids: placed.slice(k, k + 20), riderId: who.rider });
      assert.equal(r.status, 200, JSON.stringify(r.body));
    }
    const out = await as(staff, api().post('/api/work/out')).send({ ids: placed });
    assert.equal(out.status, 200, JSON.stringify(out.body));

    const count = async (user, type) => (await one(
      `SELECT COUNT(*) AS n FROM notifications WHERE user_id = ? AND notification_type = ? AND (order_id IS NULL OR order_id IN (${placed.join(',')}))`, [user, type])).n;
    assert.equal(await count(who.owner, 'New Order'), 100, 'owner: every new order');
    assert.equal(await count(who.staff, 'New Order'), 100, 'staff: every new order');
    assert.equal(await count(who.staff, 'To Do'), 5, 'staff: each accepted group');
    assert.equal(await count(who.rider, 'Assigned'), 5, 'rider: each accepted group');
    assert.equal(await count(who.rider, 'Deliveries Ready'), 1, 'rider: the batch going out');
    assert.equal(await count(who.owner, 'Tank'), 1, 'owner: tank alert once at 60');
    assert.equal(await count(who.staff, 'Refill Tank'), 1, 'staff: tank alert once at 60');

    const p = await pushes();
    const of = (tok) => p.filter((x) => x.token === tok);
    assert.equal(of(T.owner).filter((x) => x.type === 'New Order').length, 100);
    assert.equal(of(T.staff).length, 100 + 5 + 1);
    assert.equal(of(T.rider).length, 5 + 1);
    assert.ok(of(T.owner).every((x) => x.role === 'Owner') && of(T.staff).every((x) => x.role === 'Staff') && of(T.rider).every((x) => x.role === 'Rider'));

    const avg = times.reduce((a, b) => a + b, 0) / times.length;
    assert.ok(avg < 1000, `average order time ${avg} ms`);
    assert.ok(Math.max(...times) < 3000, `slowest order ${Math.max(...times)} ms`);
  });
});
