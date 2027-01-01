package org.eu.hanana.reimu.app.webui.ohuploader.util;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import okhttp3.OkHttpClient;
import org.eu.hanana.reimu.lib.ottohub.api.OttohubApi;
import org.eu.hanana.reimu.lib.ottohub.api.auth.LoginResult;
import org.eu.hanana.reimu.webui.session.User;

import java.util.concurrent.TimeUnit;

/**
 * 从 WebUI 会话里的 ottohub_account 构建 ottohub_api 引擎。
 */
public class OttohubApiUtil {
    public static OttohubApi create(User user) {
        JsonObject account = user.data.getAsJsonObject("ottohub_account");
        if (account == null) throw new IllegalStateException("尚未登录ottohub");
        LoginResult loginResult = new Gson().fromJson(account, LoginResult.class);
        if (loginResult == null || loginResult.token == null || loginResult.token.isEmpty()) {
            throw new IllegalStateException("登录信息已失效，请重新登录");
        }
        if (loginResult.status == null) loginResult.status = "success";
        OttohubApi api = new OttohubApi();
        api.setLoginResult(loginResult);
        api.setHttpClient(new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.MINUTES)
                .writeTimeout(10, TimeUnit.MINUTES)
                .build());
        return api;
    }
}
