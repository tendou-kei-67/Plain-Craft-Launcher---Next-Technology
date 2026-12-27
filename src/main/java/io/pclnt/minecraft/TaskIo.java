package io.pclnt.minecraft;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/** Byte counts for launcher-owned transfers and file streams, scoped to the task that opened them. */
public final class TaskIo {
    private static final InheritableThreadLocal<Counter> CURRENT = new InheritableThreadLocal<>();
    private static final java.util.concurrent.ScheduledExecutorService DOWNLOAD_REQUESTS =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("pcl-nt-download-limit").factory());
    private static long downloadBytesPerSecond;
    private static long reservedUntil = System.nanoTime();

    public static final class Counter {
        private final LongAdder received = new LongAdder(), read = new LongAdder(), written = new LongAdder();
        private final LongAdder transfers = new LongAdder();
        private volatile Transfer current;
        private final LinkedHashMap<String, Step> steps = new LinkedHashMap<>();

        private String downloadStep;
        public synchronized List<Step> steps() {
            if (downloadStep == null || fileProgress() < 0) return List.copyOf(steps.values());
            return steps.values().stream().map(s -> s.id.equals(downloadStep)
                    ? new Step(s.id,s.title,Math.min(.99,fileProgress())) : s).toList();
        }

        public long received() { return received.sum(); }
        public long read() { return read.sum(); }
        public long written() { return written.sum(); }
        public int activeTransfers() { return transfers.intValue(); }
        public String file() { return current == null ? "" : current.name; }
        public double fileProgress() {
            var transfer = current;
            return transfer == null || transfer.size <= 0 ? -1 : Math.min(1, transfer.bytes.sum() / (double) transfer.size);
        }
    }

    public record Step(String id, String title, double progress) {}

    /** A negative progress denotes a queued stage. Stage updates also work from download workers. */
    public static void stage(String id, String title, int completed, int total) {
        var counter = CURRENT.get();
        if (counter == null) return;
        double progress = completed < 0 ? -1 : total <= 0 ? 0 : Math.clamp(completed / (double) total, 0, 1);
        synchronized (counter) { counter.steps.put(id, new Step(id, title, progress)); }
    }

    private record Transfer(String name, long size, LongAdder bytes) {
        Transfer(String name, long size) { this(name, size, new LongAdder()); }
    }

    private TaskIo() {}

    static void downloadStep(String id) {
        var counter = CURRENT.get();
        if (counter != null) synchronized (counter) {
            if (id != null) counter.current = null;
            counter.downloadStep = id;
        }
    }

    public static void run(Counter counter, Runnable work) {
        var previous = CURRENT.get();
        CURRENT.set(counter);
        try {
            work.run();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    public static void currentFile(Path file) {
        var counter = CURRENT.get();
        if (counter != null) counter.current = new Transfer(file.getFileName().toString(), -1);
    }

    public static synchronized void setDownloadSpeedLimit(long bytesPerSecond) {
        if (downloadBytesPerSecond == bytesPerSecond) return;
        downloadBytesPerSecond = bytesPerSecond;
        reservedUntil = System.nanoTime();
    }

    private static synchronized long reserveDownloadBytes(long bytes) {
        if (downloadBytesPerSecond <= 0) return 0;
        long now = System.nanoTime();
        if (reservedUntil - now < 0) reservedUntil = now;
        reservedUntil += Math.ceilDiv(bytes * 1_000_000_000L, downloadBytesPerSecond);
        return reservedUntil;
    }

    private static synchronized long availableDownloadDelay(long until) {
        return downloadBytesPerSecond <= 0 ? 0 : Math.max(0, until - System.nanoTime());
    }

    static synchronized boolean limitedDownload() { return downloadBytesPerSecond > 0; }

    public static HttpResponse.BodyHandler<Path> download(Path staging, Path target, OpenOption... options) {
        return download(staging, target.getFileName().toString(), options);
    }

    public static HttpResponse.BodyHandler<Path> download(Path staging, String name, OpenOption... options) {
        var handler = options.length == 0 ? HttpResponse.BodyHandlers.ofFile(staging)
                : HttpResponse.BodyHandlers.ofFile(staging, options);
        var counter = CURRENT.get();
        if (counter != null) counter.current = new Transfer(name, -1);
        return info -> {
            var transfer = new Transfer(name,
                    info.headers().firstValueAsLong("Content-Length").orElse(-1));
            if (counter != null) counter.current = transfer;
            var delegate = handler.apply(info);
            return new HttpResponse.BodySubscriber<Path>() {
                private final AtomicBoolean active = new AtomicBoolean();
                private Flow.Subscription upstream;
                private long requestAfter;
                private long demand;
                private boolean requested;
                private boolean receiving;

                @Override public CompletionStage<Path> getBody() { return delegate.getBody(); }
                @Override public void onSubscribe(Flow.Subscription subscription) {
                    upstream = subscription;
                    active.set(true);
                    if (counter != null) counter.transfers.increment();
                    delegate.onSubscribe(new Flow.Subscription() {
                        @Override public void request(long count) {
                            if (count <= 0) subscription.request(count);
                            else increaseDemand(count);
                        }
                        @Override public void cancel() {
                            finish();
                            subscription.cancel();
                        }
                    });
                }
                @Override public void onError(Throwable error) {
                    finish();
                    delegate.onError(error);
                }
                @Override public void onComplete() {
                    finish();
                    delegate.onComplete();
                }
                @Override public void onNext(List<ByteBuffer> buffers) {
                    long count = 0;
                    for (var buffer : buffers) count += buffer.remaining();
                    synchronized (this) {
                        receiving = true;
                        requested = false;
                        requestAfter = reserveDownloadBytes(count);
                    }
                    if (counter != null) counter.received.add(count);
                    delegate.onNext(buffers);
                    if (counter != null) counter.written.add(count);
                    transfer.bytes.add(count);
                    synchronized (this) {
                        receiving = false;
                        requestNext();
                    }
                }

                private synchronized void increaseDemand(long count) {
                    demand = count > Long.MAX_VALUE - demand ? Long.MAX_VALUE : demand + count;
                    requestNext();
                }

                private void requestNext() {
                    if (requested || receiving || demand == 0 || !active.get()) return;
                    requested = true;
                    if (demand != Long.MAX_VALUE) demand--;
                    long wait = availableDownloadDelay(requestAfter);
                    if (wait == 0) upstream.request(1);
                    else DOWNLOAD_REQUESTS.schedule(() -> {
                        if (active.get()) upstream.request(1);
                    }, wait, TimeUnit.NANOSECONDS);
                }

                private void finish() {
                    if (active.compareAndSet(true, false) && counter != null) counter.transfers.decrement();
                }
            };
        };
    }

    public static InputStream read(InputStream stream) {
        var counter = CURRENT.get();
        if (counter == null) return stream;
        return new FilterInputStream(stream) {
            @Override public int read() throws IOException {
                int result = in.read();
                if (result >= 0) counter.read.increment();
                return result;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                int result = in.read(bytes, offset, length);
                if (result > 0) counter.read.add(result);
                return result;
            }
        };
    }

    public static OutputStream write(OutputStream stream) {
        var counter = CURRENT.get();
        if (counter == null) return stream;
        return new FilterOutputStream(stream) {
            @Override public void write(int value) throws IOException {
                out.write(value);
                counter.written.increment();
            }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                out.write(bytes, offset, length);
                counter.written.add(length);
            }
        };
    }
}
