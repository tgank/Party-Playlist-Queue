"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

// A small DOM fixture tests this module's behavior without a browser dependency.
let document;
class Element {
  constructor(tag = "div") {
    this.tag = tag; this.dataset = {}; this.children = []; this.attributes = {};
    this.listeners = {}; this.disabled = false; this.textContent = "";
  }
  append(...nodes) {
    for (const node of nodes) {
      if (typeof node === "string") this.textContent += node;
      else if (node.tag === "fragment") this.append(...node.children);
      else this.children.push(node);
    }
  }
  replaceChildren(...nodes) { this.children = []; this.append(...nodes); }
  setAttribute(name, value) { this.attributes[name] = value; }
  addEventListener(name, callback) { this.listeners[name] = callback; }
  contains(node) { return node === this || this.children.some(child => child.contains(node)); }
  querySelectorAll() {
    return this.children.flatMap(child => [
      ...(child.dataset.queueVote ? [child] : []), ...child.querySelectorAll()
    ]);
  }
  focus() { document.activeElement = this; }
}
document = { activeElement: new Element("body"), createElement: tag => new Element(tag),
  createDocumentFragment: () => new Element("fragment") };
const own = { queueId: 1, title: "<img src=x onerror=alert(1)>", artist: "A", addedByName: "<script>",
  addedAt: "2026-12-01T21:25:30Z",
  voteCount: 0, ownSong: true, upvoted: false, overdue: false };
let state = { roomId: 7, queue: [own, { ...own, queueId: 2, title: "Other song", ownSong: false }] };
const requests = [];
let blockRead;
let releaseRead;
const fetchImpl = async (url, options) => {
  requests.push({ url, ...options });
  if (options.method === "GET") {
    const copy = JSON.parse(JSON.stringify(state));
    if (blockRead) { blockRead = false; await new Promise(resolve => { releaseRead = resolve; }); }
    return { ok: true, json: async () => copy };
  }
  if (options.method === "PUT") {
    const target = JSON.parse(options.body).upvoted;
    state.queue[1] = { ...state.queue[1], upvoted: target, voteCount: target ? 1 : 0 };
    return { ok: true, json: async () => ({ outcome: target ? "UPVOTED" : "VOTE_REMOVED", state }) };
  }
  return { ok: true, json: async () => ({ outcome: "DUPLICATE_UPVOTED", state }) };
};
const window = { fetch: fetchImpl, setInterval, clearInterval };
vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../src/main/webapp/js/room.js"), "utf8"),
  { window, document, console });

(async () => {
  const container = new Element("ol"), announcement = new Element("p");
  const ui = window.PartyQueue.createQueueUI({ roomId: 7, contextPath: "/PartyPlaylistQueue",
    csrfToken: "test-token", container, announcement, fetchImpl, pollMs: 0 });
  await ui.refresh();
  assert.equal(requests[0].url, "/PartyPlaylistQueue/api/rooms/7/queue");
  let buttons = container.querySelectorAll();
  assert.equal(buttons[0].disabled, true);
  assert.equal(buttons[1].disabled, false);
  assert.equal(container.children[0].children[0].children[0].textContent,
    "1. <img src=x onerror=alert(1)>");
  const time = container.children[0].children[0].children[2].children[0];
  assert.equal(time.tag, "time");
  assert.equal(time.attributes.datetime, own.addedAt);
  assert.equal(time.textContent, new Intl.DateTimeFormat(undefined,
    { dateStyle: "medium", timeStyle: "short" }).format(new Date(own.addedAt)));
  const beforeSelf = requests.length;
  await ui.vote(1);
  assert.equal(requests.length, beforeSelf);
  buttons[1].focus();
  await ui.vote(2);
  const put = requests.find(request => request.method === "PUT");
  assert.equal(JSON.parse(put.body).upvoted, true);
  assert.equal(put.headers["X-CSRF-Token"], "test-token");
  assert.equal(put.credentials, "same-origin");
  assert.equal(container.querySelectorAll()[1].attributes["aria-pressed"], "true");
  assert.equal(document.activeElement.dataset.queueVote, "2");
  await ui.vote(2);
  assert.equal(container.querySelectorAll()[1].attributes["aria-pressed"], "false");
  await ui.addSong("0123456789012345678901");
  assert.match(announcement.textContent, /already queued/);
  assert.equal(JSON.parse(requests.find(request => request.method === "POST").body).spotifyTrackId,
    "0123456789012345678901");

  // A second WebSocket notification while a GET is in flight must force another GET.
  blockRead = true;
  const first = ui.refresh();
  state.queue[1] = { ...state.queue[1], voteCount: 8 };
  await ui.onQueueUpdated();
  releaseRead();
  await first;
  assert.match(container.querySelectorAll()[1].textContent, /8$/);

  const missingToken = window.PartyQueue.createQueueUI({ roomId: 7,
    container: new Element("ol"), announcement: new Element("p"), fetchImpl, pollMs: 0 });
  await missingToken.refresh();
  await assert.rejects(missingToken.addSong("track"), /CSRF/);
  missingToken.destroy();
  ui.destroy();
  const beforeDestroy = requests.length;
  await ui.onQueueUpdated();
  assert.equal(requests.length, beforeDestroy);
  console.log("PASS: queue UI requests, self-vote controls, safe text, focus, vote state, stale reads, CSRF, teardown");
})().catch(error => { console.error(error); process.exitCode = 1; });
