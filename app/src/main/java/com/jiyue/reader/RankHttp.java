package com.jiyue.reader;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;

class RankHttp {
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    Document html(String url, String host) throws IOException {
        Charset charset = host.equals("www.jjwxc.net") || host.equals("m.jjwxc.net")
                ? Charset.forName("GB18030") : StandardCharsets.UTF_8;
        return Jsoup.parse(new String(read(url, host, null), charset), url);
    }

    String jinjiangList(String url) throws IOException {
        return new String(read(url, "www.jjwxc.net", null), Charset.forName("GB18030"));
    }

    JSONObject json(String url, String host, String form) throws IOException {
        try {
            return new JSONObject(new String(read(url, host, form), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException("榜单数据格式异常", e);
        }
    }

    static String safeUrl(String url, String host) throws IOException {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IOException("榜单地址无效", e);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !host.equalsIgnoreCase(uri.getHost())
                || uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getFragment() != null) {
            throw new IOException("榜单地址超出允许范围");
        }
        return uri.toASCIIString();
    }

    byte[] read(String url, String host, String form) throws IOException {
        int limit = host.equals("www.jjwxc.net") && url.startsWith("https://www.jjwxc.net/topten.php?")
                ? 8 * 1024 * 1024 : MAX_BYTES;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int redirect = 0; redirect <= 4; redirect++) {
            URI uri = URI.create(safeUrl(url, host));
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(Math.min(8000, remaining(deadline)));
                connection.setReadTimeout(Math.min(10000, remaining(deadline)));
                connection.setRequestProperty("User-Agent", "JiYue/0.5 (reader)");
                connection.setRequestProperty("Accept-Encoding", "gzip");
                if (form != null) {
                    byte[] body = form.getBytes(StandardCharsets.US_ASCII);
                    connection.setRequestMethod("POST");
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(body.length);
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(body);
                    }
                }
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (form != null) throw new IOException("榜单接口返回跳转");
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) throw new IOException("榜单跳转无效");
                    try {
                        url = uri.resolve(location).toString();
                    } catch (IllegalArgumentException e) {
                        throw new IOException("榜单跳转无效", e);
                    }
                    continue;
                }
                if (status != 200) throw new IOException("榜单网站返回 HTTP " + status);
                if (connection.getContentLengthLong() > limit) throw new IOException("榜单页面过大");
                try (InputStream raw = connection.getInputStream();
                     InputStream input = "gzip".equalsIgnoreCase(connection.getContentEncoding())
                             ? new GZIPInputStream(raw) : raw) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        remaining(deadline);
                        if (count > limit - output.size()) throw new IOException("榜单页面过大");
                        output.write(buffer, 0, count);
                    }
                    remaining(deadline);
                    return output.toByteArray();
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("榜单跳转次数过多");
    }

    private static int remaining(long deadline) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消榜单请求");
        long millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (millis <= 0) throw new SocketTimeoutException("榜单请求超时");
        return (int) millis;
    }
}
