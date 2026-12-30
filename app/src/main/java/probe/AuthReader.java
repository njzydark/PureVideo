package probe;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;
import okhttp3.*;

/**
 * High-throughput 64-bit HTTP Range reader with:
 * - 64 KiB cache blocks, 2 MiB fetch window, 32 MiB LRU cache (512 blocks)
 * - 302 redirect final direct-URL & cross-origin credential-stripping cache with automatic invalidation/fallback
 * - Epoch-scoped asynchronous forward read-ahead (12 MiB target, 2 concurrent prefetch workers) + in-flight deduplication
 * - OkHttp connection pooling & reuse
 *
 * One immutable, signed resource per reader. Call cancelPending() on seek or close.
 */
public final class AuthReader {
    static final int BLOCK = 64 * 1024;                    // 64 KiB cache block
    static final int RANDOM_PROBE_WINDOW = 256 * 1024;     // 256 KiB window for random seek/UDF probes (8x less waste)
    static final int WINDOW = 2 * 1024 * 1024;             // 2 MiB HTTP Range window (32 blocks) for streaming
    static final int MAX_CACHE_BLOCKS = 512;               // 32 MiB LRU cache
    static final long READAHEAD_BYTES = 12L * 1024 * 1024; // 12 MiB async read-ahead
    static final int READAHEAD_MIN_RANDOM_READ = 512 * 1024; // Only trigger read-ahead on large media chunks or sequential reads
    static final int MAX_CONCURRENT_PREFETCH = 2;
    static final int MAX_REDIRECT_HOPS = 12;

    private static final Pattern RANGE =
        Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)", Pattern.CASE_INSENSITIVE);

    private static final ConnectionPool SHARED_POOL =
        new ConnectionPool(8, 2, TimeUnit.MINUTES);

    private static final ExecutorService PREFETCH_POOL = createPrefetchPool();

    private static ExecutorService createPrefetchPool() {
        AtomicInteger seq = new AtomicInteger(1);
        ThreadPoolExecutor exec =
            new ThreadPoolExecutor(
                4,
                4,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "AuthReaderPrefetch-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private final OkHttpClient http =
        new OkHttpClient.Builder()
            .connectionPool(SHARED_POOL)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .cookieJar(CookieJar.NO_COOKIES)
            .build();

    private final HttpUrl url;
    private final Map<String, String> bearer;
    private final boolean disablePrefetch;
    private final Set<Call> active = new HashSet<>();
    // Maps active fetch start offset -> exclusive end offset for exact in-flight deduplication
    private final Map<Long, Long> inFlightRanges = new HashMap<>();

    private final Map<Long, byte[]> cache =
        new LinkedHashMap<Long, byte[]>(MAX_CACHE_BLOCKS + 1, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) {
                if (size() > MAX_CACHE_BLOCKS) {
                    cachedBytes -= e.getValue().length;
                    return true;
                }
                return false;
            }
        };

    // Guarded by synchronized(this)
    private long epoch = 0;
    private long size = -1;
    private String etag;
    private HttpUrl resolvedUrl;
    private boolean resolvedSendAuth = true;
    private String resolvedScopedBasicAuth = null;
    private boolean redirectCached = false;
    private long cachedBytes = 0;
    private long cacheHits = 0;
    private long cacheMisses = 0;
    private long lastReadEnd = -1;
    private int sequentialStreak = 0;
    private int activePrefetches = 0;

    private final AtomicLong httpRequests = new AtomicLong(0);
    private final AtomicLong totalBytesRead = new AtomicLong(0);

    // 1-second sliding window throughput ring (20 buckets x 50 ms)
    private static final int SPEED_BUCKET_MS = 50;
    private static final int SPEED_BUCKETS = 20;
    private static final long SPEED_WINDOW_MS = (long) SPEED_BUCKET_MS * SPEED_BUCKETS;
    private final Object speedLock = new Object();
    private final long[] speedBucketStartMs = new long[SPEED_BUCKETS];
    private final long[] speedBucketBytes = new long[SPEED_BUCKETS];

    private static long monotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }

    private void recordDownloadedBytes(int count) {
        if (count <= 0) return;
        totalBytesRead.addAndGet(count);
        long now = monotonicMs();
        long bucketStart = now - (now % SPEED_BUCKET_MS);
        int idx = (int) ((bucketStart / SPEED_BUCKET_MS) % SPEED_BUCKETS);
        if (idx < 0) idx += SPEED_BUCKETS;
        synchronized (speedLock) {
            if (speedBucketStartMs[idx] != bucketStart) {
                speedBucketStartMs[idx] = bucketStart;
                speedBucketBytes[idx] = count;
            } else {
                speedBucketBytes[idx] += count;
            }
        }
    }

    public long totalBytesRead() {
        return totalBytesRead.get();
    }

    public long bytesPerSec() {
        long now = monotonicMs();
        long cutoff = now - SPEED_WINDOW_MS;
        long sum = 0L;
        synchronized (speedLock) {
            for (int i = 0; i < SPEED_BUCKETS; i++) {
                if (speedBucketStartMs[i] > cutoff && speedBucketStartMs[i] <= now) {
                    sum += speedBucketBytes[i];
                }
            }
        }
        return sum;
    }

    public synchronized void clearRedirectCache() {
        resolvedUrl = null;
        resolvedSendAuth = true;
        resolvedScopedBasicAuth = null;
        redirectCached = false;
    }

    public AuthReader(String url, Map<String, String> bearer) {
        this(url, bearer, false);
    }

    public AuthReader(String url, Map<String, String> bearer, boolean disablePrefetch) {
        this.url = HttpUrl.get(url);
        this.bearer = bearer == null ? Collections.emptyMap() : new LinkedHashMap<>(bearer);
        this.disablePrefetch = disablePrefetch;
        if (!safe(this.url)) throw new IllegalArgumentException("URL credentials forbidden");
    }

    private static boolean safe(HttpUrl u) {
        return u != null && u.username().isEmpty() && u.password().isEmpty();
    }

    private static String encodeUnsafeRedirectLocation(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        final char[] hex = "0123456789ABCDEF".toCharArray();
        int i = 0;
        while (i < raw.length()) {
            int cp = raw.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (cp == ' ') {
                sb.append("%20");
            } else if (cp < 0x20 || cp == 0x7F) {
                // drop control characters
            } else if (cp > 0x7E
                || cp == '"'
                || cp == '<'
                || cp == '>'
                || cp == '{'
                || cp == '}'
                || cp == '|'
                || cp == '\\'
                || cp == '^'
                || cp == '`') {
                byte[] bytes = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                for (byte b : bytes) {
                    int v = b & 0xFF;
                    sb.append('%').append(hex[v >>> 4]).append(hex[v & 0x0F]);
                }
            } else {
                sb.append(raw.charAt(i));
            }
            i += charCount;
        }
        return sb.toString();
    }

    private static HttpUrl resolveRedirectLocation(HttpUrl base, String rawLocation) {
        if (rawLocation == null) return null;
        String trimmed = rawLocation.trim();
        if (trimmed.isEmpty()) return null;
        HttpUrl parsed = base.resolve(trimmed);
        if (parsed != null) return parsed;
        return base.resolve(encodeUnsafeRedirectLocation(trimmed));
    }

    private static boolean sameOrigin(HttpUrl a, HttpUrl b) {
        return a.scheme().equals(b.scheme())
            && a.host().equals(b.host())
            && a.port() == b.port();
    }

    private static long alignBlock(long pos) {
        return pos - (pos % BLOCK);
    }

    private static long alignWindow(long pos) {
        return pos - (pos % WINDOW);
    }

    public synchronized long size() {
        return size;
    }

    public synchronized long cachedBytes() {
        return cachedBytes;
    }

    public long cacheCapacityBytes() {
        return (long) MAX_CACHE_BLOCKS * BLOCK;
    }

    public synchronized float cacheHitRate() {
        long total = cacheHits + cacheMisses;
        return total > 0 ? (float) cacheHits / (float) total : 0f;
    }

    public long httpRequestCount() {
        return httpRequests.get();
    }

    public synchronized boolean isRedirectCached() {
        return redirectCached && resolvedUrl != null;
    }

    private boolean isInFlightCoveringLocked(long blockStart) {
        for (Map.Entry<Long, Long> e : inFlightRanges.entrySet()) {
            if (blockStart >= e.getKey() && blockStart < e.getValue()) {
                return true;
            }
        }
        return false;
    }

    public synchronized void cancelPending() {
        ++epoch;
        for (Call c : active) {
            c.cancel();
        }
        inFlightRanges.clear();
        sequentialStreak = 0;
        lastReadEnd = -1;
        notifyAll();
    }

    private void current(long id) throws InterruptedIOException {
        if (epoch != id) throw new InterruptedIOException("stale read");
    }

    private void putBlockLocked(long blockStart, byte[] data) {
        byte[] prev = cache.put(blockStart, data);
        if (prev != null) {
            cachedBytes -= prev.length;
        }
        cachedBytes += data.length;
    }

    public int readAt(long offset, byte[] buf) throws IOException {
        if (buf == null) throw new IllegalArgumentException();
        return readAt(offset, buf, buf.length);
    }

    public int readAt(long offset, byte[] buf, int length) throws IOException {
        if (buf == null || length < 0 || length > buf.length || offset < 0 || offset > Long.MAX_VALUE - length) {
            throw new IllegalArgumentException();
        }
        if (length == 0) return 0;

        final long id;
        final boolean isSequential;
        synchronized (this) {
            id = epoch;
            if (lastReadEnd >= 0 && offset >= lastReadEnd && offset <= lastReadEnd + WINDOW) {
                sequentialStreak++;
            } else {
                sequentialStreak = 0;
            }
            isSequential = sequentialStreak >= 1;
        }

        int done = 0;
        while (done < length) {
            long pos = offset + done;
            long blockStart = alignBlock(pos);
            boolean needFetch = false;
            int fetchBytes = WINDOW;

            synchronized (this) {
                current(id);
                if (size >= 0 && pos >= size) break;
                byte[] block = cache.get(blockStart);
                if (block != null) {
                    cacheHits++;
                    int in = (int) (pos - blockStart);
                    int n = Math.min(block.length - in, length - done);
                    if (n <= 0) break;
                    System.arraycopy(block, in, buf, done, n);
                    done += n;
                    continue;
                }
                if (isInFlightCoveringLocked(blockStart)) {
                    // Another worker (or prefetch) is already streaming a window covering this block
                    try {
                        wait(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("interrupted");
                    }
                    continue;
                }
                cacheMisses++;
                if (disablePrefetch || (!isSequential && length <= RANDOM_PROBE_WINDOW)) {
                    long neededSpan = (pos - blockStart) + (length - done);
                    long alignedNeeded = ((neededSpan + BLOCK - 1L) / BLOCK) * BLOCK;
                    fetchBytes = (int) Math.min((long) WINDOW, Math.max((long) RANDOM_PROBE_WINDOW, alignedNeeded));
                }
                long fetchEnd = blockStart + Math.min((long) fetchBytes, Long.MAX_VALUE - blockStart);
                inFlightRanges.put(blockStart, fetchEnd);
                needFetch = true;
            }

            if (needFetch) {
                try {
                    fetchWindow(id, blockStart, fetchBytes, false);
                } finally {
                    synchronized (this) {
                        inFlightRanges.remove(blockStart);
                        notifyAll();
                    }
                }
            }
        }

        synchronized (this) {
            current(id);
            long endPos = offset + done;
            lastReadEnd = endPos;
            // Kick off independent async forward read-ahead ONLY for sequential streaming or large media chunks
            // (>= 512 KiB, e.g. BdavDemuxer 768 KiB reads), preventing 12 MiB prefetch storms during random seek probes
            // or MKV font attachment scanning (`disablePrefetch = true`).
            if (!disablePrefetch
                && size > 0
                && endPos < size
                && (length >= READAHEAD_MIN_RANDOM_READ || sequentialStreak >= 1)) {
                scheduleReadAheadLocked(id, endPos);
            }
        }
        return done;
    }

    private void scheduleReadAheadLocked(long id, long fromOffset) {
        if (size <= 0 || fromOffset >= size) return;
        long targetEnd = Math.min(size, fromOffset + READAHEAD_BYTES);
        long cursor = alignBlock(fromOffset);

        while (cursor < targetEnd && activePrefetches < MAX_CONCURRENT_PREFETCH) {
            // Skip blocks already present in LRU cache or already covered by an in-flight fetch
            while (cursor < targetEnd && (cache.containsKey(cursor) || isInFlightCoveringLocked(cursor))) {
                cursor += BLOCK;
            }
            if (cursor >= targetEnd) break;

            final long fetchStart = cursor;
            final long fetchEnd = Math.min(size, fetchStart + WINDOW);
            inFlightRanges.put(fetchStart, fetchEnd);
            activePrefetches++;
            try {
                PREFETCH_POOL.execute(() -> runPrefetch(id, fetchStart));
            } catch (RejectedExecutionException ignored) {
                inFlightRanges.remove(fetchStart);
                activePrefetches--;
                break;
            }
            cursor = fetchEnd;
        }
    }

    private void runPrefetch(long id, long fetchStart) {
        try {
            fetchWindow(id, fetchStart, WINDOW, true);
        } catch (IOException ignored) {
            // Background prefetch errors are non-fatal; foreground readAt will retry or report cleanly
        } finally {
            synchronized (this) {
                inFlightRanges.remove(fetchStart);
                if (activePrefetches > 0) activePrefetches--;
                notifyAll();
            }
        }
    }

    private void fetchWindow(long id, long first, int windowBytes, boolean isPrefetch) throws IOException {
        long last;
        HttpUrl cachedDest;
        boolean cachedAuth;
        String cachedScopedBasicAuth;
        synchronized (this) {
            current(id);
            if (size >= 0 && first >= size) return;
            long maxEnd = first + Math.min((long) windowBytes - 1L, Long.MAX_VALUE - first);
            last = (size > 0) ? Math.min(maxEnd, size - 1L) : maxEnd;
            cachedDest = resolvedUrl;
            cachedAuth = resolvedSendAuth;
            cachedScopedBasicAuth = resolvedScopedBasicAuth;
        }

        if (cachedDest != null) {
            try {
                executeFetch(id, first, last, cachedDest, cachedAuth, cachedScopedBasicAuth, true);
                return;
            } catch (InterruptedIOException stale) {
                throw stale;
            } catch (IOException retryable) {
                // Cached direct URL expired (401/403/404/410), redirected, changed ETag, or dropped:
                // invalidate cached direct URL and fall back cleanly to original URL!
                synchronized (this) {
                    if (resolvedUrl == cachedDest) {
                        resolvedUrl = null;
                        resolvedSendAuth = true;
                        resolvedScopedBasicAuth = null;
                        redirectCached = false;
                    }
                    current(id);
                }
                if (isPrefetch) {
                    // Let foreground or next prefetch re-resolve cleanly
                    return;
                }
            }
        }

        executeFetch(id, first, last, url, true, null, false);
    }

    private static boolean isSensitiveAuthHeader(String name) {
        return "Cookie".equalsIgnoreCase(name)
            || "Authorization".equalsIgnoreCase(name)
            || "X-Emby-Token".equalsIgnoreCase(name)
            || "X-Emby-Authorization".equalsIgnoreCase(name);
    }

    private void executeFetch(
        long id,
        long first,
        long last,
        HttpUrl startUrl,
        boolean startAuth,
        String startScopedBasicAuth,
        boolean usingCachedRedirect
    ) throws IOException {
        HttpUrl next = startUrl;
        boolean auth = startAuth;
        String scopedBasicAuth = startScopedBasicAuth;
        boolean followedRedirect = false;

        for (int hop = 0; hop <= MAX_REDIRECT_HOPS; hop++) {
            Request.Builder b =
                new Request.Builder()
                    .url(next)
                    .header("Range", "bytes=" + first + "-" + last)
                    .header("Accept-Encoding", "identity");
            for (Map.Entry<String, String> entry : bearer.entrySet()) {
                if (auth || !isSensitiveAuthHeader(entry.getKey())) {
                    b.header(entry.getKey(), entry.getValue());
                }
            }
            if (scopedBasicAuth != null && !scopedBasicAuth.isEmpty()) {
                b.header("Authorization", scopedBasicAuth);
            }
            Call call = http.newCall(b.build());
            synchronized (this) {
                current(id);
                active.add(call);
            }
            httpRequests.incrementAndGet();

            try {
                Response r = call.execute();
                try {
                    if (r.isRedirect()) {
                        if (usingCachedRedirect) {
                            throw new IOException("cached redirect moved");
                        }
                        if (hop == MAX_REDIRECT_HOPS) {
                            throw new IOException("Too many redirects (" + MAX_REDIRECT_HOPS + ")");
                        }
                        HttpUrl dest = resolveRedirectLocation(next, r.header("Location", ""));
                        if (dest == null) {
                            throw new IOException("Invalid redirect Location");
                        }
                        boolean hasUserInfo = !dest.username().isEmpty() || !dest.password().isEmpty();
                        HttpUrl cleanDest =
                            hasUserInfo
                                ? dest.newBuilder().username("").password("").build()
                                : dest;
                        boolean sameOriginHop = sameOrigin(next, cleanDest);
                        if (!sameOriginHop) {
                            auth = false;
                            scopedBasicAuth = null;
                        }
                        if (hasUserInfo) {
                            scopedBasicAuth =
                                Credentials.basic(dest.username(), dest.password(), StandardCharsets.UTF_8);
                        }
                        next = cleanDest;
                        followedRedirect = true;
                        continue;
                    }

                    if (r.code() != 206) throw new IOException("HTTP " + r.code());

                    String mime = r.header("Content-Type", "").toLowerCase(Locale.ROOT);
                    if (mime.contains("html")
                        || mime.startsWith("text/")
                        || mime.startsWith("multipart/")
                        || !"identity".equalsIgnoreCase(r.header("Content-Encoding", "identity"))) {
                        throw new IOException("non-binary response");
                    }

                    Matcher m = RANGE.matcher(r.header("Content-Range", ""));
                    if (r.headers("Content-Range").size() != 1 || !m.matches()) {
                        throw new IOException("Content-Range missing");
                    }

                    long a = Long.parseLong(m.group(1));
                    long z = Long.parseLong(m.group(2));
                    long total = Long.parseLong(m.group(3));
                    if (a != first || z < a || z != Math.min(last, total - 1)) {
                        throw new IOException("Content-Range mismatch");
                    }

                    int count = (int) (z - a + 1);
                    if (r.body() == null || r.body().contentLength() != count) {
                        throw new IOException("Content-Length mismatch");
                    }

                    String tag = r.header("ETag");
                    synchronized (this) {
                        current(id);
                        if (size >= 0 && (size != total || !Objects.equals(tag, etag))) {
                            throw new IOException("resource changed");
                        }
                    }

                    // Stream response directly into 64 KiB cache blocks (zero double-allocation!)
                    InputStream data = r.body().byteStream();
                    int remaining = count;
                    long curOffset = first;
                    boolean firstBlock = true;

                    while (remaining > 0) {
                        int blockLen = Math.min(BLOCK, remaining);
                        byte[] block = new byte[blockLen];
                        if (firstBlock) {
                            int prefix = Math.min(512, blockLen);
                            readFullyTracked(data, block, 0, prefix);
                            String sniff =
                                new String(block, 0, prefix, StandardCharsets.UTF_8)
                                    .replace("\ufeff", "")
                                    .trim()
                                    .toLowerCase(Locale.ROOT);
                            if (sniff.startsWith("<html")
                                || sniff.startsWith("<!doctype html")
                                || sniff.startsWith("<form")) {
                                throw new IOException("HTML signature");
                            }
                            if (blockLen > prefix) {
                                readFullyTracked(data, block, prefix, blockLen - prefix);
                            }
                            firstBlock = false;
                        } else {
                            readFullyTracked(data, block, 0, blockLen);
                        }

                        synchronized (this) {
                            current(id);
                            if (size < 0) {
                                size = total;
                                etag = tag;
                            }
                            if (!usingCachedRedirect && followedRedirect) {
                                resolvedUrl = next;
                                resolvedSendAuth = auth;
                                resolvedScopedBasicAuth = scopedBasicAuth;
                                redirectCached = true;
                            }
                            putBlockLocked(curOffset, block);
                            notifyAll();
                        }

                        curOffset += blockLen;
                        remaining -= blockLen;
                    }
                    return;
                } catch (IOException | RuntimeException bad) {
                    call.cancel();
                    throw bad;
                } finally {
                    r.close();
                }
            } catch (NumberFormatException e) {
                throw new IOException("range overflow", e);
            } finally {
                synchronized (this) {
                    active.remove(call);
                }
            }
        }
        throw new IOException("Too many redirects (" + MAX_REDIRECT_HOPS + ")");
    }

    private void readFullyTracked(InputStream in, byte[] dst, int offset, int length) throws IOException {
        int got = 0;
        while (got < length) {
            int chunk = Math.min(8192, length - got);
            int n = in.read(dst, offset + got, chunk);
            if (n < 0) throw new EOFException("truncated range body");
            if (n > 0) {
                got += n;
                recordDownloadedBytes(n);
            }
        }
    }
}
