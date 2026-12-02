(function (global) {
  "use strict";

  const addedAtFormat = new Intl.DateTimeFormat(undefined, {
    dateStyle: "medium", timeStyle: "short"
  });

  function createQueueUI({ roomId, contextPath = "", csrfToken, container,
    announcement, onRoomState = () => {}, onAccessEnded = () => {},
    canReorder = () => false, resetOrderButton,
    decorateRow = () => {}, nowPlaying, fetchImpl = global.fetch.bind(global), pollMs = 30000 }) {
    if (!Number.isSafeInteger(roomId) || roomId <= 0 || !container || !announcement) {
      throw new Error("Queue UI needs a valid roomId, container, and announcement element.");
    }
    let entries = [];
    let destroyed = false;
    let refreshing = false;
    let dirty = false;
    let started = false;
    let pendingWrites = 0;
    let generation = 0;
    const pendingVotes = new Set();
    const pendingAdds = new Set();
    let timer;
    let socket;
    let reconnectTimer;
    let retryDelay = 500;
    let lastVersion = -1;
    let terminal = false;
    let moving = false;
    let draggedEntry = null;
    const base = `${contextPath.replace(/\/$/, "")}/api/rooms/${roomId}/queue`;

    function say(message) { if (!destroyed) announcement.textContent = message; }

    async function request(url, method = "GET", body) {
      const headers = { Accept: "application/json" };
      if (method !== "GET") {
        const token = typeof csrfToken === "function" ? csrfToken() : csrfToken;
        if (!token) throw new Error("Your session is missing its CSRF token. Reload the room.");
        headers["X-CSRF-Token"] = token;
        headers["Content-Type"] = "application/json";
      }
      const response = await fetchImpl(url, { method, headers, credentials: "same-origin",
        cache: "no-store", ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
      let data;
      try { data = await response.json(); } catch (_) { data = null; }
      if (!response.ok) {
        throw new Error(data?.message || `Queue request failed (${response.status}).`);
      }
      if (!data) throw new Error("The server returned an empty queue response.");
      return data;
    }

    function render(snapshot) {
      if (destroyed) return;
      if (snapshot.roomId !== roomId || !Array.isArray(snapshot.queue)) {
        throw new Error("Unexpected queue response. Check the queue API integration.");
      }
      const focused = document.activeElement;
      const focusedId = container.contains(focused) ? focused.dataset.queueVote : null;
      const focusedMove = container.contains(focused) ? focused.dataset.queueMove : null;
      entries = snapshot.queue;
      if (resetOrderButton) {
        resetOrderButton.hidden = !canReorder() || !entries.some(entry => entry.hostOrdered);
        resetOrderButton.disabled = moving;
      }
      const fragment = document.createDocumentFragment();
      if (!entries.length) {
        const empty = document.createElement("li");
        empty.textContent = "Add a song to get the party started.";
        fragment.append(empty);
      }
      entries.forEach((entry, index) => {
        const row = document.createElement("li");
        row.className = `queue-row${entry.upvoted ? " is-upvoted" : ""}`;
        const details = document.createElement("div");
        details.className = "queue-details";
        const title = document.createElement("strong");
        // textContent protects song titles, artist names, and display names from HTML injection.
        title.textContent = `${index + 1}. ${entry.title}`;
        const artist = document.createElement("span");
        artist.textContent = entry.artist;
        const byline = document.createElement("small");
        byline.textContent = `Added by ${entry.addedByName}`;
        if (entry.addedAt && Number.isFinite(Date.parse(entry.addedAt))) {
          const time = document.createElement("time");
          time.setAttribute("datetime", entry.addedAt);
          time.textContent = addedAtFormat.format(new Date(entry.addedAt));
          byline.append(" · ", time);
        }
        if (entry.overdue) byline.append(" · Maximum wait reached");
        details.append(title, artist, byline);
        const button = document.createElement("button");
        button.type = "button";
        button.dataset.queueVote = String(entry.queueId);
        button.setAttribute("aria-pressed", String(entry.upvoted));
        button.setAttribute("aria-label", entry.ownSong
          ? `${entry.title}: you cannot upvote your own song`
          : `${entry.upvoted ? "Remove upvote from" : "Upvote"} ${entry.title}; ${entry.voteCount} votes`);
        button.disabled = Boolean(entry.ownSong) || pendingVotes.has(entry.queueId);
        button.textContent = `${entry.ownSong ? "Your song" : entry.upvoted ? "Voted" : "Upvote"} · ${entry.voteCount}`;
        button.addEventListener("click", () => { void vote(entry.queueId); });
        row.append(details, button);
        decorateRow(row, entry);
        if (canReorder() && entries.length > 1) addReorderControls(row, entry, index);
        fragment.append(row);
      });
      container.replaceChildren(fragment);
      // Reordering should preserve keyboard focus. Disabled buttons cannot receive focus.
      if (focusedId) {
        const replacement = [...container.querySelectorAll("[data-queue-vote]")]
          .find(button => button.dataset.queueVote === focusedId && !button.disabled);
        if (replacement) replacement.focus({ preventScroll: true });
      }
      if (focusedMove) {
        const controls = [...container.querySelectorAll("[data-queue-move]")];
        const otherDirection = focusedMove.endsWith("-up") ? "-down" : "-up";
        const alternate = focusedMove.slice(0, focusedMove.lastIndexOf("-")) + otherDirection;
        const replacement = controls.find(button => button.dataset.queueMove === focusedMove && !button.disabled)
          || controls.find(button => button.dataset.queueMove === alternate && !button.disabled);
        replacement?.focus({ preventScroll: true });
      }
    }

    function addReorderControls(row, entry, index) {
      const controls = document.createElement("div");
      controls.className = "queue-reorder";
      const handle = document.createElement("span");
      handle.className = "queue-drag-handle";
      handle.textContent = "⋮⋮";
      handle.title = "Drag to move " + entry.title;
      handle.setAttribute("aria-hidden", "true");
      handle.draggable = !moving;
      handle.addEventListener("dragstart", event => {
        draggedEntry = entry;
        event.dataTransfer.effectAllowed = "move";
        event.dataTransfer.setData("text/plain", String(entry.queueId));
      });
      handle.addEventListener("dragend", () => { draggedEntry = null; });
      function canDrop() {
        return draggedEntry && draggedEntry.queueId !== entry.queueId && draggedEntry.overdue === entry.overdue;
      }
      row.addEventListener("dragover", event => {
        if (!canDrop()) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = "move";
        row.classList.add("queue-drop-target");
      });
      row.addEventListener("dragleave", event => {
        if (!row.contains(event.relatedTarget)) row.classList.remove("queue-drop-target");
      });
      row.addEventListener("drop", event => {
        row.classList.remove("queue-drop-target");
        if (!canDrop()) return;
        event.preventDefault();
        const bounds = row.getBoundingClientRect();
        void updateOrder({ queueId: draggedEntry.queueId, targetId: entry.queueId,
          before: event.clientY < bounds.top + bounds.height / 2 });
        draggedEntry = null;
      });
      controls.append(handle);

      for (const direction of [-1, 1]) {
        const target = entries[index + direction];
        const up = direction < 0;
        const button = document.createElement("button");
        button.type = "button";
        button.dataset.queueMove = entry.queueId + (up ? "-up" : "-down");
        button.textContent = up ? "↑" : "↓";
        button.setAttribute("aria-label", `Move ${entry.title} ${up ? "up" : "down"}`);
        button.disabled = !target || target.overdue !== entry.overdue;
        button.addEventListener("click", () => { void updateOrder({
          queueId: entry.queueId, targetId: target.queueId, before: up
        }); });
        controls.append(button);
      }
      row.append(controls);
    }

    async function updateOrder(move) {
      if (destroyed || moving || !canReorder()) return;
      moving = true;
      pendingWrites++;
      generation++;
      try {
        await request(base + "/order", move ? "PUT" : "DELETE", move);
        say(move ? "Queue order updated." : "Vote ranking restored.");
      } catch (error) {
        say(error.message);
      } finally {
        pendingWrites--;
        moving = false;
        await refresh();
      }
    }

    resetOrderButton?.addEventListener("click", () => { void updateOrder(); });

    // Coalesce notifications. Discard GETs started before a local write or a newer event.
    async function refresh() {
      if (destroyed) return;
      dirty = true;
      generation++;
      if (refreshing || pendingWrites) return;
      refreshing = true;
      try {
        while (dirty && !destroyed && !pendingWrites) {
          dirty = false;
          const observed = generation;
          const snapshot = await request(base);
          if (destroyed) break;
          if (observed !== generation || pendingWrites) { dirty = true; continue; }
          render(snapshot);
        }
      } catch (error) {
        say(error.message); // The next event/poll retries; no busy retry loop.
      } finally { refreshing = false; }
    }

    async function vote(queueId) {
      const entry = entries.find(item => item.queueId === queueId);
      if (!entry || entry.ownSong || pendingVotes.has(queueId) || destroyed) return;
      const restoreFocus = document.activeElement?.dataset.queueVote === String(queueId);
      pendingVotes.add(queueId);
      pendingWrites++;
      generation++;
      render({ roomId, queue: entries });
      try {
        // The desired state is idempotent; repeating PUT must not toggle a vote twice.
        await request(`${base}/${queueId}/vote`, "PUT", { upvoted: !entry.upvoted });
        say(entry.upvoted ? "Upvote removed." : "Song upvoted.");
      } catch (error) { say(error.message); }
      finally {
        pendingVotes.delete(queueId);
        pendingWrites--;
        if (!destroyed) {
          render({ roomId, queue: entries });
          if (restoreFocus) {
            [...container.querySelectorAll("[data-queue-vote]")]
              .find(button => button.dataset.queueVote === String(queueId) && !button.disabled)
              ?.focus({ preventScroll: true });
          }
          await refresh();
        }
      }
    }

    /** Call from the existing search-result Add button with a Spotify track ID. */
    async function addSong(spotifyTrackId) {
      if (destroyed || pendingAdds.has(spotifyTrackId)) return;
      pendingAdds.add(spotifyTrackId);
      pendingWrites++;
      generation++;
      try {
        const result = await request(base, "POST", { spotifyTrackId });
        const messages = { ADDED: "Song added.", DUPLICATE_UPVOTED: "Song was already queued; your upvote was added.",
          ALREADY_UPVOTED: "You have already upvoted this song." };
        say(messages[result.outcome] || "Queue updated.");
        return result;
      } catch (error) { say(error.message); throw error; }
      finally {
        pendingAdds.delete(spotifyTrackId);
        pendingWrites--;
        await refresh();
      }
    }

    function connect() {
      if (destroyed || terminal || !global.WebSocket) return;
      const url = new URL(contextPath.replace(/\/$/, "") + "/ws/rooms/" + roomId, global.location.origin);
      url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
      const connection = new global.WebSocket(url);
      socket = connection;
      connection.onmessage = ({ data }) => {
        if (destroyed || socket !== connection) return;
        let state;
        try { state = JSON.parse(data); } catch (_) { return; }
        applyRoomUpdate(state);
      };
      connection.onclose = ({ code }) => {
        if (destroyed || terminal || socket !== connection) return;
        if (code === 1008) { stopRoom("Your room access has ended."); onAccessEnded(); return; }
        reconnectTimer = global.setTimeout(connect, retryDelay);
        retryDelay = Math.min(15000, retryDelay * 2);
      };
    }

    function applyRoomUpdate(state) {
      if (state.roomId !== roomId || !Array.isArray(state.queue) ||
          !Number.isSafeInteger(state.version) || state.version < lastVersion) return;
      lastVersion = state.version;
      retryDelay = 500;
      generation++;
      onRoomState(state);
      render(state);
      if (nowPlaying) nowPlaying.textContent = state.currentSong
        ? state.currentSong.title + " — " + state.currentSong.artist : "Nothing playing";
      if (state.type === "roomClosed") stopRoom("This room has closed.");
    }

    function stopRoom(message) {
      terminal = true;
      destroyed = true;
      global.clearInterval(timer);
      global.clearTimeout(reconnectTimer);
      for (const button of container.querySelectorAll("[data-queue-vote]")) button.disabled = true;
      announcement.textContent = message;
      socket?.close();
    }

    return {
      refresh, addSong, vote, applyRoomUpdate,
      /** Call on queueUpdated or room-state messages from the existing WebSocket. */
      onQueueUpdated() { say("Updating upcoming queue."); return refresh(); },
      start() {
        if (started || destroyed) return;
        started = true;
        void refresh();
        connect();
        if (pollMs > 0) timer = global.setInterval(() => { void refresh(); }, pollMs);
      },
      destroy() {
        destroyed = true;
        global.clearInterval(timer);
        if (reconnectTimer !== undefined) global.clearTimeout(reconnectTimer);
        socket?.close();
      }
    };
  }
  global.PartyQueue = Object.freeze({ createQueueUI });
})(window);
