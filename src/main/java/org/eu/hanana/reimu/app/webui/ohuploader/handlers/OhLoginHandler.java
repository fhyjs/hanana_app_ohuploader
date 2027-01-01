package org.eu.hanana.reimu.app.webui.ohuploader.handlers;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.eu.hanana.reimu.app.webui.ohuploader.Util;
import org.eu.hanana.reimu.lib.ottohub.api.OttohubApi;
import org.eu.hanana.reimu.lib.ottohub.api.auth.LoginResult;
import org.eu.hanana.reimu.lib.ottohub.api.profile.ProfileResult;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

public class OhLoginHandler extends AbstractEasyPathHandler {
    @Override
    protected String getPath() {
        return "/data/ohupd/login.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return Util.autoContentType(httpServerResponse).sendString(Mono.create(stringMonoSink -> {
            var act = Util.getQueryParam(httpServerRequest.uri(),"act");
            if (act.equals("login")) {
                Gson gson = new Gson();
                JsonObject jsonObject = new JsonObject();
                try {
                    var un = Util.getQueryParam(httpServerResponse.uri(), "un");
                    var pw = Util.getQueryParam(httpServerResponse.uri(), "pw");
                    OttohubApi api = new OttohubApi();
                    LoginResult loginResult = api.getAuthApi().login(un, pw);
                    if (loginResult == null || !loginResult.isSuccess() || loginResult.token == null) {
                        jsonObject.addProperty("status", "error");
                        jsonObject.addProperty("msg", loginResult == null || loginResult.getMessage() == null ? "登录失败" : loginResult.getMessage());
                    } else {
                        ProfileResult profile = api.getProfileApi().user_profile();
                        jsonObject = gson.toJsonTree(loginResult).getAsJsonObject();
                        try {
                            jsonObject.addProperty("uid", Long.parseLong(loginResult.uid));
                        } catch (NumberFormatException ignored) {
                            // 保持字符串形式
                        }
                        JsonObject profileWrapper = new JsonObject();
                        profileWrapper.addProperty("status", profile == null ? null : profile.getStatus());
                        profileWrapper.add("profile", gson.toJsonTree(profile));
                        jsonObject.add("profile", profileWrapper);
                        webUi.getSessionManage().getUser(httpServerRequest).data.add("ottohub_account", jsonObject);
                        webUi.getSessionManage().getUser(httpServerRequest).markDirty();
                    }
                } catch (Exception e) {
                    jsonObject.addProperty("status", "error");
                    jsonObject.addProperty("msg", e.toString());
                    e.printStackTrace();
                }
                stringMonoSink.success(jsonObject.toString());
            } else if (act.equals("logout")) {
                webUi.getSessionManage().getUser(httpServerRequest).data.remove("ottohub_account");
                webUi.getSessionManage().getUser(httpServerRequest).markDirty();
                stringMonoSink.success("{}");
            }
        }));
    }
}
