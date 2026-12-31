package routes;

import core.Library;
import core.OpenListFile;
import org.json.JSONObject;
import platform.Headers;
import platform.HttpExchange;

import java.io.IOException;
import java.util.Collections;
import java.util.Locale;

final class OpenListStream {
    // 预读暂停时旧流会耗尽 HTTP/2 连接窗口，阻塞下一部影片的探测。
    static final okhttp3.OkHttpClient CLIENT = LibraryRoutes.FILE_CLIENT.newBuilder()
            .protocols(Collections.singletonList(okhttp3.Protocol.HTTP_1_1))
            .build();

    static boolean matches(HttpExchange ex, String libId, String path) {
        return "openlist".equals(libId) && path.toLowerCase(Locale.ROOT).endsWith(".mkv")
                && ("GET".equals(ex.getRequestMethod()) || "HEAD".equals(ex.getRequestMethod()))
                && "same-origin".equals(ex.getRequestHeaders().getFirst("Sec-Fetch-Site"))
                && "1".equals(Api.q(ex, "libmedia"));
    }

    static void send(HttpExchange ex, JSONObject lib, String path) throws IOException {
        OpenListFile file;
        try {
            file = Library.alistFile(lib, path);
        } catch (Exception e) {
            Api.sendJson(ex, 502, "{\"code\":-1,\"msg\":\"OpenList 文件暂不可用\"}");
            return;
        }
        respond(ex, file);
    }

    static void respond(HttpExchange ex, OpenListFile file) throws IOException {
        Headers out = ex.getResponseHeaders();
        out.set("Cache-Control", "private, no-store");
        // OpenList 的 /p/ 可读 Range，但上游对 HEAD 返回 500。
        if ("HEAD".equals(ex.getRequestMethod())) {
            if (file.size > 0) out.set("Content-Length", Long.toString(file.size));
            out.set("Accept-Ranges", "bytes");
            ex.sendResponseHeaders(200, -1);
            ex.close();
        } else if (file.direct) {
            out.set("Referrer-Policy", "no-referrer");
            out.set("Location", file.url);
            ex.sendResponseHeaders(307, -1);
            ex.close();
        } else {
            LibraryRoutes.pipeUpstreamHttp(ex, new okhttp3.Request.Builder().url(file.url).get(), CLIENT);
        }
    }
}
