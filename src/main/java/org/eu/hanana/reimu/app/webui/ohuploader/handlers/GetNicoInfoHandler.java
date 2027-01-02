package org.eu.hanana.reimu.app.webui.ohuploader.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.eu.hanana.reimu.app.webui.ohuploader.Util;
import org.eu.hanana.reimu.app.webui.ohuploader.nicovideo.NicoDownloader;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.util.Base64;

public class GetNicoInfoHandler extends AbstractEasyPathHandler {
    @Override
    protected String getPath() {
        return "/data/ohupd/nicoinfo.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return httpServerResponse.header("content-type", "application/json; charset=utf-8").sendString(Mono.create(stringMonoSink -> {
            try {
                String vid = NicoDownloader.normalize(Util.getQueryParam(httpServerRequest.uri(), "vid"));
                var user = webUi.getSessionManage().getUser(httpServerRequest);
                String userSession = "";
                if (user != null && user.data.has("niconico_sess") && !user.data.get("niconico_sess").isJsonNull()) {
                    userSession = user.data.get("niconico_sess").getAsString();
                }
                JsonObject info = NicoDownloader.fetchInfo(vid, userSession);
                JsonObject result = new JsonObject();
                result.addProperty("code", 0);
                result.addProperty("msg", "ok");
                JsonObject data = new JsonObject();
                String title = info.has("title") && !info.get("title").isJsonNull() ? info.get("title").getAsString() : vid;
                data.addProperty("title", title);
                data.addProperty("aid", vid);
                data.addProperty("desc", info.has("description") && !info.get("description").isJsonNull() ? info.get("description").getAsString() : "");
                data.addProperty("duration", info.has("duration") && !info.get("duration").isJsonNull() ? info.get("duration").getAsLong() : 0L);
                JsonObject owner = new JsonObject();
                owner.addProperty("mid", 0);
                owner.addProperty("name", info.has("uploader") && !info.get("uploader").isJsonNull() ? info.get("uploader").getAsString() : "");
                data.add("owner", owner);
                JsonArray pages = new JsonArray();
                JsonObject page = new JsonObject();
                page.addProperty("cid", vid);
                page.addProperty("part", title);
                pages.add(page);
                data.add("pages", pages);
                JsonObject nico = new JsonObject();
                if (info.has("tags") && info.get("tags").isJsonArray()) {
                    nico.add("tags", info.get("tags"));
                } else {
                    nico.add("tags", new JsonArray());
                }
                data.add("nico", nico);
                String thumbnail = info.has("thumbnail") && !info.get("thumbnail").isJsonNull() ? info.get("thumbnail").getAsString() : null;
                if (thumbnail != null && !thumbnail.isBlank()) {
                    byte[] bytes = NicoDownloader.fetchBytes(thumbnail);
                    data.addProperty("pic", "data:" + NicoDownloader.guessMime(bytes) + ";base64," + Base64.getEncoder().encodeToString(bytes));
                } else {
                    data.addProperty("pic", "");
                }
                result.add("data", data);
                stringMonoSink.success(result.toString());
            } catch (Throwable e) {
                JsonObject err = new JsonObject();
                err.addProperty("code", -1);
                err.addProperty("msg", e.getMessage() == null ? e.toString() : e.getMessage());
                stringMonoSink.success(err.toString());
            }
        }));
    }
}
