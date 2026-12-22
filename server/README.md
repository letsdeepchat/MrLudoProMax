# Ludo Ultra room relay

A small Node server that lets phones find each other by room code. It keeps rooms in memory, picks a
host, and forwards JSON messages (lobby, dice, moves, call set-up). It stores nothing on disk and never
receives voice: audio goes from phone to phone, or through your TURN server.

## Run it

```bash
npm ci
npm test
npm start          # listens on port 8080; health check at /health
```

Run **one** instance. Rooms live in that process, so two instances behind a load balancer would split a
room, and a restart ends the server's copy of every room (phones reconnect and rebuild it).

## Put it online

Any host that runs a Docker container or Node 20+ and offers HTTPS works. With Render:

1. Merge this branch, then in Render choose **New > Blueprint** and pick this repository. It reads `render.yaml`.
2. When the service is live, copy its address and change `https://` to `wss://`, e.g. `wss://your-relay.onrender.com`.
3. Give the address to the app: set `LUDO_ROOM_SERVER_URL` when building (see the main README), or type it
   once in the app when it asks for the server address.

Render's free plan puts an idle service to sleep, and the first join after that waits while it wakes up.
The app allows for this and says it can take up to a minute.

## Limits

10 people per room. A host who drops for 10 seconds is replaced; anyone who drops for 60 seconds loses
their place. Room codes are not passwords: anybody who knows or guesses a code can join while there is
space, so use an unusual code (or let the app make one up) when that matters.
