package io.pclnt.link;

import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

/** File counters are separate from setup steps and from the peer handshake timeout. */
public record LinkProgress(String message, long received, long total, double bytesPerSecond, int elapsedSeconds) {
    static LinkProgress stage(String message) {
        return new LinkProgress(message, -1, -1, 0, -1);
    }

    static LinkProgress waiting(String message, int seconds) {
        return new LinkProgress(message, -1, -1, 0, seconds);
    }

    public boolean downloading() { return received >= 0; }

    static HttpResponse.BodyHandler<Path> download(Path file, Consumer<LinkProgress> report) {
        return info -> new Download(HttpResponse.BodySubscribers.ofFile(file),
                info.headers().firstValueAsLong("Content-Length").orElse(-1), report);
    }

    // Delegate backpressure, file closing, errors and cancellation to the JDK file subscriber.
    static final class Download implements HttpResponse.BodySubscriber<Path> {
        private final HttpResponse.BodySubscriber<Path> file;
        private final long total;
        private final Consumer<LinkProgress> report;
        private long received, sampled;
        private long last = System.nanoTime();
        private double speed;

        Download(HttpResponse.BodySubscriber<Path> file, long total, Consumer<LinkProgress> report) {
            this.file = file;
            this.total = total;
            this.report = report;
        }

        @Override public CompletionStage<Path> getBody() { return file.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            publish();
            file.onSubscribe(subscription);
        }
        @Override public void onError(Throwable error) { file.onError(error); }
        @Override public void onComplete() {
            publish();
            file.onComplete();
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) received += buffer.remaining();
            file.onNext(buffers);
            if (System.nanoTime() - last >= 250_000_000L) publish();
        }

        private void publish() {
            long now = System.nanoTime();
            if (now > last && received > sampled) {
                speed = (received - sampled) * 1e9 / (now - last);
                last = now;
                sampled = received;
            }
            report.accept(new LinkProgress("正在下载联机模块……", received, total, speed, -1));
        }
    }
}
