package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.network.SsrfGuard;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Internet card peripheral ({@link PeripheralDevice#TYPE_NET}). Downloads are always
 * asynchronous — {@code ioctl} never blocks the guest thread on network I/O:
 *
 * <ul>
 *     <li>{@code 1} HTTP_GET — request: UTF-8 URL text. Starts a download in the
 *         background and returns {@code 0}; later negative results are reported through
 *         {@link #CMD_GET_STATUS}/{@link #CMD_GET_ERROR}. Validates the URL and every
 *         resolved address with {@link SsrfGuard} before connecting, applies the server
 *         timeout / response-size / rate limits, and never follows redirects.</li>
 *     <li>{@code 2} GET_STATUS — response: 12 bytes, three little-endian i32:
 *         {@code state} (0 idle, 1 running, 2 done, 3 failed), HTTP status code
 *         ({@code -1} when none), body length.</li>
 *     <li>{@code 3} READ_BODY — request: 8 bytes (little-endian i32 offset, i32 max length);
 *         response: body bytes starting at the offset.</li>
 *     <li>{@code 4} GET_ERROR — response: UTF-8 human readable error text.</li>
 * </ul>
 *
 * <p>Guests typically loop {@code GET_STATUS} with {@code sleep_ms} between polls. The
 * card only works when the server enables it ({@code enableInternetCard}, default off).</p>
 */
public final class NetDevice implements PeripheralDevice {
    public static final int CMD_HTTP_GET = 1;
    public static final int CMD_GET_STATUS = 2;
    public static final int CMD_READ_BODY = 3;
    public static final int CMD_GET_ERROR = 4;

    public static final int STATE_IDLE = 0;
    public static final int STATE_RUNNING = 1;
    public static final int STATE_DONE = 2;
    public static final int STATE_FAILED = 3;

    /** Server disabled internet cards ({@code enableInternetCard=false}). */
    public static final int ERR_DISABLED = -10;
    /** URL host or a resolved address points at a private/loopback/link-local target. */
    public static final int ERR_BLOCKED = -11;
    /** Per-computer HTTP rate limit ({@code httpRateLimitPerMinute}) exceeded. */
    public static final int ERR_RATE_LIMITED = -12;
    /** Another download is already running. */
    public static final int ERR_BUSY = -13;

    private static final int ABI_VERSION = 1;

    private static final ExecutorService FETCH_EXECUTOR = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16),
            runnable -> {
                Thread thread = new Thread(runnable, "wasm-net");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    private final Deque<Long> requestStartsMillis = new ArrayDeque<>();
    private volatile int state = STATE_IDLE;
    private volatile int httpStatus = -1;
    private volatile byte[] body = new byte[0];
    private volatile String error = "";
    private volatile Future<?> task;
    private volatile boolean closed;

    @Override
    public int typeId() {
        return TYPE_NET;
    }

    @Override
    public String name() {
        return "net:internet";
    }

    @Override
    public int abiVersion() {
        return ABI_VERSION;
    }

    @Override
    public int status() {
        return state;
    }

    /** Current download state, see the {@code STATE_*} constants. */
    public int state() {
        return state;
    }

    @Override
    public int ioctl(int cmd, byte[] request, byte[] response) {
        byte[] req = request == null ? new byte[0] : request;
        return switch (cmd) {
            case CMD_HTTP_GET -> startDownload(req);
            case CMD_GET_STATUS -> {
                if (response.length < 12) {
                    yield ERR_BUFFER_TOO_SMALL;
                }
                ByteBuffer buffer = ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN);
                buffer.putInt(0, state);
                buffer.putInt(4, httpStatus);
                buffer.putInt(8, body.length);
                yield 12;
            }
            case CMD_READ_BODY -> readBody(req, response);
            case CMD_GET_ERROR -> {
                byte[] text = error.getBytes(StandardCharsets.UTF_8);
                if (response.length < text.length) {
                    yield ERR_BUFFER_TOO_SMALL;
                }
                System.arraycopy(text, 0, response, 0, text.length);
                yield text.length;
            }
            default -> ERR_UNSUPPORTED;
        };
    }

    private int startDownload(byte[] request) {
        if (closed) {
            return ERR_INVALID_ARG;
        }
        if (!ServerLimits.internetCardEnabled()) {
            return ERR_DISABLED;
        }
        if (state == STATE_RUNNING) {
            return ERR_BUSY;
        }
        String urlText = new String(request, StandardCharsets.UTF_8).trim();
        URI uri;
        try {
            uri = URI.create(urlText);
        } catch (IllegalArgumentException e) {
            return ERR_INVALID_ARG;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return ERR_INVALID_ARG;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty() || uri.getUserInfo() != null) {
            return ERR_INVALID_ARG;
        }
        if (SsrfGuard.isBlockedAddress(host)) {
            return ERR_BLOCKED;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (SsrfGuard.isBlockedAddress(address.getHostAddress())) {
                    return ERR_BLOCKED;
                }
            }
        } catch (Exception e) {
            return ERR_INVALID_ARG;
        }
        if (!tryAcquireRateToken()) {
            return ERR_RATE_LIMITED;
        }
        httpStatus = -1;
        body = new byte[0];
        error = "";
        state = STATE_RUNNING;
        try {
            task = FETCH_EXECUTOR.submit(() -> fetch(uri));
        } catch (RejectedExecutionException e) {
            state = STATE_FAILED;
            error = "download queue full";
            return ERR_BUSY;
        }
        return 0;
    }

    private synchronized boolean tryAcquireRateToken() {
        long now = System.currentTimeMillis();
        long windowStart = now - 60_000L;
        while (!requestStartsMillis.isEmpty() && requestStartsMillis.peekFirst() < windowStart) {
            requestStartsMillis.pollFirst();
        }
        if (requestStartsMillis.size() >= ServerLimits.httpRatePerMinute()) {
            return false;
        }
        requestStartsMillis.addLast(now);
        return true;
    }

    private int readBody(byte[] request, byte[] response) {
        if (request.length < 8) {
            return ERR_INVALID_ARG;
        }
        if (state != STATE_DONE) {
            return ERR_INVALID_ARG;
        }
        ByteBuffer buffer = ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN);
        int offset = buffer.getInt(0);
        int maxLength = buffer.getInt(4);
        byte[] data = body;
        if (offset < 0 || offset > data.length || maxLength < 0) {
            return ERR_INVALID_ARG;
        }
        int copied = Math.min(Math.min(maxLength, response.length), data.length - offset);
        System.arraycopy(data, offset, response, 0, copied);
        return copied;
    }

    private void fetch(URI uri) {
        long timeoutMillis = ServerLimits.httpTimeoutMillis();
        long limit = ServerLimits.httpMaxResponseBodyBytes();
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(timeoutMillis))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("User-Agent", "wasmtest-internet-card")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            httpStatus = response.statusCode();
            int cap = (int) Math.min(limit + 1, Integer.MAX_VALUE - 8);
            byte[] data;
            try (InputStream in = response.body()) {
                data = in.readNBytes(cap);
            }
            if (data.length > limit) {
                body = new byte[0];
                error = "response body exceeds server limit (" + limit + " bytes)";
                state = STATE_FAILED;
                return;
            }
            body = data;
            error = "";
            state = STATE_DONE;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("download interrupted");
        } catch (Throwable t) {
            String message = t.getMessage();
            fail(message == null || message.isBlank() ? t.getClass().getSimpleName() : message);
        }
    }

    private void fail(String message) {
        body = new byte[0];
        error = message;
        state = STATE_FAILED;
    }

    @Override
    public int poll(byte[] out) {
        return 0;
    }

    @Override
    public void close() {
        closed = true;
        Future<?> current = task;
        if (current != null) {
            current.cancel(true);
        }
        state = STATE_IDLE;
        httpStatus = -1;
        body = new byte[0];
    }
}
