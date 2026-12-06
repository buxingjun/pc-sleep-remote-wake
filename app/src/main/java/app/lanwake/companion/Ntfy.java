package app.lanwake.companion;

import android.os.SystemClock;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

final class Ntfy {
    private static final String HOST = "https://ntfy.sh/";
    private static final int CONNECT_TIMEOUT = 8_000;
    private static final int ACK_TIMEOUT = 15_000;

    static final class RequestTimeout extends IOException {
        final boolean published;

        RequestTimeout(boolean published) {
            this.published = published;
        }
    }

    static final class Stream implements AutoCloseable {
        private final HttpURLConnection connection;
        private final BufferedReader input;
        private final AtomicBoolean closed = new AtomicBoolean();

        Stream(HttpURLConnection connection) throws IOException {
            this.connection = connection;
            try {
                requireSuccess(connection);
                input = new BufferedReader(
                        new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                connection.disconnect();
                throw e;
            }
        }

        JSONObject next() throws IOException {
            String line = input.readLine();
            if (line == null) {
                throw new IOException("Subscription closed");
            }
            try {
                return new JSONObject(line);
            } catch (JSONException ignored) {
                return new JSONObject();
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                connection.disconnect();
            }
        }
    }

    static Stream subscribe(String topic, int since, int timeout) throws IOException {
        String query = since == 0 ? "" : "?since=" + since + "s";
        return new Stream(open(topic + "/json" + query, timeout));
    }

    static void publish(String topic, String payload) throws IOException {
        HttpURLConnection connection = open(topic, CONNECT_TIMEOUT);
        try {
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "text/plain;charset=UTF-8");
            connection.setRequestProperty("Firebase", "no");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            requireSuccess(connection);
        } finally {
            connection.disconnect();
        }
    }

    static String sendWake(WakeProtocol protocol) throws IOException {
        String requestId = WakeProtocol.requestId();
        boolean published = false;
        try (Stream input = subscribe(protocol.topic("ack"), 0, ACK_TIMEOUT)) {
            publish(protocol.topic("wake"), protocol.wake(WakeProtocol.now(), requestId));
            published = true;
            long deadline = SystemClock.elapsedRealtime() + ACK_TIMEOUT;
            while (SystemClock.elapsedRealtime() < deadline) {
                JSONObject event = input.next();
                if (!"message".equals(event.optString("event"))) {
                    continue;
                }
                String status = protocol.verifyAcknowledgement(
                        event.optString("message"), requestId, WakeProtocol.now());
                if (status != null) {
                    return status;
                }
            }
        } catch (SocketTimeoutException ignored) {
            throw new RequestTimeout(published);
        }
        throw new RequestTimeout(published);
    }

    private static HttpURLConnection open(String path, int timeout) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(HOST + path).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(timeout);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        return connection;
    }

    private static void requireSuccess(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            throw new IOException("ntfy HTTP " + status);
        }
    }
}
