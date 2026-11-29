package party.util;

import java.nio.charset.StandardCharsets;
import org.mindrot.jbcrypt.BCrypt;

public final class PasswordUtil {
    private static final int COST = 12;
    private PasswordUtil() {}

    /** Reject overlong input: BCrypt otherwise silently truncates at 72 UTF-8 bytes. */
    public static String hash(String plain) {
        if (!validLength(plain)) {
            throw new IllegalArgumentException("Password must contain 1 to 72 UTF-8 bytes.");
        }
        return BCrypt.hashpw(plain, BCrypt.gensalt(COST));
    }

    public static boolean verify(String plain, String hash) {
        if (!validLength(plain) || hash == null
                || !hash.matches("\\$2a\\$(0[4-9]|1[0-6])\\$[./A-Za-z0-9]{53}")) return false;
        try { return BCrypt.checkpw(plain, hash); }
        catch (IllegalArgumentException e) { return false; }
    }

    private static boolean validLength(String value) {
        return value != null && !value.isEmpty()
                && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
