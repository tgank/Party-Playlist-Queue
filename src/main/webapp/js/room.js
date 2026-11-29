/* Queue portion of room.js. Merge with the team's room.js; do not overwrite it.
 * Uses the group's existing session, CSRF token, and WebSocket connection.
 */
(function (global) {
  "use strict";

  function createQueueUI({ roomId, contextPath = "", csrfToken, container,
    announcement, fetchImpl = global.fetch.bind(global), pollMs = 30000 }) {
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
      entries = snapshot.queue;
      const fragment = document.createDocumentFragment();
      if (!entries.length) {
        const empty = document.createElement("p");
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
        byline.textContent = `Added by ${entry.addedByName}${entry.overdue ? " · Maximum wait reached" : ""}`;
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
        fragment.append(row);
      });
      container.replaceChildren(fragment);
      // Reordering should preserve keyboard focus. Disabled buttons cannot receive focus.
      if (focusedId) {
        const replacement = [...container.querySelectorAll("[data-queue-vote]")]
          .find(button => button.dataset.queueVote === focusedId && !button.disabled);
        if (replacement) replacement.focus({ preventScroll: true });
      }
    }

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

    return {
      refresh, addSong, vote,
      /** Call on queueUpdated or room-state messages from the existing WebSocket. */
      onQueueUpdated() { say("Updating upcoming queue."); return refresh(); },
      start() {
        if (started || destroyed) return;
        started = true;
        void refresh();
        if (pollMs > 0) timer = global.setInterval(() => { void refresh(); }, pollMs);
      },
      destroy() { destroyed = true; global.clearInterval(timer); }
    };
  }
  global.PartyQueue = Object.freeze({ createQueueUI });
})(window);
