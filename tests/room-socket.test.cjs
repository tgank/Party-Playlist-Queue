"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const sockets = [];
const retries = [];
const window = {
  location: { origin: "https://party.test" }, clearInterval() {}, clearTimeout() {},
  setTimeout(fn, ms) { retries.push({ fn, ms }); return retries.length; },
  WebSocket: class {
    constructor(url) { this.url = url.href; sockets.push(this); }
    close() { this.closed = true; }
  }
};
const element = () => ({ append() {}, querySelectorAll() { return []; },
  replaceChildren() {}, contains() { return false; } });
const document = { createElement: element, createDocumentFragment: element };
vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../src/main/webapp/js/room.js"), "utf8"),
  { window, URL, document });
const seen = [];
const nowPlaying = {};
const announcement = {};
const ui = window.PartyQueue.createQueueUI({
  roomId: 9, contextPath: "/PartyPlaylistQueue", container: element(), announcement, nowPlaying,
  fetchImpl: () => new Promise(() => {}), pollMs: 0, onRoomState: state => seen.push(state.version)
});
ui.start();
assert.equal(sockets[0].url, "wss://party.test/PartyPlaylistQueue/ws/rooms/9");
const send = (socket, version, type = "queueUpdated") => socket.onmessage({ data: JSON.stringify({
  roomId: 9, version, type, queue: [], currentSong: { title: "One", artist: "Artist" }
}) });
send(sockets[0], 3);
send(sockets[0], 2);
assert.deepEqual(seen, [3]);
assert.equal(nowPlaying.textContent, "One — Artist");
sockets[0].onclose({ code: 1006 });
assert.equal(retries[0].ms, 500);
retries.shift().fn();
send(sockets[0], 5);
send(sockets[1], 9, "roomState");
send(sockets[1], 10, "roomClosed");
sockets[1].onclose({ code: 1000 });
assert.deepEqual(seen, [3, 9, 10]);
assert.equal(retries.length, 0);
assert.equal(announcement.textContent, "This room has closed.");
assert.ok(sockets[1].closed);
console.log("PASS: room URL, full snapshots, reconnect, stale messages, room closure");
