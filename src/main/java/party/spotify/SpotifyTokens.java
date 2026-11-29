package party.spotify;

import java.time.Instant;

/**
 * One user's Spotify credentials, matching the users table columns
 * spotify_access_token, spotify_refresh_token, token_expires_at.
 *
 * toString() is overridden so tokens can never end up in a log by accident
 * (test P05: "Tokens never appear in browser JSON or logs").
 * Never send this object to the browser.
 */
public final class SpotifyTokens {

    private final String accessToken;
    private final String refreshToken;
    private final Instant expiresAt;

    public SpotifyTokens(String accessToken, String refreshToken, Instant expiresAt) {
        this.accessToken = accessToken;
        this.refreshToken = refreshToken;
        this.expiresAt = expiresAt;
    }

    public String getAccessToken() { return accessToken; }
    public String getRefreshToken() { return refreshToken; }
    public Instant getExpiresAt() { return expiresAt; }

    /** True when the token is expired or will expire within skewSeconds. */
    public boolean expiresWithin(Instant now, long skewSeconds) {
        return expiresAt == null || !now.plusSeconds(skewSeconds).isBefore(expiresAt);
    }

    @Override
    public String toString() {
        return "SpotifyTokens[access=***, refresh=***, expiresAt=" + expiresAt + "]";
    }
}
