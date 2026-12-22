import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import WebSocket from "ws";
import { createRelay } from "./server.js";

let relay, url, open;
const start = async (options) => {
  relay = createRelay({ hostGraceMs: 80, memberGraceMs: 200, ...options });
  url = `ws://127.0.0.1:${await relay.listen(0, "127.0.0.1")}`;
};
beforeEach(async () => { open = []; await start(); });
afterEach(async () => { open.forEach((c) => c.ws.terminate()); await relay.close(); });

const pad = (s) => `${s}-000000000`.slice(0, 12);
async function client(name, extra = {}) {
  const ws = new WebSocket(url);
  const inbox = [], waiters = [];
  ws.on("message", (d) => {
    inbox.push(JSON.parse(d));
    for (const w of [...waiters]) w();
  });
  await new Promise((ok, no) => { ws.on("open", ok); ws.on("error", no); });
  const c = {
    ws, inbox, id: pad(name),
    say: (m) => ws.send(JSON.stringify(m)),
    next: (pred) => new Promise((ok, no) => {
      const t = setTimeout(() => no(new Error(`${name}: timed out; saw ${JSON.stringify(inbox)}`)), 2000);
      const check = () => {
        const i = inbox.findIndex(pred);
        if (i < 0) return;
        clearTimeout(t); waiters.splice(waiters.indexOf(check), 1);
        ok(inbox.splice(0, i + 1).at(-1));
      };
      waiters.push(check); check();
    }),
  };
  c.say({ t: "join", proto: 1, room: "friends", name, id: c.id, token: pad(`tok${name}`), session: pad(`ses${name}`), ...extra });
  open.push(c);
  return c;
}
const joined = (m) => m.t === "joined";
const error = (code) => (m) => m.t === "error" && m.code === code;

test("eight friends share a room and messages carry the real sender", async () => {
  const all = [];
  for (let i = 0; i < 8; i++) { const c = await client(`p${i}`); await c.next(joined); all.push(c); }
  const view = await all[0].next((m) => m.t === "room" && m.members.length === 8);
  assert.equal(view.hostId, all[0].id);
  all[3].say({ t: "send", from: "someone-else", data: { hi: 1 } });
  for (const c of all) if (c !== all[3]) assert.equal((await c.next((m) => m.t === "msg")).from, all[3].id);
  all[1].say({ t: "send", to: all[2].id, data: { secret: 1 } });
  assert.deepEqual((await all[2].next((m) => m.t === "msg")).data, { secret: 1 });
  assert.ok(!all[4].inbox.some((m) => m.t === "msg"));
});

test("typed errors: full, exists, bad code, bad name, version, stolen id", async () => {
  await relay.close(); await start({ maxMembers: 2 });
  const a = await client("a"); await a.next(joined);
  await (await client("x", { create: true })).next(error("ROOM_EXISTS"));
  await (await client("v", { proto: 2 })).next(error("VERSION_MISMATCH"));
  await (await client("a", { token: pad("wrong") })).next(error("BAD_REQUEST"));
  await (await client("b")).next(joined);
  await (await client("c")).next(error("ROOM_FULL"));
  await (await client("d", { room: "no spaces!" })).next(error("BAD_CODE"));
  await (await client("e", { name: " \u0000 " })).next(error("BAD_NAME"));
});

test("a dropped host resumes inside the grace period, otherwise another member takes over", async () => {
  const a = await client("a"); await a.next(joined);
  const b = await client("b"); await b.next(joined);
  a.ws.terminate();
  await b.next((m) => m.t === "room" && m.members.some((x) => x.id === a.id && !x.connected));
  const again = await client("a");
  assert.equal((await again.next(joined)).hostId, a.id);
  await b.next((m) => m.t === "room" && m.members.every((x) => x.connected));
  again.ws.terminate();
  assert.equal((await b.next((m) => m.t === "room" && m.hostId === b.id)).members.length, 2);
  assert.equal((await b.next((m) => m.t === "room" && m.members.length === 1)).hostId, b.id);
});

test("leaving hands over at once and the last one out closes the room", async () => {
  const a = await client("a"); await a.next(joined);
  const b = await client("b"); await b.next(joined);
  a.say({ t: "leave" });
  assert.equal((await b.next((m) => m.t === "room" && m.members.length === 1)).hostId, b.id);
  b.say({ t: "leave" });
  await new Promise((ok) => b.ws.on("close", ok));
  assert.equal(relay.rooms.size, 0);
});

test("floods are cut off", async () => {
  await relay.close(); await start({ maxMessagesPerSecond: 20 });
  const a = await client("a"); await a.next(joined);
  for (let i = 0; i < 40; i++) a.say({ t: "send", data: i });
  await a.next(error("RATE_LIMITED"));
});
