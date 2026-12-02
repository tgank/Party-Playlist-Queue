"use strict";

(async () => {
  const get = id => document.getElementById(id);
  const errorBox = get("room-error");
  const code = new URLSearchParams(location.search).get("code");
  if (!/^[A-Za-z0-9]{6}$/.test(code || "")) {
    UpNext.message(errorBox, "Open an invite link or enter a room code from the menu.");
    return;
  }
  try {
    const me = await UpNext.session();
    if (!me) { location.replace(UpNext.loginLink(code)); return; }
    const initial = await UpNext.api("api/rooms/join", "POST", { joinCode: code });
    const roomId = initial.roomId;
    const base = "api/rooms/" + roomId;
    const upgrade = get("upgrade");
    const connectSpotify = get("room-connect-spotify");
    const leave = get("leave-room");
    const end = get("end-room");
    const nowArt = get("now-art");
    const progress = get("now-progress");
    let lastHost = initial.hostUserId;
    let playback = null;
    let navigate = false;
    let canReorder = false;

    upgrade.href = "register.html?code=" + encodeURIComponent(code);
    upgrade.hidden = Boolean(me.userId);
    connectSpotify.href = "api/spotify/connect?returnTo=" + encodeURIComponent(UpNext.roomLink(code));
    connectSpotify.hidden = !me.userId || me.spotifyConnected;
    leave.hidden = false;
    get("invite-code").textContent = code;
    get("invite-qr").src = base + "/qr";
    const inviteLink = get("invite-link");
    inviteLink.value = new URL(UpNext.roomLink(code), location.href).href;
    get("copy-invite").addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(inviteLink.value);
        UpNext.message(get("copy-status"), "Link copied.");
      } catch (_) {
        inviteLink.select();
        UpNext.message(get("copy-status"), "Copy the selected link to share it.");
      }
    });

    HostControls.init({ roomId, roomCode: code, me, getCsrfToken: UpNext.csrf,
      spotifyConnectUrl: connectSpotify.href,
      refreshRoom: async () => queue.applyRoomUpdate(await UpNext.api(base)) });

    function renderRoom(state) {
      if (state.status === "CLOSED") {
        if (!navigate) location.replace(UpNext.summaryLink(roomId));
        return;
      }
      HostControls.render(state);
      const host = state.members.find(member => member.userId != null && member.userId === state.hostUserId);
      if (host && lastHost !== state.hostUserId) HostControls.announceNewHost(host.displayName);
      lastHost = state.hostUserId;
      end.hidden = me.userId == null || me.userId !== state.hostUserId;
      canReorder = !end.hidden && state.status === "ACTIVE";
      get("room-members").replaceChildren(...state.members.map(member => {
        const li = document.createElement("li");
        const label = document.createElement("span");
        const role = member.userId == null ? "Guest"
          : member.userId === state.hostUserId ? "Host"
          : member.userId === state.backupHostUserId ? "Backup host" : "Member";
        label.textContent = member.displayName + " · " + role;
        li.append(label);
        HostControls.decorateMemberRow(li, member);
        return li;
      }));
      const current = state.currentSong;
      get("now-track").textContent = current ? current.title + " — " + current.artist : "Nothing playing";
      get("now-status").textContent = current ? (state.playback.paused ? "Paused" : "Playing on the host’s device") : "";
      nowArt.hidden = !current?.albumArtUrl;
      if (current?.albumArtUrl) nowArt.src = current.albumArtUrl;
      else nowArt.removeAttribute("src");
      playback = current ? { ...state.playback, durationMs: current.durationMs,
        received: Date.now() } : null;
      progress.hidden = !playback;
      renderProgress();
    }

    function renderProgress() {
      if (!playback) return;
      progress.max = playback.durationMs || 1;
      progress.value = Math.min(progress.max, (playback.progressMs || 0)
        + (playback.paused ? 0 : Date.now() - playback.received));
    }

    const queue = PartyQueue.createQueueUI({ roomId, contextPath: UpNext.contextPath, csrfToken: UpNext.csrf,
      container: get("upcoming-queue"), announcement: get("queue-announcement"),
      canReorder: () => canReorder, resetOrderButton: get("reset-queue-order"),
      onRoomState: renderRoom, decorateRow: HostControls.decorateQueueRow,
      onAccessEnded: async () => {
        try {
          await UpNext.api(base + "/summary");
          if (!navigate) location.replace(UpNext.summaryLink(roomId));
        } catch (error) { UpNext.message(errorBox, error); }
      }
    });
    queue.applyRoomUpdate(initial);
    queue.start();
    initSongSearch({ roomId, getCsrfToken: UpNext.csrf,
      addSong: async track => (await queue.addSong(track.spotifyTrackId))?.outcome === "ADDED" ? 201 : 200 });
    get("room-content").hidden = false;

    async function exit(action, button) {
      if (navigate) return;
      navigate = true;
      button.disabled = true;
      try {
        await UpNext.api(base + "/" + action, "POST");
        location.assign(UpNext.summaryLink(roomId));
      } catch (error) {
        navigate = false;
        button.disabled = false;
        UpNext.message(errorBox, error);
      }
    }

    leave.addEventListener("click", () => exit("leave", leave));
    end.addEventListener("click", () => {
      if (window.confirm("End this room for everyone?")) void exit("close", end);
    });
    const progressTimer = window.setInterval(renderProgress, 1000);
    window.addEventListener("pagehide", () => {
      window.clearInterval(progressTimer);
      queue.destroy();
    }, { once: true });
  } catch (error) { UpNext.message(errorBox, error); }
})();
