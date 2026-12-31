package routes;

import com.sun.net.httpserver.HttpServer;
import core.Library;
import core.OpenListFile;
import platform.Headers;
import platform.HttpExchange;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONArray;
import java.net.InetSocketAddress;
import org.json.JSONObject;

public class OpenListSelfTest {
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        JSONObject lib = new JSONObject().put("type", "alist").put("base", base + "/");
        JSONObject data = new JSONObject().put("sign", "fallback:0").put("size", 61_756_412_624L);
        server.createContext("/api/fs/get", exchange -> {
            try (exchange) {
                byte[] body = new JSONObject().put("code", 200).put("data", data).toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (org.json.JSONException e) {
                throw new AssertionError(e);
            }
        });
        server.createContext("/p/", exchange -> {
            try (exchange) {
                if (!"bytes=1-2".equals(exchange.getRequestHeaders().getFirst("Range"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Range", "bytes 1-2/5");
                exchange.sendResponseHeaders(206, 2);
                exchange.getResponseBody().write(new byte[]{2, 3});
            }
        });
        Path dir = Files.createTempDirectory("meow-library-");
        System.setProperty("meow.data", dir.toString());
        server.start();
        try {
            String proxy = "/p/quark/%E5%BD%B1%E8%A7%86/Movie%201.mkv?sign=abc%3D:0";
            String fallback = base + "/d/Movie%201.mkv?sign=fallback%3A0";
            check(lib, data, base + proxy, base + proxy);
            var file = Library.alistFile(lib, "Movie 1.mkv");
            if (file.size != 61_756_412_624L || file.direct) throw new AssertionError("size or plain HTTP");
            check(lib, data, proxy, base + proxy);
            check(lib, data, base + "/d/user/Movie%201.mkv", base + "/d/user/Movie%201.mkv");
            check(lib, data, null, fallback);
            check(lib, data, "https://cdn.example.org" + proxy, fallback);
            check(lib, data, "http://127.0.0.1:1" + proxy, fallback);
            check(lib, data, base + "/api/me", fallback);
            data.put("raw_url", proxy);
            verifyRoutes(dir, lib, data);
        } finally {
            server.stop(0);
            Files.deleteIfExists(dir.resolve("movie.mkv"));
            Files.deleteIfExists(dir.resolve("library.json"));
            Files.deleteIfExists(dir);
        }
    }

    private static void check(JSONObject lib, JSONObject data, String raw, String expected) throws Exception {
        data.put("raw_url", raw);
        String url = Library.alistFileUrl(lib, "Movie 1.mkv");
        if (!url.equals(expected)) throw new AssertionError("expected " + expected + ", got " + url);
    }

    private static void verifyRoutes(Path dir, JSONObject lib, JSONObject data) throws Exception {
        lib.put("id", "openlist");
        Files.write(dir.resolve("movie.mkv"), new byte[5]);
        JSONObject local = new JSONObject().put("id", "local").put("type", "local").put("base", dir.toString());
        Files.writeString(dir.resolve("library.json"),
                new JSONObject().put("libs", new JSONArray().put(lib).put(local)).toString());
        require(OpenListStream.CLIENT.protocols().equals(List.of(okhttp3.Protocol.HTTP_1_1)));
        require(LibraryRoutes.FILE_CLIENT.protocols().contains(okhttp3.Protocol.HTTP_2));

        Exchange head = new Exchange("HEAD", "openlist");
        LibraryRoutes.handleLibraryStream(head);
        require(head.status == 200 && "61756412624".equals(head.out.getFirst("Content-Length")));
        require(head.out.getFirst("Location") == null && head.body.size() == 0);

        Exchange get = new Exchange("GET", "openlist");
        get.in.set("Range", "bytes=1-2");
        LibraryRoutes.handleLibraryStream(get);
        require(get.status == 206 && get.body.size() == 2);
        require("bytes 1-2/5".equals(get.out.getFirst("Content-Range")));

        Exchange range = new Exchange("HEAD", "local");
        range.in.set("Range", "bytes=1-2");
        LibraryRoutes.handleLibraryStream(range);
        require(range.status == 206 && "2".equals(range.out.getFirst("Content-Length")));
        require(range.body.size() == 0);

        String base = "https://files.example";
        OpenListFile signed = OpenListFile.resolve(base, "movie.mkv", data);
        Exchange redirect = new Exchange("GET", "openlist");
        require(OpenListStream.matches(redirect, "openlist", "movie.MKV"));
        require(!OpenListStream.matches(redirect, "openlist", "movie.mp4"));
        OpenListStream.respond(redirect, signed);
        require(redirect.status == 307 && signed.url.equals(redirect.out.getFirst("Location")));
        require("no-referrer".equals(redirect.out.getFirst("Referrer-Policy")));
        require("private, no-store".equals(redirect.out.getFirst("Cache-Control")));
        redirect.in.set("Sec-Fetch-Site", "cross-site");
        require(!OpenListStream.matches(redirect, "openlist", "movie.mkv"));
        for (String url : List.of("/p/movie.mkv", "/p/movie.mkv?sign=", "https://cdn.example/p/movie.mkv?sign=x")) {
            require(!OpenListFile.resolve(base, "movie.mkv", data.put("raw_url", url)).direct);
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static final class Exchange extends HttpExchange {
        final Headers in = new Headers();
        final Headers out = new Headers();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final URI uri;
        final String method;
        int status;

        Exchange(String method, String lib) {
            this.method = method;
            uri = URI.create("/api/library/stream?lib=" + lib + "&path=movie.mkv&libmedia=1");
            in.set("Sec-Fetch-Site", "same-origin");
        }

        public String getRequestMethod() { return method; }
        public URI getRequestURI() { return uri; }
        public Headers getRequestHeaders() { return in; }
        public Headers getResponseHeaders() { return out; }
        public ByteArrayInputStream getRequestBody() { return new ByteArrayInputStream(new byte[0]); }
        public ByteArrayOutputStream getResponseBody() { return body; }
        public InetSocketAddress getRemoteAddress() { return null; }
        public void sendResponseHeaders(int status, long length) { this.status = status; }
        public void close() {}
    }
}
