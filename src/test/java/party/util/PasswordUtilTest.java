package party.util;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PasswordUtilTest {
    @Test void saltedHashesRoundTrip() {
        String first = PasswordUtil.hash("party-password");
        String second = PasswordUtil.hash("party-password");
        assertEquals(60, first.length());
        assertNotEquals(first, second);
        assertTrue(PasswordUtil.verify("party-password", first));
        assertFalse(PasswordUtil.verify("wrong-password", first));
    }
    @Test void rejectsMalformedHashAndMissingPasswords() {
        assertFalse(PasswordUtil.verify("test", null));
        assertFalse(PasswordUtil.verify("test", "bad hash"));
        assertFalse(PasswordUtil.verify(null, "bad hash"));
        assertFalse(PasswordUtil.verify("test", "$2a$31$" + "a".repeat(53)));
        assertThrows(IllegalArgumentException.class, () -> PasswordUtil.hash(""));
    }
    @Test void validatesUtf8ByteBoundary() {
        String boundary = "é".repeat(36);
        assertTrue(PasswordUtil.verify(boundary, PasswordUtil.hash(boundary)));
        assertThrows(IllegalArgumentException.class, () -> PasswordUtil.hash(boundary + "a"));
        assertFalse(PasswordUtil.verify("a".repeat(73), PasswordUtil.hash("a".repeat(72))));
    }
}
