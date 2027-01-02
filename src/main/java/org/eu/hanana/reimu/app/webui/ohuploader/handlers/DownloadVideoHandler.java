package org.eu.hanana.reimu.app.webui.ohuploader.handlers;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import okhttp3.*;
import okio.BufferedSink;

import org.apache.logging.log4j.LogManager;
import org.eu.hanana.reimu.app.webui.ohuploader.Util;
import org.eu.hanana.reimu.app.webui.ohuploader.config.ConfigCore;
import org.eu.hanana.reimu.app.webui.ohuploader.nicovideo.NicoDownloader;
import org.eu.hanana.reimu.app.webui.ohuploader.util.BiliPlaybackData;
import org.eu.hanana.reimu.app.webui.ohuploader.util.BiliPlaybackUtil;
import org.eu.hanana.reimu.app.webui.ohuploader.util.OttohubApiUtil;
import org.eu.hanana.reimu.app.webui.ohuploader.util.TimerLoopThread;
import org.eu.hanana.reimu.lib.ottohub.api.OttohubApi;
import org.eu.hanana.reimu.lib.ottohub.api.creator.VideoDraftResult;
import org.eu.hanana.reimu.lib.ottohub.api.video.VideoPresignedResult;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.eu.hanana.reimu.webui.handler.AbstractPathHandler;
import org.eu.hanana.reimu.webui.session.User;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;
import reactor.netty.http.server.WebsocketServerSpec;
import reactor.netty.http.websocket.WebsocketOutbound;
import reactor.util.function.Tuple2;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;

import static org.eu.hanana.reimu.app.webui.ohuploader.util.SystemInfoGenerator.generateSystemInfo;

public class DownloadVideoHandler extends AbstractEasyPathHandler {
    @Override
    protected String getPath() {
        return "/data/ohupd/do_upload";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return httpServerResponse.sendWebsocket((inbound, outbound) -> Mono.<Void>create(voidMonoSink -> {
            final Runner runner = new Runner(new OutCtrl() {
                @Override
                public void sendString(String string) {
                    outbound.sendString(Mono.just(string)).then().subscribe();
                }

                @Override
                public void sendClose() {
                    outbound.sendClose().subscribe();
                }
            }, webUi.getSessionManage().getUser(httpServerRequest));
            var tmp = new StringBuilder();
            inbound.receive()  // 获取接收到的帧
                    .map(TextWebSocketFrame::new)
                    .doOnNext(frame -> {
                        var text = frame.text();
                        if (tmp.toString().isEmpty()&&text.startsWith("{")&&!text.endsWith("}")){
                            tmp.append(text);
                        }else if (!tmp.toString().isEmpty()&&!text.endsWith("}")&&!text.startsWith("{")){
                            tmp.append(text);
                        }else if (!tmp.toString().isEmpty()&&text.endsWith("}")&&!text.startsWith("}")){
                            tmp.append(text);
                            runner.input(JsonParser.parseString(tmp.toString()));
                            tmp.delete(0,tmp.length()-1);
                        }else if (text.startsWith("{")&&text.endsWith("}")){
                            runner.input(JsonParser.parseString(text));
                        }else {
                            voidMonoSink.success();
                        }
                        //runner.input(JsonParser.parseString(message.text()));
                    }).doOnError(throwable -> {
                        throw new RuntimeException(throwable);
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .subscribe();
        }).subscribeOn(Schedulers.boundedElastic()), WebsocketServerSpec.builder().maxFramePayloadLength(2097152).build());
    }
    public interface OutCtrl{
        void sendString(String string);
        void sendClose();
    }
    public static class Runner implements Runnable{
        private static final char[] PUNCTUATION_MARKS = new char[]{
                '!', '"', '#', '$', '%', '&', '\'', '(', ')', '*', '+', ',', '-', '.', '/', ':', ';', '<', '=', '>', '?', '@', '[', '\\', ']', '^', '_', '`', '{', '|', '}', '~', '—',
                '！', '“', '”', '＃', '￥', '％', '＆', '’', '（', '）', '＊', '＋', '，', '－', '．', '／', '：', '；', '＜', '＝', '＞', '？', '＠', '［', '＼', '］', '＾', '＿', '｀', '｛', '｜', '｝', '～',
                '。', '，', '！', '；', '：', '（', '）', '［', '］', '｛', '｝', '⋯', '﹐', '﹑', '。', '、', '〃', '〝', '〞', '〟', '﹔', '﹕', '﹖', '﹗', '「', '」', '『', '』', '【', '】', '〝', '〞',
                '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200A', '\u200B', '\u2028', '\u2029', '\u202F', '\u205F', '\u2060'
        };

        private final OutCtrl outCtrl;
        private final User user;
        private JsonObject args = null;
        public Throwable error = null;
        public Runner(OutCtrl outCtrl, User user){
            this.outCtrl=outCtrl;
            sendOpString("msg",generateSystemInfo().replace("\n","<br/>"));
            outCtrl.sendString("{\"op\":\"status\",\"data\":\"waiting\"}");
            outCtrl.sendString(String.format("{\"op\":\"msg\",\"data\":\"%s\"}","server:等待客户端发送数据"));
            sendOpString("start_pre","");
            this.user=user;
        }

        public void input(JsonElement jsonElement) {
            this.input(jsonElement,true);
        }
        public void input(JsonElement jsonElement,boolean run) {
            var jo = jsonElement.getAsJsonObject();
            var op = jo.get("op").getAsString();
            if (op.equals("start")){
                if (args!=null) return;
                args=jo.get("data").getAsJsonObject();
                if (run) {
                    new Thread(this).start();
                }
            }
        }
        protected void sendOpString(String op,String data){
            JsonObject jsonObject = new JsonObject();
            jsonObject.addProperty("op",op);
            jsonObject.addProperty("data",data);
            outCtrl.sendString(jsonObject.toString());
        }

        @Override
        public void run() {
            var tmpFiles = new ArrayList<File>();
            try {
                if (isNico()) {
                    runNico(tmpFiles);
                    return;
                }
                sendOpString("status","准备中");
                sendOpString("progress","99%");
                sendOpString("msg","数据已接收");
                sendOpString("msg","avid: "+args.get("aid").getAsString());
                sendOpString("msg","cid: "+args.get("cid").getAsString());
                sendOpString("msg","清晰度: "+args.get("qn").getAsString());
                BufferedImage pic = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(args.get("pic").getAsString().split(",")[1])));
                var title = args.get("title").getAsString();
                var desc = args.get("desc").getAsString();
                var qn = args.get("qn").getAsString();
                var sessData = "";
                if (user.data.has("bilibili_sess")){
                    sessData=user.data.get("bilibili_sess").getAsString();
                }
                var tags = new HashSet<String>();
                for (JsonElement jsonElement : args.get("tags").getAsJsonArray()) {
                    tags.add(jsonElement.getAsString());
                }
                var punctuationMarks = PUNCTUATION_MARKS;
                if (tags.size()>10){
                    throw new IllegalArgumentException("标签数量限制笑传之超超标");
                }
                for (String tag : tags) {
                    if (tag.isBlank()) throw new IllegalArgumentException("有空标签");
                    if (tag.length()>20) throw new IllegalArgumentException("那我希望你的退役时间和你的标签一样长");
                    for (char c : punctuationMarks) {
                        if (tag.indexOf(c) != -1) {
                            throw new IllegalArgumentException("标签有非法字符\\n牢内");
                        }
                    }
                }
                if (title.length()>=ConfigCore.Config.title_length)throw new IllegalArgumentException("标题太长了");
                if (desc.length()>=ConfigCore.Config.intro_length)throw new IllegalArgumentException("简介太长了");
                var picImage = new ByteArrayOutputStream();
                ImageIO.write(pic,"jpg",picImage);
                if (picImage.size()> 1048576) throw new IllegalArgumentException("封面过大");
                sendOpString("msg","封面(bytes): "+picImage.size());
                if (!args.has("right")) throw new IllegalArgumentException("未选择版权");
                var right = String.valueOf(args.get("right").getAsInt());
                if (!args.has("type")) throw new IllegalArgumentException("未选择类型");
                var type = String.valueOf(args.get("type").getAsInt());
                sendOpString("msg","获取视频元数据...");
                String vurl;
                String aurl;
                long size;
                BiliPlaybackData playbackData;
                var login=!sessData.isEmpty();
                try(var httpClient = HttpClient.newHttpClient()){
//                    HttpRequest request = HttpRequest.newBuilder()
//                            .uri(URI.create("https://api.bilibili.com/x/player/playurl?cid="+args.get("cid").getAsString()+"&avid="+args.get("aid").getAsString()+"&fnval=1&qn="+qn))
//                            .method("GET", HttpRequest.BodyPublishers.noBody())
//                            .build();
//                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
//                    JsonObject asJsonObject = JsonParser.parseString(response.body()).getAsJsonObject();
//                    vurl = asJsonObject.get("data").getAsJsonObject().get("durl").getAsJsonArray().get(0).getAsJsonObject().get("url").getAsString();
//                    size = asJsonObject.get("data").getAsJsonObject().get("durl").getAsJsonArray().get(0).getAsJsonObject().get("size").getAsBigInteger().longValue();
                    Tuple2<String, List<BiliPlaybackData>> data;
                    if (login){
                        data=BiliPlaybackUtil.getDashPlaybackData(httpClient,sessData,"avid",args.get("aid").getAsString(),args.get("cid").getAsString());
                    }else {
                        data=BiliPlaybackUtil.getMp4PlaybackData(httpClient,"avid",args.get("aid").getAsString(),args.get("cid").getAsString());
                    }
                    Map<String,BiliPlaybackData> playbackDataMap = data.getT2().stream()
                            .collect(Collectors.collectingAndThen(
                                Collectors.toMap(u -> u.qn, u -> u, (a, b) -> a), // 如果重复取第一个
                                m -> m.values().stream()
                             )).collect(Collectors.toMap(biliPlaybackData -> String.valueOf(biliPlaybackData.qn),biliPlaybackData -> biliPlaybackData));
                    if (playbackDataMap.containsKey(qn)){
                        playbackData=playbackDataMap.get(qn);
                    }else {
                        var lQn = 0;
                        for (String s : playbackDataMap.keySet()) {
                            lQn=Math.max(Integer.parseInt(s),lQn);
                        }
                        playbackData=playbackDataMap.get(String.valueOf(lQn));
                    }
                    sendOpString("msg","最终命中清晰度: "+playbackData.qn);
                    aurl= playbackData.audioUrl;
                    vurl= playbackData.videoUrl;
                    size= playbackData.size;
                }

                Tuple2<String, List<BiliPlaybackData>> data;

                sendOpString("msg",vurl);
                sendOpString("status", "下载视频");
                if (size> 104857600 * 2) throw new IllegalStateException("视频大于200MB,请降低清晰度或手动上传");
                try(var httpClient = HttpClient.newHttpClient()){
                    var dir= new File("tmp/ohupd");
                    if (!dir.exists()) dir.mkdirs();

                    var fileV = new File(dir, Util.generateRandomString(10)+(playbackData.isDash?".m4s":".mp4"));
                    tmpFiles.add(fileV);
                    dlFile(vurl,httpClient,fileV,size);
                    var outFile = Util.generateRandomString(10)+".mp4";
                    tmpFiles.add(new File(dir,outFile));
                    if (playbackData.isDash) {
                        sendOpString("msg","哇袄！这是DASH格式视频！！需要进行神秘操作！先来ccb吧");
                        var fileA = new File(dir, Util.generateRandomString(10) + ".m4s");
                        tmpFiles.add(fileA);
                        dlFile(aurl,httpClient,fileA,playbackData.sizeA);

                        // 构建命令
                        String[] command = {
                                ConfigCore.Config.ffmpeg,
                                "-i", fileA.getName(),
                                "-i", fileV.getName(),
                                "-c:v", "copy",
                                "-c:a", "copy",
                                "-f", "mp4",
                                outFile
                        };

                        ProcessBuilder pb = new ProcessBuilder(command);
                        pb.directory(dir); // 设置运行目录
                        pb.redirectErrorStream(true); // 合并 stderr 到 stdout

                        try {
                            Process process = pb.start();
                            // 异步线程读取输出
                            new Thread(() -> {
                                try (BufferedReader reader = new BufferedReader(
                                        new InputStreamReader(process.getInputStream()))) {
                                    String line;
                                    while ((line = reader.readLine()) != null) {
                                        sendOpString("msg","[ffmpeg] " + line);
                                    }
                                } catch (IOException e) {
                                    e.printStackTrace();
                                }
                            }).start();
                            int exitCode = process.waitFor(); // 等待执行完成
                            sendOpString("msg","ffmpeg 执行结束，退出码: " + exitCode);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }

                    var finalFile = playbackData.isDash ? new File(dir, outFile) : fileV;
                    uploadToOttohub(title, desc, tags, right, type, picImage.toByteArray(), finalFile, getVideoDuration(finalFile));
                }

            }catch (Throwable e){
                sendOpString("error", Base64.getEncoder().encodeToString(e.toString().getBytes(StandardCharsets.UTF_8)));
                sendOpString("status", "发生错误,按返回上一步调整设置");
                e.printStackTrace();
                error=e;
            }finally {
                outCtrl.sendClose();
                for (File tmpFile : tmpFiles) {
                    if (tmpFile.exists()){
                        tmpFile.delete();
                    }
                }
            }
        }

        private boolean isNico() {
            return args != null && args.has("platform") && "niconico".equals(args.get("platform").getAsString());
        }

        private void runNico(List<File> tmpFiles) throws Exception {
            sendOpString("status", "准备中");
            sendOpString("progress", "99%");
            sendOpString("msg", "数据已接收");
            var vid = NicoDownloader.normalize(args.get("vid").getAsString());
            var format = args.has("format") ? args.get("format").getAsString() : "best";
            sendOpString("msg", "niconico: " + vid);
            sendOpString("msg", "清晰度: " + format);
            BufferedImage pic = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(args.get("pic").getAsString().split(",")[1])));
            var title = args.get("title").getAsString();
            var desc = args.get("desc").getAsString();
            var tags = new HashSet<String>();
            for (JsonElement jsonElement : args.get("tags").getAsJsonArray()) {
                String tag = sanitizeTag(jsonElement.getAsString());
                if (!tag.isEmpty()) tags.add(tag);
            }
            if (tags.size() > 10) {
                throw new IllegalArgumentException("标签数量限制笑传之超超标");
            }
            for (String tag : tags) {
                if (tag.length() > 20) throw new IllegalArgumentException("那我希望你的退役时间和你的标签一样长");
            }
            if (title.length() >= ConfigCore.Config.title_length) throw new IllegalArgumentException("标题太长了");
            if (desc.length() >= ConfigCore.Config.intro_length) throw new IllegalArgumentException("简介太长了");
            var picImage = new ByteArrayOutputStream();
            ImageIO.write(pic, "jpg", picImage);
            if (picImage.size() > 1048576) throw new IllegalArgumentException("封面过大");
            sendOpString("msg", "封面(bytes): " + picImage.size());
            if (!args.has("right")) throw new IllegalArgumentException("未选择版权");
            var right = String.valueOf(args.get("right").getAsInt());
            if (!args.has("type")) throw new IllegalArgumentException("未选择类型");
            var type = String.valueOf(args.get("type").getAsInt());

            sendOpString("status", "下载视频");
            var dir = new File("tmp/ohupd");
            if (!dir.exists()) dir.mkdirs();
            var outFile = new File(dir, Util.generateRandomString(10) + ".mp4");
            tmpFiles.add(outFile);
            String userSession = "";
            if (user != null && user.data.has("niconico_sess") && !user.data.get("niconico_sess").isJsonNull()) {
                userSession = user.data.get("niconico_sess").getAsString();
            }
            NicoDownloader.download(vid, format, outFile, userSession, msg -> sendOpString("msg", msg),
                    pct -> sendOpString("progress", String.valueOf(pct)));
            long size = outFile.length();
            sendOpString("msg", "下载完成,大小(bytes): " + size);
            if (size > 104857600L * 2) throw new IllegalStateException("视频大于200MB,请降低清晰度或手动上传");
            long duration = 0;
            if (args.has("duration")) {
                try {
                    duration = args.get("duration").getAsLong();
                } catch (Exception ignored) {
                }
            }
            if (duration <= 0) duration = probeFileDuration(outFile);
            uploadToOttohub(title, desc, tags, right, type, picImage.toByteArray(), outFile, duration);
        }

        private static String sanitizeTag(String raw) {
            if (raw == null) return "";
            String tag = raw.trim();
            for (char c : PUNCTUATION_MARKS) {
                tag = tag.replace(String.valueOf(c), "");
            }
            tag = tag.trim();
            if (tag.length() > 20) tag = tag.substring(0, 20);
            return tag;
        }

        private void uploadToOttohub(String title, String desc, Set<String> tags, String right, String type, byte[] coverBytes, File videoFile, long duration) throws IOException {
            sendOpString("status", "上传中");
            sendOpString("msg", "开始上传");
            OttohubApi api = OttohubApiUtil.create(user);
            // 封面：预签名直传
            VideoPresignedResult coverPre = api.getVideoApi().cover_presigned("jpg");
            if (!coverPre.isSuccess()) throw new IllegalStateException("获取封面上传地址失败: " + coverPre.getMessage());
            if (coverPre.max_file_size > 0 && coverBytes.length > coverPre.max_file_size) throw new IllegalStateException("封面超过大小限制");
            put(api.getHttpClient(), coverPre.url, coverBytes, "image/jpeg", written -> sendOpString("progress", String.valueOf(written * 5.0 / Math.max(1, coverBytes.length))));
            sendOpString("msg", "封面已上传");
            // 视频：预签名直传 / 分片上传
            String videoPath = uploadVideo(api, videoFile);
            sendOpString("msg", "视频已上传: " + videoPath);
            // 创建并发布草稿
            Map<String, Object> draft = new LinkedHashMap<>();
            draft.put("title", title);
            draft.put("intro", desc);
            draft.put("type", Integer.parseInt(right));
            draft.put("category", Integer.parseInt(type));
            draft.put("tags", new ArrayList<>(tags));
            draft.put("video_url", videoPath);
            draft.put("cover_url", coverPre.path);
            if (duration > 0) draft.put("duration", duration);
            draft.put("is_gore", 0);
            api.getCreatorApi().delete_video_draft();
            VideoDraftResult created = api.getCreatorApi().create_video_draft(draft);
            if (!created.isSuccess()) throw new IllegalStateException("创建视频草稿失败: " + created.getMessage());
            VideoDraftResult published = api.getCreatorApi().publish_video_draft();
            if (!published.isSuccess()) throw new IllegalStateException("发布视频失败: " + published.getMessage());
            sendOpString("progress", "100");
            sendOpString("msg", "发布成功, vid: " + published.vid);
            sendOpString("success", "ok");
        }

        private String uploadVideo(OttohubApi api, File file) throws IOException {
            long size = file.length();
            int partCount = calcPartCount(size);
            sendOpString("msg", "上传方式: " + (partCount < 2 ? "直传" : "分片 x" + partCount));
            if (partCount < 2) {
                VideoPresignedResult pre = api.getVideoApi().video_presigned("mp4");
                if (!pre.isSuccess()) throw new IllegalStateException("获取视频上传地址失败: " + pre.getMessage());
                if (pre.max_file_size > 0 && size > pre.max_file_size) throw new IllegalStateException("视频超过大小限制");
                byte[] bytes;
                try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                    bytes = new byte[(int) size];
                    raf.readFully(bytes);
                }
                put(api.getHttpClient(), pre.url, bytes, "video/mp4", written -> sendOpString("progress", String.valueOf(5.0 + written * 95.0 / Math.max(1, size))));
                return pre.path;
            }
            VideoPresignedResult pre = api.getVideoApi().video_presigned_multipart("mp4", partCount);
            if (!pre.isSuccess()) throw new IllegalStateException("获取分片上传地址失败: " + pre.getMessage());
            if (pre.max_file_size > 0 && size > pre.max_file_size) throw new IllegalStateException("视频超过大小限制");
            List<Map<?, ?>> partUrls = new ArrayList<>();
            for (Object o : pre.parts) partUrls.add((Map<?, ?>) o);
            partUrls.sort(Comparator.comparingInt(m -> ((Number) m.get("part_number")).intValue()));
            int actualCount = partUrls.size();
            if (actualCount < 2) throw new IllegalStateException("分片数量异常: " + actualCount);
            long minPart = pre.min_part_size > 0 ? pre.min_part_size : 5242880L;
            long maxPart = Math.max(minPart, (size - 1) / (actualCount - 1));
            long even = (size + actualCount - 1) / actualCount;
            long chunk = Math.min(Math.max(minPart, even), maxPart);
            List<Map<String, Object>> parts = new ArrayList<>();
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                long offset = 0;
                for (int i = 0; i < actualCount; i++) {
                    long len = (i == actualCount - 1) ? size - offset : chunk;
                    byte[] buf = new byte[(int) len];
                    raf.seek(offset);
                    raf.readFully(buf);
                    Map<?, ?> part = partUrls.get(i);
                    int partNumber = ((Number) part.get("part_number")).intValue();
                    String partUrl = (String) part.get("url");
                    final long base = offset;
                    String etag = put(api.getHttpClient(), partUrl, buf, "video/mp4", written -> sendOpString("progress", String.valueOf(5.0 + (base + written) * 95.0 / Math.max(1, size))));
                    if (etag == null || etag.isEmpty()) throw new IOException("分片上传未返回 ETag");
                    Map<String, Object> partInfo = new LinkedHashMap<>();
                    partInfo.put("part_number", partNumber);
                    partInfo.put("etag", etag);
                    parts.add(partInfo);
                    offset += len;
                }
            }
            VideoPresignedResult completed = api.getVideoApi().multipart_complete(pre.file_name, pre.upload_id, parts);
            if (!completed.isSuccess()) throw new IllegalStateException("合并分片失败: " + completed.getMessage());
            return completed.path;
        }

        private static volatile boolean useCurlUpload = false;

        private static String put(OkHttpClient client, String url, byte[] bytes, String contentType, LongConsumer onWrote) throws IOException {
            if (!useCurlUpload) {
                try {
                    return putOkHttp(client, url, bytes, contentType, onWrote);
                } catch (IOException e) {
                    // 部分 JDK（如 GraalVM 25）在 R2 预签名域名上 TLS 握手会被重置，退回系统 curl
                    useCurlUpload = true;
                }
            }
            return putCurl(url, bytes, contentType, onWrote);
        }

        private static String putOkHttp(OkHttpClient client, String url, byte[] bytes, String contentType, LongConsumer onWrote) throws IOException {
            RequestBody body = new RequestBody() {
                @Override
                public MediaType contentType() {
                    return MediaType.parse(contentType);
                }

                @Override
                public long contentLength() {
                    return bytes.length;
                }

                @Override
                public void writeTo(BufferedSink sink) throws IOException {
                    int chunkSize = 65536;
                    int written = 0;
                    while (written < bytes.length) {
                        int n = Math.min(chunkSize, bytes.length - written);
                        sink.write(bytes, written, n);
                        written += n;
                        if (onWrote != null) onWrote.accept(written);
                    }
                }
            };
            Request request = new Request.Builder().url(url).put(body).build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful()) throw new IOException("直传对象存储失败（HTTP " + response.code() + "）");
                String etag = response.header("ETag");
                return etag == null ? null : etag.trim();
            }
        }

        private static String putCurl(String url, byte[] bytes, String contentType, LongConsumer onWrote) throws IOException {
            File dir = new File("tmp/ohupd");
            if (!dir.exists()) dir.mkdirs();
            File bodyFile = new File(dir, "up_" + Util.generateRandomString(10) + ".bin");
            File headFile = new File(dir, "up_" + Util.generateRandomString(10) + ".hdr");
            File respFile = new File(dir, "up_" + Util.generateRandomString(10) + ".resp");
            try {
                Files.write(bodyFile.toPath(), bytes);
                Process process = new ProcessBuilder("curl", "-sS", "--max-time", "600",
                        "-T", bodyFile.getAbsolutePath(),
                        "-D", headFile.getAbsolutePath(),
                        "-o", respFile.getAbsolutePath(),
                        "-w", "%{http_code}",
                        "-H", "Content-Type: " + contentType,
                        url).redirectErrorStream(true).start();
                String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                int exit = process.waitFor();
                if (exit != 0) throw new IOException("curl 上传失败: " + out);
                String codeStr = out;
                int idx = codeStr.lastIndexOf('\n');
                if (idx >= 0) codeStr = codeStr.substring(idx + 1).trim();
                int code;
                try {
                    code = Integer.parseInt(codeStr);
                } catch (NumberFormatException e) {
                    code = -1;
                }
                if (code < 200 || code >= 300) throw new IOException("上传到对象存储失败（HTTP " + codeStr + "）");
                if (onWrote != null) onWrote.accept(bytes.length);
                String etag = null;
                if (headFile.exists()) {
                    for (String line : Files.readAllLines(headFile.toPath(), StandardCharsets.UTF_8)) {
                        if (line.toLowerCase().startsWith("etag:")) {
                            etag = line.substring(5).trim();
                            break;
                        }
                    }
                }
                return etag;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("curl 上传被中断", e);
            } finally {
                bodyFile.delete();
                headFile.delete();
                respFile.delete();
            }
        }

        private static int calcPartCount(long size) {
            final long minPartSize = 5242880L;
            final long maxPartSize = 8388608L;
            if (size <= minPartSize) return 1;
            long count = Math.min(100, (size - 1) / minPartSize + 1);
            if (count < 2) return 1;
            long minCount = Math.max(2, (size + maxPartSize - 1) / maxPartSize);
            return (int) Math.min(count, minCount);
        }

        private long getVideoDuration(File file) {
            long duration = 0;
            if (!isNico()) {
                try (HttpClient httpClient = HttpClient.newHttpClient()) {
                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create("https://api.bilibili.com/x/web-interface/view?aid=" + args.get("aid").getAsString()))
                            .header("Referer", "https://bilibili.com/")
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                            .method("GET", HttpRequest.BodyPublishers.noBody())
                            .build();
                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                    JsonObject data = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("data");
                    if (data != null) {
                        String cid = args.get("cid").getAsString();
                        if (data.has("pages")) {
                            for (JsonElement p : data.getAsJsonArray("pages")) {
                                JsonObject page = p.getAsJsonObject();
                                if (page.has("cid") && cid.equals(page.get("cid").getAsString()) && page.has("duration")) {
                                    duration = page.get("duration").getAsLong();
                                }
                            }
                        }
                        if (duration <= 0 && data.has("duration")) duration = data.get("duration").getAsLong();
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            if (duration <= 0) duration = probeFileDuration(file);
            sendOpString("msg", "视频时长: " + duration + "s");
            return duration;
        }

        private long probeFileDuration(File file) {
            long duration = 0;
            try {
                Process process = new ProcessBuilder(ConfigCore.Config.ffmpeg, "-i", file.getAbsolutePath()).redirectErrorStream(true).start();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        int idx = line.indexOf("Duration: ");
                        if (idx >= 0 && line.length() >= idx + 21) {
                            String[] hms = line.substring(idx + 10, idx + 21).split(":");
                            duration = Math.round(Double.parseDouble(hms[0]) * 3600 + Double.parseDouble(hms[1]) * 60 + Double.parseDouble(hms[2]));
                            break;
                        }
                    }
                }
                process.waitFor();
            } catch (Exception e) {
                e.printStackTrace();
            }
            return duration;
        }

        private void dlFile(String vurl,HttpClient httpClient,File file,long size) throws IOException, InterruptedException {
            sendOpString("msg", file+"文件大小: "+size);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(vurl))
                    .method("GET", HttpRequest.BodyPublishers.noBody())
                    .header("referer","https://www.bilibili.com/")
                    .header("origin","https://www.bilibili.com/")
                    .header("user-agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                    .build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if(response.statusCode()!=200) {
                throw new IllegalStateException("Http code"+response.statusCode());
            }
            // 获取文件总大小（如果服务器支持）
            // 可能返回 -1，表示未知大小
            Thread listener=null;
            try (InputStream inputStream = response.body();
                 FileOutputStream outputStream = new FileOutputStream(file)) {

                byte[] buffer = new byte[524288]; // 8KB 缓冲区
                long downloaded = 0;
                int bytesRead;
                long startTime = System.currentTimeMillis();
                var progress = new AtomicReference<>(0d);
                listener = new TimerLoopThread<>(progress, pg -> {
                    sendOpString("progress", String.valueOf(pg*100));
                    return pg >= 1d;
                }, 200);
                listener.start();
                while ((bytesRead = inputStream.read(buffer)) != -1) {
                    outputStream.write(buffer, 0, bytesRead);
                    downloaded += bytesRead;

                    // 计算进度
                    progress.set((downloaded * 1d) / size);
                }
                listener.interrupt();
                long totalTime = System.currentTimeMillis() - startTime;
                sendOpString("msg", "下载完成,用时(ms): "+totalTime);
            }finally {
                if (listener != null) {
                    listener.interrupt();
                }
            }
        }
    }
}
