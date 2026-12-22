// Ludo Ultra relay: room membership, host election and message forwarding over WebSocket.
// It holds no game rules and stores nothing on disk. Voice audio never passes through it: phones
// connect to each other with WebRTC and only exchange the connection handshake here.
import http from "node:http";
import { timingSafeEqual } from "node:crypto";
import { pathToFileURL } from "node:url";
import { WebSocketServer } from "ws";

const num = (name, fallback) => {
  const v = Number(process.env[name]);
  return Number.isFinite(v) && v > 0 ? v : fallback;
};

export const defaults = () => ({
  maxMembers: num("MAX_MEMBERS", 10), // audio mesh: every phone talks to every other phone
  maxRooms: num("MAX_ROOMS", 2000),
  hostGraceMs: num("HOST_GRACE_MS", 10_000), // silent host -> another phone takes over
  memberGraceMs: num("MEMBER_GRACE_MS", 60_000), // silent member -> removed from the room
  joinTimeoutMs: num("JOIN_TIMEOUT_MS", 10_000),
  heartbeatMs: num("HEARTBEAT_MS", 10_000),
  maxMessageBytes: 256 * 1024,
  maxMessagesPerSecond: num("MAX_MESSAGES_PER_SECOND", 240),
});

const CODE = /^[a-z0-9][a-z0-9_-]{2,23}$/;
const ID = /^[A-Za-z0-9_-]{8,64}$/;
const sameSecret = (a, b) => {
  const x = Buffer.from(a), y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
};

export function createRelay(options = {}) {
  const cfg = { ...defaults(), ...options };
  const rooms = new Map(); // code -> { proto, hostId, members: Map<id, member>, hostTimer }

  const server = http.createServer((req, res) => {
    // Health check for hosting platforms; exposes no room names.
    res.writeHead(req.url === "/health" || req.url === "/" ? 200 : 404, { "content-type": "text/plain" });
    res.end("ok\n");
  });
  const wss = new WebSocketServer({ server, maxPayload: cfg.maxMessageBytes });

  const send = (ws, msg) => { if (ws && ws.readyState === ws.OPEN) ws.send(JSON.stringify(msg)); };
  const fail = (ws, code) => { send(ws, { t: "error", code }); ws.close(4000, code); };
  const view = (room) => ({
    hostId: room.hostId,
    members: [...room.members.values()].map((m) => ({ id: m.id, name: m.name, session: m.session, connected: !!m.ws })),
  });
  const announce = (room) => {
    const msg = { t: "room", ...view(room) };
    for (const m of room.members.values()) send(m.ws, msg);
  };

  function electHost(room) {
    clearTimeout(room.hostTimer); room.hostTimer = undefined;
    // Longest-present connected member; keep the old host if nobody is connected.
    const next = [...room.members.values()].find((m) => m.ws) ?? room.members.get(room.hostId) ?? [...room.members.values()][0];
    room.hostId = next.id;
  }

  function remove(code, room, id) {
    const m = room.members.get(id);
    if (!m) return;
    clearTimeout(m.timer);
    room.members.delete(id);
    if (room.members.size === 0) { clearTimeout(room.hostTimer); rooms.delete(code); return; }
    if (room.hostId === id) electHost(room);
    announce(room);
  }

  function disconnected(code, room, member, ws) {
    if (member.ws !== ws || room.members.get(member.id) !== member) return; // replaced by a newer connection
    member.ws = null;
    member.timer = setTimeout(() => remove(code, room, member.id), cfg.memberGraceMs);
    if (room.hostId === member.id) {
      clearTimeout(room.hostTimer);
      room.hostTimer = setTimeout(() => {
        if (!room.members.get(room.hostId)?.ws) { electHost(room); announce(room); }
      }, cfg.hostGraceMs);
    }
    announce(room);
  }

  function join(ws, m) {
    const code = typeof m.room === "string" ? m.room.trim().toLowerCase() : "";
    const name = typeof m.name === "string" ? m.name.replace(/[\p{Cc}\p{Cf}]/gu, "").trim().slice(0, 24) : "";
    if (!CODE.test(code)) return fail(ws, "BAD_CODE");
    if (!name) return fail(ws, "BAD_NAME");
    if (!ID.test(m.id ?? "") || !ID.test(m.token ?? "") || !ID.test(m.session ?? "")) return fail(ws, "BAD_REQUEST");

    let room = rooms.get(code);
    const known = room?.members.get(m.id);
    if (known && !sameSecret(known.token, m.token)) return fail(ws, "BAD_REQUEST");
    if (room && room.proto !== m.proto) return fail(ws, "VERSION_MISMATCH");
    if (room && m.create && !known) return fail(ws, "ROOM_EXISTS");
    if (room && !known && room.members.size >= cfg.maxMembers) return fail(ws, "ROOM_FULL");
    if (!room) {
      if (rooms.size >= cfg.maxRooms) return fail(ws, "SERVER_BUSY");
      room = { proto: m.proto, hostId: m.id, members: new Map() };
      rooms.set(code, room);
    }
    const old = known?.ws;
    if (known) clearTimeout(known.timer);
    const member = known ?? { id: m.id, token: m.token };
    Object.assign(member, { name, session: m.session, ws, timer: undefined });
    room.members.set(member.id, member);
    if (old && old !== ws) fail(old, "REPLACED");
    if (room.hostId === member.id) { clearTimeout(room.hostTimer); room.hostTimer = undefined; }
    else if (!room.members.get(room.hostId)?.ws && ![...room.members.values()].some((x) => x.ws && x !== member)) electHost(room);
    send(ws, { t: "joined", id: member.id, ...view(room) });
    announce(room);
    return { code, room, member };
  }

  wss.on("connection", (ws) => {
    let seat = null;
    let windowStart = Date.now(), count = 0;
    ws.alive = true;
    const joinTimer = setTimeout(() => { if (!seat) fail(ws, "JOIN_TIMEOUT"); }, cfg.joinTimeoutMs);
    ws.on("pong", () => { ws.alive = true; });
    ws.on("error", () => ws.terminate());
    ws.on("close", () => { clearTimeout(joinTimer); if (seat) disconnected(seat.code, seat.room, seat.member, ws); });
    ws.on("message", (raw, binary) => {
      ws.alive = true;
      const now = Date.now();
      if (now - windowStart > 1000) { windowStart = now; count = 0; }
      if (++count > cfg.maxMessagesPerSecond) return fail(ws, "RATE_LIMITED");
      let m;
      try { m = binary ? null : JSON.parse(raw.toString()); } catch { m = null; }
      if (!m || typeof m !== "object") return fail(ws, "BAD_REQUEST");
      if (!seat) {
        if (m.t !== "join") return fail(ws, "BAD_REQUEST");
        seat = join(ws, m) ?? null;
        return;
      }
      if (seat.member.ws !== ws) return;
      if (m.t === "leave") {
        const { code, room, member } = seat;
        seat = null;
        remove(code, room, member.id);
        ws.close(1000);
      } else if (m.t === "send") {
        // The sender id is stamped here, so nobody can speak for another player.
        const out = { t: "msg", from: seat.member.id, data: m.data };
        if (typeof m.to === "string") send(seat.room.members.get(m.to)?.ws, out);
        else for (const x of seat.room.members.values()) if (x !== seat.member) send(x.ws, out);
      }
    });
  });

  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) {
      if (!ws.alive) { ws.terminate(); continue; }
      ws.alive = false;
      ws.ping();
    }
  }, cfg.heartbeatMs);

  return {
    listen: (port = 0, host) => new Promise((ok) => server.listen(port, host, () => ok(server.address().port))),
    close: () => new Promise((ok) => {
      clearInterval(heartbeat);
      for (const r of rooms.values()) { clearTimeout(r.hostTimer); for (const m of r.members.values()) clearTimeout(m.timer); }
      rooms.clear();
      for (const ws of wss.clients) ws.terminate();
      wss.close(() => server.close(() => ok()));
    }),
    rooms,
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const relay = createRelay();
  const port = await relay.listen(process.env.PORT === undefined ? 8080 : Number(process.env.PORT));
  console.log(`relay listening on ${port}`);
  for (const s of ["SIGINT", "SIGTERM"]) process.on(s, () => relay.close().then(() => process.exit(0)));
}
