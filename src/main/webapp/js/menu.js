"use strict";

(async () => {
  const errorBox = document.getElementById("menu-error");
  const create = document.getElementById("create-room");
  const joinForm = document.getElementById("join-form");
  try {
    const me = await UpNext.session();
    if (!me) { location.replace("login.html"); return; }
    document.getElementById("welcome").textContent = "Welcome, " + me.displayName;
    const user = Boolean(me.userId);
    const logout = document.getElementById("logout");
    document.getElementById("saved-link").hidden = !user;
    document.getElementById("register-link").hidden = user;
    document.getElementById("login-to-host").hidden = user;
    create.hidden = !user;
    logout.hidden = false;
    UpNext.bindLogout(logout, errorBox);

    const spotify = new URLSearchParams(location.search).get("spotify");
    const waiting = sessionStorage.getItem("upnext-create-after-spotify") === String(me.userId);
    sessionStorage.removeItem("upnext-create-after-spotify");
    if (spotify === "denied") UpNext.message(errorBox, "Spotify authorization was declined.");

    async function createRoom() {
      create.disabled = true;
      UpNext.message(errorBox);
      try {
        const room = await UpNext.api("api/rooms", "POST");
        location.assign(room.joinUrl);
      } catch (error) {
        if (error.code === "SPOTIFY_REQUIRED") {
          sessionStorage.setItem("upnext-create-after-spotify", String(me.userId));
          location.assign("api/spotify/connect?returnTo=menu.html");
          return;
        }
        UpNext.message(errorBox, error);
        create.disabled = false;
      }
    }

    create.addEventListener("click", createRoom);
    joinForm.addEventListener("submit", async event => {
      event.preventDefault();
      const button = joinForm.querySelector("button");
      button.disabled = true;
      UpNext.message(errorBox);
      try {
        const code = document.getElementById("join-code").value.trim();
        await UpNext.api("api/rooms/join", "POST", { joinCode: code });
        location.assign(UpNext.roomLink(code));
      } catch (error) {
        UpNext.message(errorBox, error);
        button.disabled = false;
      }
    });
    if (user && waiting && spotify === "connected") await createRoom();
  } catch (error) { UpNext.message(errorBox, error); }
})();
