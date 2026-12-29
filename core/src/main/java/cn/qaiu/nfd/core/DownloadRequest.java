package cn.qaiu.nfd.core;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One file to download.
 *
 * @param fileName    preferred file name; a {@code Content-Disposition} name wins when this is blank
 * @param url         direct HTTP(S) URL; empty means "ask the {@link LinkRefresher} when the task starts"
 * @param headers     request headers the share provider requires (Referer, Cookie, User-Agent ...)
 * @param directory   target directory
 * @param source      opaque data handed back to {@link LinkRefresher} when the URL expires
 * @param relativeDir folder path below {@code directory}, for example {@code "a/b"}; blank saves the
 *                    file directly in {@code directory}. Each segment is sanitised like a file name
 *                    and {@code .}/{@code ..} are dropped, so it can never escape {@code directory}.
 */
public record DownloadRequest(
        String fileName,
        String url,
        Map<String, String> headers,
        Path directory,
        Map<String, String> source,
        String relativeDir) {

    public DownloadRequest {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(directory, "directory");
        fileName = fileName == null ? "" : fileName.trim();
        headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
        source = source == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(source));
        relativeDir = relativeDir == null ? "" : relativeDir.trim();
    }

    /** Flat download straight into {@code directory}. */
    public DownloadRequest(String fileName, String url, Map<String, String> headers, Path directory,
                           Map<String, String> source) {
        this(fileName, url, headers, directory, source, "");
    }

    /** Directory the file actually lands in: {@code directory} plus the sanitised {@code relativeDir}. */
    public Path targetDirectory() {
        return Formats.resolveBelow(directory, relativeDir);
    }
}
