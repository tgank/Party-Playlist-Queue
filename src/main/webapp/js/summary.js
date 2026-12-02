"use strict";

(async () => {
  const get = id => document.getElementById(id);
  function list(id, rows, format) {
    const target = get(id);
    target.replaceChildren(...(rows.length ? rows.map(format) : ["None yet."]).map(text => {
      if (text instanceof Node) return text;
      const item = document.createElement("li");
      item.textContent = text;
      return item;
    }));
  }
  try {
    const me = await UpNext.session();
    if (!me) {
      location.replace("login.html?redirect=" + encodeURIComponent("summary.html" + location.search));
      return;
    }
    const roomId = new URLSearchParams(location.search).get("roomId");
    if (roomId) {
      if (!/^[1-9][0-9]*$/.test(roomId)) throw new Error("Invalid room ID.");
      const summary = await UpNext.api("api/rooms/" + roomId + "/summary");
      const song = entry => entry.title + " — " + entry.artist;
      const personal = summary.personalStats;
      get("songs-played").textContent = personal.songsHeard;
      get("minutes-listened").textContent = personal.minutesListened;
      get("songs-added").textContent = personal.songsAdded;
      get("personal-upvotes").textContent = personal.upvotes;
      get("top-artist").textContent = personal.topArtist || "—";
      const votes = entry => song(entry) + " · " + entry.votes + " votes";
      list("top-songs", summary.topSongs, votes);
      list("top-queuers", summary.topQueuers, entry => entry.displayName + " · " + entry.songsAdded + " songs");
      list("your-songs", summary.addedSongs, song);
      if (summary.roomClosed) {
        const totals = summary.roomStats;
        get("room-songs-played").textContent = totals.songsPlayed;
        get("room-playback-minutes").textContent = totals.playbackMinutes;
        get("room-participants").textContent = totals.participants;
        get("room-upvotes").textContent = totals.upvotes;
        list("remaining-songs", summary.remainingQueue, votes);
        get("room-totals").hidden = false;
        get("remaining-queue").hidden = false;
      }
      get("room-summary").hidden = false;
    } else {
      get("summary-heading").textContent = "Your statistics";
      if (!me.userId) throw new Error("Log in to view saved sessions.");
    }
    if (me.userId) {
      const { statistics } = await UpNext.api("api/me/statistics");
      list("saved-sessions", statistics, entry => {
        const item = document.createElement("li");
        const link = document.createElement("a");
        link.href = UpNext.summaryLink(entry.roomId);
        link.textContent = "Room " + entry.roomCode;
        const totals = document.createElement("span");
        totals.textContent = entry.totalSongsListened + " played · " + entry.totalMinutesListened + " min · "
          + entry.songsQueuedCount + " added";
        item.append(link, totals);
        return item;
      });
      get("account-summary").hidden = false;
    }
  } catch (error) { UpNext.message(get("summary-error"), error); }
})();
