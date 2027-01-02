package org.eu.hanana.reimu.app.webui.ohuploader.handlers;

import org.eu.hanana.reimu.app.webui.ohuploader.Util;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.nio.charset.StandardCharsets;

public class NicoSaveLoginHandler extends AbstractEasyPathHandler {
    @Override
    protected String getPath() {
        return "/data/ohupd/nico/save_login.php";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return Util.autoContentType(httpServerResponse).sendString(Mono.create(stringMonoSink -> {
            try {
                String data = httpServerRequest.receive().aggregate().asString(StandardCharsets.UTF_8).block();
                String session = data == null ? "" : data.trim();
                var user = webUi.getSessionManage().getUser(httpServerRequest);
                if (session.isEmpty()) {
                    user.data.remove("niconico_sess");
                } else {
                    user.data.addProperty("niconico_sess", session);
                }
                user.markDirty();
                stringMonoSink.success("ok");
            } catch (Throwable e) {
                stringMonoSink.error(e);
            }
        }));
    }
}
