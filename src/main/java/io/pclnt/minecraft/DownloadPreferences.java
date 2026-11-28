package io.pclnt.minecraft;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;

/** A snapshot of the settings used by background downloads. */
public record DownloadPreferences(int files, int versions, int community, int protocol, int concurrency, boolean upgradeAuthlib) {
    public static final DownloadPreferences DEFAULTS = new DownloadPreferences(0, 0, 0, 0, 8, false);

    public DownloadPreferences(int files, int versions, int community, int protocol, int concurrency) {
        this(files, versions, community, protocol, concurrency, false);
    }

    HttpRequest.Builder configure(HttpRequest.Builder request) {
        return switch (protocol) {
            case 1 -> request.version(HttpClient.Version.HTTP_1_1);
            case 2 -> request.version(HttpClient.Version.HTTP_2);
            default -> request;
        };
    }
}
