// Host controls panel + "host has left" overlay (member 7, Leen).
//
// How room.js uses this file:
//   1. In room.html add, anywhere inside <body>:
//        <div id="host-controls-root"></div>
//        <div id="host-left-root"></div>
//        <div id="host-announcer" class="visually-hidden" aria-live="polite"></div>
//        <link rel="stylesheet" href="css/host-controls.css">
//        <script src="js/host-controls.js"></script>
//   2. Once the page knows who the user is:
//        HostControls.init({ roomId, roomCode, me, getCsrfToken, spotifyConnectUrl });
//   3. Every time new room state arrives (page load or WebSocket update):
//        HostControls.render(state);
//   4. When drawing each queue row / member row, call
//        HostControls.decorateQueueRow(rowElement, entry);
//        HostControls.decorateMemberRow(rowElement, member);
//   5. On a "hostChanged" WebSocket event: HostControls.announceNewHost(displayName);
//
// PROPOSED state shape (agree on field names with Connor / Ruth / Justine):
//   state = {
//     status: "ACTIVE" | "PAUSED_NO_HOST" | "CLOSED",
//     hostUserId: 10, backupHostUserId: null, maxWaitMinutes: 20,
//     playback: { currentQueueId: 5, paused: false },
//     members: [{ membershipId, userId, displayName, spotifyEligible }]
//   }
//   me = { userId: 10 (null for guests), spotifyConnected: true }

const HostControls = (() => {
  let ctx = null;
  let state = null;
  let busy = false;
  let panel, overlay;

  function init(options) {
    ctx = options;
    panel = buildPanel();
    overlay = buildOverlay();
    document.getElementById("host-controls-root").appendChild(panel.root);
    document.getElementById("host-left-root").appendChild(overlay.root);
  }

  function isHost() {
    return state && ctx.me.userId != null && ctx.me.userId === state.hostUserId;
  }

  // ---------------------------------------------------------------- server calls

  async function call(method, path, body) {
    const headers = { "X-CSRF-Token": ctx.getCsrfToken() };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const res = await fetch(`api/host/${ctx.roomId}/${path}`, {
      method,
      headers,
      credentials: "same-origin",
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (res.status === 204) return null;
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.message || "Something went wrong. Please try again.");
    return data;
  }

  // Runs one action at a time so double-clicks can't send two requests.
  async function run(button, action) {
    if (busy) return;
    busy = true;
    if (button) button.disabled = true;
    showError("");
    try {
      await action();
    } catch (err) {
      showError(err.message);
    } finally {
      busy = false;
      if (button) button.disabled = false;
      if (state) render(state);
    }
  }

  // ---------------------------------------------------------------- host panel

  function el(tag, attrs = {}, text) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, v);
    if (text !== undefined) node.textContent = text; // textContent, never innerHTML (names are user input)
    return node;
  }

  function buildPanel() {
    const root = el("section", { class: "host-panel", "aria-label": "Host controls" });
    root.hidden = true;
    root.appendChild(el("h2", {}, "Host controls"));

    const playback = el("div", { class: "host-row" });
    const playPause = el("button", { type: "button", class: "host-btn primary" }, "Pause");
    const skip = el("button", { type: "button", class: "host-btn" }, "Skip");
    playback.append(playPause, skip);

    const waitRow = el("div", { class: "host-row" });
    const waitLabel = el("label", { for: "host-max-wait" }, "Max wait (minutes)");
    const waitInput = el("input", { id: "host-max-wait", type: "number", min: "1", max: "180", step: "1" });
    const waitSave = el("button", { type: "button", class: "host-btn" }, "Save");
    waitRow.append(waitLabel, waitInput, waitSave);

    const backupRow = el("div", { class: "host-row" });
    const backupLabel = el("label", { for: "host-backup" }, "Backup host");
    const backupSelect = el("select", { id: "host-backup" });
    backupRow.append(backupLabel, backupSelect);

    const error = el("p", { class: "host-error", role: "alert" });
    root.append(playback, waitRow, backupRow, error);

    playPause.addEventListener("click", () =>
      run(playPause, () => (playPause.dataset.action === "pause" ? call("POST", "pause") : call("POST", "resume")))
    );
    skip.addEventListener("click", () =>
      run(skip, () => call("POST", "skip", { queueId: state.playback.currentQueueId }))
    );
    waitSave.addEventListener("click", () =>
      run(waitSave, () => call("PATCH", "settings", { maxWaitMinutes: Number(waitInput.value) }))
    );
    backupSelect.addEventListener("change", () =>
      run(null, () => call("PUT", "backup", { userId: backupSelect.value ? Number(backupSelect.value) : null }))
    );

    return { root, playPause, skip, waitInput, backupSelect, error };
  }

  function showError(message) {
    if (panel) panel.error.textContent = message;
    if (overlay) overlay.error.textContent = message;
  }

  // ---------------------------------------------------------------- host-left overlay

  function buildOverlay() {
    const root = el("div", { class: "host-left-overlay", role: "dialog", "aria-modal": "true",
      "aria-labelledby": "host-left-title" });
    root.hidden = true;
    const box = el("div", { class: "host-left-box" });
    const title = el("h2", { id: "host-left-title" }, "The host has left. Playback is paused.");
    const note = el("p", {}, "The queue is saved. Someone with Spotify Premium can take over.");
    const claim = el("button", { type: "button", class: "host-btn primary" }, "Become Host");
    const login = el("a", { class: "host-btn primary" }, "Log in to host");
    const error = el("p", { class: "host-error", role: "alert" });
    box.append(title, note, claim, login, error);
    root.appendChild(box);

    claim.addEventListener("click", () => {
      if (!ctx.me.spotifyConnected) {
        // Tali's SpotifyAuthServlet sends them back here after connecting.
        window.location.href = ctx.spotifyConnectUrl;
        return;
      }
      run(claim, () => call("POST", "claim"));
    });

    return { root, claim, login, error };
  }

  // ---------------------------------------------------------------- render

  function render(newState) {
    state = newState;
    if (!ctx || !state) return;

    // Host panel: hidden (not grayed out) for everyone except the host (Black Box 35).
    panel.root.hidden = !isHost() || state.status !== "ACTIVE";
    if (!panel.root.hidden) {
      const playing = state.playback && state.playback.currentQueueId != null;
      const paused = !playing || state.playback.paused;
      panel.playPause.textContent = paused ? (playing ? "Resume" : "Play") : "Pause";
      panel.playPause.dataset.action = paused ? "resume" : "pause";
      panel.skip.disabled = busy || !playing;
      if (document.activeElement !== panel.waitInput) panel.waitInput.value = state.maxWaitMinutes;
      fillBackupOptions();
    }

    // Overlay when the room has no host (Black Box 39).
    overlay.root.hidden = state.status !== "PAUSED_NO_HOST";
    if (!overlay.root.hidden) {
      const loggedIn = ctx.me.userId != null;
      overlay.claim.hidden = !loggedIn;
      overlay.login.hidden = loggedIn;
      overlay.login.href = UpNext.loginLink(ctx.roomCode);
    }
  }

  function fillBackupOptions() {
    const select = panel.backupSelect;
    if (document.activeElement === select) return; // don't rebuild while the host is choosing
    select.replaceChildren(el("option", { value: "" }, "No backup"));
    // Only logged-in members with Spotify Premium can be backup (Black Box 37).
    for (const m of state.members || []) {
      if (m.userId == null || m.userId === state.hostUserId || !m.spotifyEligible) continue;
      const option = el("option", { value: String(m.userId) }, m.displayName);
      if (m.userId === state.backupHostUserId) option.selected = true;
      select.appendChild(option);
    }
  }

  // Adds a Remove button to a queued song row (host only).
  function decorateQueueRow(row, entry) {
    if (!isHost() || state.status !== "ACTIVE" || entry.playbackStatus === "PLAYING") return;
    const btn = el("button", { type: "button", class: "host-btn small danger",
      "aria-label": `Remove ${entry.title || "song"} from queue` }, "Remove");
    btn.addEventListener("click", () => run(btn, () => call("DELETE", `queue/${entry.queueId}`)));
    row.appendChild(btn);
  }

  function decorateMemberRow(row, member) {
    if (!isHost() || state.status !== "ACTIVE" || member.userId === state.hostUserId) return;
    const actions = el("div", { class: "actions member-actions" });
    if (member.userId != null) {
      const transfer = el("button", { type: "button", class: "host-btn small",
        "aria-label": `Make ${member.displayName} the host` }, "Make host");
      transfer.addEventListener("click", () => {
        if (!window.confirm(`Transfer hosting to ${member.displayName}?`)) return;
        run(transfer, async () => {
          await UpNext.api(`api/rooms/${ctx.roomId}/host/transfer`, "POST",
            { memberId: member.membershipId });
          await ctx.refreshRoom();
        });
      });
      actions.append(transfer);
    }
    const btn = el("button", { type: "button", class: "host-btn small danger",
      "aria-label": `Remove ${member.displayName} from the room` }, "Remove");
    btn.addEventListener("click", () => {
      if (!window.confirm(`Remove ${member.displayName} from the room?`)) return;
      run(btn, () => call("DELETE", `members/${member.membershipId}`));
    });
    actions.append(btn);
    row.appendChild(actions);
  }

  function announceNewHost(displayName) {
    const live = document.getElementById("host-announcer");
    if (live) live.textContent = `${displayName} is now the host.`;
  }

  return { init, render, decorateQueueRow, decorateMemberRow, announceNewHost };
})();
