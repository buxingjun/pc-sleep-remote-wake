package app.lanwake.companion;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class WakeProtocol {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{22}");
    private static final Pattern TIME = Pattern.compile("[0-9]{10}");
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    static final String SENT = "sent";
    static final String NO_LAN = "no-lan";
    static final String FAILED = "failed";

    private final String encodedKey;
    private final SecretKeySpec signingKey;

    WakeProtocol(String key) {
        if (!TOKEN.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid key");
        }
        byte[] decodedKey = Base64.getUrlDecoder().decode(key);
        if (!encode(decodedKey).equals(key)) {
            throw new IllegalArgumentException("Invalid key encoding");
        }
        this.encodedKey = key;
        this.signingKey = new SecretKeySpec(decodedKey, "HmacSHA256");
        Arrays.fill(decodedKey, (byte) 0);
    }

    static String accountName(String value) {
        String name = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        if (!name.matches("[\\p{L}\\p{N}_.@-]{2,40}")) {
            throw new IllegalArgumentException("账号名用 2–40 位文字、数字或 . _ @ -");
        }
        return name;
    }

    static String accountKey(String name, char[] password) throws GeneralSecurityException {
        if (password.length < 12 || password.length > 128) {
            throw new IllegalArgumentException("请输入 12–128 位口令");
        }
        byte[] salt = ("pc-wake-android-account-v2/" + accountName(name))
                .getBytes(StandardCharsets.UTF_8);
        PBEKeySpec spec = new PBEKeySpec(password, salt, 600_000, 256);
        try {
            return encode(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded());
        } finally {
            spec.clearPassword();
        }
    }

    static String randomPassword() {
        return randomToken(18);
    }

    static String requestId() {
        return randomToken(16);
    }

    private static String randomToken(int size) {
        byte[] material = new byte[size];
        RANDOM.nextBytes(material);
        return encode(material);
    }

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    String topic(String purpose) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    ("pc-wake-v1/" + purpose + "/" + encodedKey)
                            .getBytes(StandardCharsets.UTF_8));
            StringBuilder topic = new StringBuilder("pcw-");
            for (int i = 0; i < 22; i++) {
                int value = hash[i] & 255;
                topic.append(HEX[value >>> 4]).append(HEX[value & 15]);
            }
            return topic.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    String wake(long time, String requestId) {
        return signed("w1." + time + "." + requestId);
    }

    String acknowledgement(long time, String requestId, String status) {
        return signed("a1." + time + "." + requestId + "." + status);
    }

    String verifyWake(String message, long now) {
        String[] parts = verify(message, "w1", 4, now);
        return parts == null ? null : parts[2];
    }

    String verifyAcknowledgement(String message, String requestId, long now) {
        String[] parts = verify(message, "a1", 5, now);
        if (parts == null || !requestId.equals(parts[2])) {
            return null;
        }
        String status = parts[3];
        return SENT.equals(status) || NO_LAN.equals(status) || FAILED.equals(status)
                ? status : null;
    }

    private String[] verify(String message, String kind, int expected, long now) {
        if (message == null || message.length() > 120) {
            return null;
        }
        String[] parts = message.split("\\.", -1);
        if (parts.length != expected || !kind.equals(parts[0])
                || !TIME.matcher(parts[1]).matches()
                || !NONCE.matcher(parts[2]).matches()
                || !TOKEN.matcher(parts[expected - 1]).matches()) {
            return null;
        }
        long timestamp = Long.parseLong(parts[1]);
        if (timestamp < now - 40 || timestamp > now + 8) {
            return null;
        }
        String payload = message.substring(0, message.lastIndexOf('.'));
        byte[] provided = Base64.getUrlDecoder().decode(parts[expected - 1]);
        return MessageDigest.isEqual(sign(payload), provided) ? parts : null;
    }

    private String signed(String payload) {
        return payload + "." + encode(sign(payload));
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(signingKey);
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
