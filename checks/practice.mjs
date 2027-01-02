// Practice data for the pictures: two weeks of shifts, and sales on the same days.
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
const api = "http://localhost:8080/api/v1";
const password = process.env.SEED_PASSWORD;
const H = { "X-Tenant": "demo", "Content-Type": "application/json" };
const sql = (text) =>
  execFileSync("docker", [...process.env.PSQL.split(" "), "-v", "ON_ERROR_STOP=1", "-Atc", text], { cwd: process.env.BACKEND }).toString().trim();
let jar = {};
async function call(method, path, body, headers = {}) {
  const answer = await fetch(api + path, {
    method,
    headers: { ...H, ...headers, Cookie: Object.entries(jar).map(([k, v]) => `${k}=${v}`).join("; ") },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  for (const one of answer.headers.getSetCookie()) {
    const [pair] = one.split(";");
    const at = pair.indexOf("=");
    jar[pair.slice(0, at)] = pair.slice(at + 1);
  }
  const text = await answer.text();
  if (!answer.ok) throw new Error(`${method} ${path}: ${answer.status} ${text.slice(0, 500)}`);
  return text ? JSON.parse(text) : undefined;
}
// A second restaurant, to compare with.
sql(`insert into locations select (jsonb_populate_record(l, jsonb_build_object('id', gen_random_uuid(), 'slug', 'riverside', 'name', 'Riverside'))).* from locations l where slug = 'main' and not exists (select 1 from locations where slug = 'riverside')`);
const other = sql("select id from locations where slug = 'riverside'");
sql(`insert into user_locations (id, tenant_id, user_id, location_id) select gen_random_uuid(), u.tenant_id, u.id, '${other}' from users u where u.email in ('priya@demo.example') on conflict do nothing`);

await call("GET", "/auth/csrf");
const csrf = () => ({ "X-XSRF-TOKEN": jar["__Host-XSRF-TOKEN"] ?? jar["XSRF-TOKEN"] });
const { accessToken } = await call("POST", "/auth/login", { email: "owner@demo.example", password }, csrf());
const own = { Authorization: `Bearer ${accessToken}` };
const get = (path) => call("GET", path, undefined, own);
const [place] = (await get("/locations")).content;

const team = Object.fromEntries((await get("/admin/users?size=50")).content.map((one) => [one.name, one.id]));
// Chicago is six hours behind in December.
const at = (day, time, plus = 0) => new Date(Date.parse(`2026-12-${day}T${time}:00-06:00`) + plus * 86_400_000).toISOString();
const shift = (name, day, from, to, where = place.id) =>
  call("POST", `/admin/locations/${where}/time-entries`, { userId: team[name], times: { clockedInAt: at(day, from), clockedOutAt: at(day, to, to < from ? 1 : 0), breaks: [] }, reason: "From the paper sheet" }, own);
for (const day of [14, 15, 16, 17, 18, 21, 22, 23, 24, 26]) await shift("Maya Rai", day, "09:30", "18:30");
for (const day of [15, 17, 18, 19, 22, 23, 26, 27]) await shift("Dev Shah", day, "16:00", "23:30");
await shift("Dev Shah", 20, "19:00", "01:15");
for (const day of [16, 19, 23, 26]) await shift("Priya Lama", day, "11:00", "16:00");
for (const day of [14, 16, 18, 21, 23]) await shift("Demo Manager", day, "08:00", "14:00");
for (const day of [15, 17, 22, 24]) await shift("Priya Lama", day, "10:00", "17:00", other);
// One that nobody ended.
await shift("Dev Shah", 24, "16:10", "20:00");
sql(`update time_entries set clocked_out_at = null, left_open = true where clocked_in_at = '${at(24, "16:10")}'`);

const dishes = Object.fromEntries((await get(`/locations/${place.id}/menu`)).categories.flatMap(({ items }) => items.map((one) => [one.name, one.id])));
/** An order to eat in, as if it was taken that day. */
async function sell(day, curries, pizzas, where = place.id) {
  const key = () => ({ ...own, "Idempotency-Key": crypto.randomUUID() });
  const order = await call("POST", `/locations/${place.id}/staff-orders`, { fulfillment: "FOR_HERE", lines: [{ itemId: dishes["Chicken Curry"], quantity: curries }, { itemId: dishes["Margherita Pizza"], quantity: pizzas }] }, key());
  sql(`update orders set placed_at = '${at(day, "18:10")}', location_id = '${where}' where id = '${order.id}'`);
}
for (const [day, curries, pizzas] of [[14, 24, 20], [15, 28, 26], [16, 22, 30], [17, 30, 31], [18, 42, 38], [19, 48, 41], [20, 36, 28], [21, 20, 22], [22, 27, 24], [23, 45, 40], [24, 31, 22], [26, 46, 44], [27, 35, 27]]) await sell(day, curries, pizzas);
for (const [day, curries, pizzas] of [[15, 18, 16], [17, 22, 20], [22, 17, 19], [24, 15, 12]]) await sell(day, curries, pizzas, other);
console.log("sales", sql("select count(*), sum(total) from orders"));
const rate = (name, startsOn, hourlyRate) => call("POST", `/admin/users/${team[name]}/pay-rates`, { startsOn, hourlyRate }, own);
await rate("Maya Rai", "2026-06-01", "16.00");
await rate("Maya Rai", "2026-12-21", "17.50");
await rate("Dev Shah", "2026-09-01", "15.25");
await rate("Demo Manager", "2026-01-01", "24.00");
await call("PUT", `/admin/users/${team["Maya Rai"]}/employee-number`, { employeeNumber: "1042" }, own);
const cost = await get(`/admin/locations/${place.id}/labor-cost?from=2026-12-16&to=2026-12-31&everyLocation=true`);
console.log(JSON.stringify(cost.total), cost.locations.length);

