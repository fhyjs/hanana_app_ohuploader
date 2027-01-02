package org.eu.hanana.reimu.app.webui.ohuploader.nicovideo;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.eu.hanana.reimu.app.webui.ohuploader.config.ConfigCore;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * niconico 视频下载封装，实际下载与元数据解析交给 yt-dlp 子进程完成。
 * 相关配置见 ConfigCore.Config 的 nico_ytdlp / nico_proxy / nico_cookies。
 */
public class NicoDownloader {
    private static final Pattern NICO_ID = Pattern.compile(
            "^(sm|nm|so|ax|ca|cd|cw|fx|ig|na|om|sd|sk|yk|yo|za|zb|zc|zd|ze|nl|ch|lv|ss)\\d+$",
            Pattern.CASE_INSENSITIVE);

    public NicoDownloader() {
    }

    /**
     * 支持 sm9、sm9 完整链接、nico.ms 短链以及纯数字，统一成 sm 号。
     */
    public static String normalize(String input) {
        if (input == null) throw new IllegalArgumentException("缺少sm号");
        String s = input.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("缺少sm号");
        String lower = s.toLowerCase(Locale.ROOT);
        int idx;
        if ((idx = lower.indexOf("nicovideo.jp/watch/")) >= 0) {
            s = s.substring(idx + "nicovideo.jp/watch/".length());
        } else if ((idx = lower.indexOf("nico.ms/")) >= 0) {
            s = s.substring(idx + "nico.ms/".length());
        }
        s = s.split("[?#/\\s]")[0].trim();
        if (s.matches("\\d+")) s = "sm" + s;
        if (!NICO_ID.matcher(s).matches()) {
            throw new IllegalArgumentException("无效的sm号: " + input);
        }
        return s.toLowerCase(Locale.ROOT);
    }

    /**
     * 调 yt-dlp -J 拿元数据（title/description/tags/thumbnail/duration/formats 等）。
     */
    public static JsonObject fetchInfo(String id) throws IOException, InterruptedException {
        return fetchInfo(id, null);
    }

    public static JsonObject fetchInfo(String id, String userSession) throws IOException, InterruptedException {
        String vid = normalize(id);
        List<String> cmd = baseCommand();
        cmd.add("--dump-single-json");
        cmd.add("--no-warnings");
        cmd.add("--no-playlist");
        File userCookie = writeCookieFile(userSession);
        try {
            addCookies(cmd, userCookie);
            cmd.add("https://www.nicovideo.jp/watch/" + vid);
            Captured result = runCapture(cmd, 120);
            if (result.exitCode != 0) {
                throw new IOException("获取niconico视频信息失败: " + tail(result.stderr.isEmpty() ? result.stdout : result.stderr));
            }
            return JsonParser.parseString(result.stdout).getAsJsonObject();
        } finally {
            if (userCookie != null) {
                //noinspection ResultOfMethodCallIgnored
                userCookie.delete();
            }
        }
    }

    /**
     * 下载视频并合并为 mp4。format 为空或 best 时使用 yt-dlp 的最高画质组合。
     */
    public static void download(String id, String format, File outFile, Consumer<String> log, LongConsumer progress)
            throws IOException, InterruptedException {
        download(id, format, outFile, null, log, progress);
    }

    public static void download(String id, String format, File outFile, String userSession, Consumer<String> log, LongConsumer progress)
            throws IOException, InterruptedException {
        String vid = normalize(id);
        String fmt = format == null || format.isBlank() || "best".equals(format) ? "bestvideo+bestaudio/best" : format;
        List<String> cmd = baseCommand();
        cmd.add("--no-warnings");
        cmd.add("--no-playlist");
        cmd.add("--newline");
        cmd.add("--progress-template");
        cmd.add("download:PRG %(progress.downloaded_bytes)s %(progress.total_bytes)s %(progress.total_bytes_estimate)s");
        cmd.add("-f");
        cmd.add(fmt);
        cmd.add("--merge-output-format");
        cmd.add("mp4");
        String ffmpeg = ConfigCore.Config.ffmpeg;
        if (ffmpeg != null && !ffmpeg.isBlank()) {
            int slash = Math.max(ffmpeg.lastIndexOf('/'), ffmpeg.lastIndexOf('\\'));
            if (slash > 0) {
                cmd.add("--ffmpeg-location");
                cmd.add(ffmpeg.substring(0, slash));
            }
        }
        cmd.add("-o");
        cmd.add(outFile.getAbsolutePath());
        File userCookie = writeCookieFile(userSession);
        try {
            addCookies(cmd, userCookie);
            cmd.add("https://www.nicovideo.jp/watch/" + vid);
            runDownload(cmd, progress, log);
        } finally {
            if (userCookie != null) {
                //noinspection ResultOfMethodCallIgnored
                userCookie.delete();
            }
        }
    }

    private static void runDownload(List<String> cmd, LongConsumer progress, Consumer<String> log)
            throws IOException, InterruptedException {
        Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String lastError = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("PRG ")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 4 && progress != null) {
                        long total = Math.max(parseLong(parts[2]), parseLong(parts[3]));
                        if (total > 0) {
                            long done = parseLong(parts[1]);
                            long pct = Math.max(0, Math.min(100, done * 100 / total));
                            progress.accept(pct);
                        }
                    }
                } else if (line.startsWith("[Merger]") || line.contains("Merging formats")
                        || line.startsWith("ERROR") || line.contains("ERROR:")) {
                    if (log != null) log.accept(line);
                    if (line.contains("ERROR")) lastError = line;
                }
            }
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IOException("niconico视频下载失败" + (lastError != null ? ": " + lastError : " (退出码 " + exitCode + ")"));
            }
        }
        if (progress != null) progress.accept(100);
    }

    /**
     * 通过配置的代理抓取小文件（如封面图）。
     */
    public static byte[] fetchBytes(String url) throws IOException {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS);
        String proxyUrl = ConfigCore.Config.nico_proxy;
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            URI proxyUri = URI.create(proxyUrl.trim());
            String host = proxyUri.getHost();
            int port = proxyUri.getPort();
            if (host == null || port <= 0) {
                throw new IllegalArgumentException("nico_proxy 格式应为 socks5h://host:port 或 http://host:port");
            }
            String scheme = proxyUri.getScheme() == null ? "" : proxyUri.getScheme().toLowerCase(Locale.ROOT);
            Proxy.Type proxyType = scheme.startsWith("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
            builder.proxy(new Proxy(proxyType, InetSocketAddress.createUnresolved(host, port)));
        }
        OkHttpClient client = builder.build();
        try (Response response = client.newCall(new Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                .build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("下载niconico封面失败: HTTP " + response.code());
            ResponseBody body = response.body();
            return body == null ? new byte[0] : body.bytes();
        }
    }

    public static String guessMime(byte[] bytes) {
        if (bytes != null && bytes.length >= 4
                && (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes != null && bytes.length >= 3
                && (bytes[0] & 0xff) == 0xFF && (bytes[1] & 0xff) == 0xD8) {
            return "image/jpeg";
        }
        return "image/jpeg";
    }

    private static List<String> baseCommand() {
        List<String> cmd = new ArrayList<>();
        String bin = ConfigCore.Config.nico_ytdlp;
        cmd.add(bin == null || bin.isBlank() ? "yt-dlp" : bin.trim());
        String proxy = ConfigCore.Config.nico_proxy;
        if (proxy != null && !proxy.isBlank()) {
            cmd.add("--proxy");
            cmd.add(proxy.trim());
        }
        return cmd;
    }

    /**
     * 把登录得到的 user_session 写成 yt-dlp 可读的 Netscape cookies 文件。
     */
    private static File writeCookieFile(String userSession) throws IOException {
        if (userSession == null || userSession.isBlank()) return null;
        String value = userSession.replace("\r", "").replace("\n", "").replace("\t", "").trim();
        if (value.isEmpty()) return null;
        File file = File.createTempFile("nico_user_", ".txt");
        String content = "# Netscape HTTP Cookie File\n"
                + ".nicovideo.jp\tTRUE\t/\tTRUE\t4102444800\tuser_session\t" + value + "\n";
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 优先使用用户登录的会话，否则退回配置文件里指定的 cookies 文件。
     */
    private static void addCookies(List<String> cmd, File userCookie) {
        if (userCookie != null) {
            cmd.add("--cookies");
            cmd.add(userCookie.getAbsolutePath());
            return;
        }
        String cookies = ConfigCore.Config.nico_cookies;
        if (cookies != null && !cookies.isBlank()) {
            cmd.add("--cookies");
            cmd.add(cookies.trim());
        }
    }

    private static Captured runCapture(List<String> cmd, long timeoutSeconds) throws IOException, InterruptedException {
        File errFile = File.createTempFile("nico_ytdlp_", ".err");
        try {
            Process process = new ProcessBuilder(cmd).redirectError(errFile).start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = process.getInputStream()) {
                    in.transferTo(out);
                } catch (IOException ignored) {
                }
            });
            reader.start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) process.destroyForcibly();
            reader.join(5000);
            int exitCode = finished ? process.exitValue() : -1;
            String stderr = Files.readString(errFile.toPath(), StandardCharsets.UTF_8);
            return new Captured(exitCode, out.toString(StandardCharsets.UTF_8), stderr);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            errFile.delete();
        }
    }

    private static long parseLong(String s) {
        try {
            return Math.round(Double.parseDouble(s));
        } catch (Exception e) {
            return 0;
        }
    }

    private static String tail(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 500 ? t.substring(t.length() - 500) : t;
    }

    private static class Captured {
        final int exitCode;
        final String stdout;
        final String stderr;

        Captured(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }
}
