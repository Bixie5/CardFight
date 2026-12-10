'use strict';
/**
 * CardFight relay: pairs two WebSocket connections that name the same room and link,
 * then pipes bytes between them. It never stores or inspects anything.
 *
 *   wss://<host>/pipe?room=<secret>&link=<up|down|game>&side=<a|b|l>
 *
 *   link "up"   : phone B (b)  <-> laptop (l)     B's photos to the laptop
 *   link "down" : laptop (l)   <-> phone A (a)    laptop forwards photos to A
 *   link "game" : phone A (a)  <-> phone B (b)    the game
 *
 * Whoever arrives first waits; when the other side shows up both get a "paired"
 * text message and from then on every byte is passed straight through.
 */
const http = require('http');
const { WebSocketServer, WebSocket, createWebSocketStream } = require('ws');

const PORT = process.env.PORT || 8080;
const PAIRS = { up: ['b', 'l'], down: ['l', 'a'], game: ['a', 'b'] };
const MAX_WAITING = 200;
const PING_MS = 25000;
const MAX_MISSED = 3;

const waiting = new Map();   // "room|link|side" -> ws

const server = http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'text/plain' });
  res.end('CardFight relay ok\n');
});

const wss = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 8 * 1024 * 1024 });

server.on('upgrade', (req, socket, head) => {
  let u;
  try { u = new URL(req.url, 'http://relay'); } catch (_) { socket.destroy(); return; }
  const room = u.searchParams.get('room') || '';
  const link = u.searchParams.get('link') || '';
  const side = u.searchParams.get('side') || '';
  const sides = PAIRS[link];
  if (u.pathname !== '/pipe' || room.length < 12 || room.length > 128 || !sides || !sides.includes(side)) {
    socket.write('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
    socket.destroy();
    return;
  }
  wss.handleUpgrade(req, socket, head, (ws) => join(ws, room, link, side));
});

function join(ws, room, link, side) {
  ws.missed = 0;
  ws.on('pong', () => { ws.missed = 0; });
  ws.on('error', () => {});

  const mine = `${room}|${link}|${side}`;
  const otherSide = PAIRS[link].find((s) => s !== side);
  const theirs = `${room}|${link}|${otherSide}`;

  const stale = waiting.get(mine);                    // same side reconnecting: newest wins
  if (stale) { waiting.delete(mine); stale.terminate(); }

  const peer = waiting.get(theirs);
  if (peer && peer.readyState === WebSocket.OPEN) {
    waiting.delete(theirs);
    pair(peer, ws, link);
    return;
  }
  if (waiting.size >= MAX_WAITING) { ws.close(1013, 'busy'); return; }
  waiting.set(mine, ws);
  ws.on('close', () => { if (waiting.get(mine) === ws) waiting.delete(mine); });
}

function pair(a, b, link) {
  a.send('paired');
  b.send('paired');
  const sa = createWebSocketStream(a);
  const sb = createWebSocketStream(b);
  let over = false;
  const kill = () => {
    if (over) return;
    over = true;
    a.terminate(); b.terminate(); sa.destroy(); sb.destroy();
  };
  sa.on('error', kill);
  sb.on('error', kill);
  // When one side closes normally the pipe ends the other side after flushing what is left.
  const guard = () => setTimeout(kill, 10000).unref();
  a.on('close', guard);
  b.on('close', guard);
  sa.pipe(sb);
  sb.pipe(sa);
  console.log(new Date().toISOString(), 'paired', link);
}

// Drop connections whose other end has silently vanished (phone left coverage, laptop slept).
setInterval(() => {
  for (const ws of wss.clients) {
    if (ws.missed >= MAX_MISSED) { ws.terminate(); continue; }
    ws.missed++;
    try { ws.ping(); } catch (_) {}
  }
}, PING_MS).unref();

server.listen(PORT, () => console.log('CardFight relay listening on', PORT));
process.on('SIGTERM', () => { server.close(); process.exit(0); });
