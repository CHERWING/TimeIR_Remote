package com.cherwin.miremotecontrol.Standalone.remote;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 局域网远程执行端 HTTP 服务：ServerSocket 手写，只支持
 * GET /ping、POST /pair、GET /devices、POST /command、GET /schedules。
 * /ping 与 /pair 无需 token，其余校验 X-Token 头。响应 JSON + Connection: close。
 * 业务处理全部走 RemoteCore（与云端通道共用）；响应带 executorId，
 * 局域网配对过的控制端自动获得云端 ID 形成双通道。
 */
public final class RemoteServer {
    private static final String TAG = "Standalone";
    public static final int PORT = 8765;

    private static final int MAX_HEADER_BYTES = 16384;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 10000;

    private final RemoteCore core;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private volatile boolean running;

    public RemoteServer(Context context) {
        core = RemoteCore.get(context);
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(PORT));
        serverSocket = ss;
        pool = Executors.newCachedThreadPool(new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "RemoteServerConn");
                t.setDaemon(true);
                return t;
            }
        });
        running = true;
        Thread accept = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(ss); }
        }, "RemoteServerAccept");
        accept.setDaemon(true);
        accept.start();
        Log.i(TAG, "RemoteServer listening on " + PORT);
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Throwable ignored) {}
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    public boolean isRunning() { return running; }

    private void acceptLoop(ServerSocket ss) {
        while (running) {
            try {
                final Socket socket = ss.accept();
                ExecutorService p = pool;
                if (p == null) {
                    try { socket.close(); } catch (Throwable ignored) {}
                    break;
                }
                p.execute(new Runnable() {
                    @Override public void run() { handle(socket); }
                });
            } catch (Throwable t) {
                if (running) Log.w(TAG, "RemoteServer accept " + t);
                break;
            }
        }
        running = false;
    }

    private static class Response {
        final int status;
        final JSONObject body;
        Response(int status, JSONObject body) { this.status = status; this.body = body; }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            String head = readHead(in);
            if (head == null) return;
            String[] lines = head.split("\r\n|\n");
            if (lines.length == 0) return;
            String[] requestLine = lines[0].trim().split("\\s+");
            if (requestLine.length < 2) {
                writeResponse(socket, new Response(400, RemoteCore.error("请求格式错误")));
                return;
            }
            String method = requestLine[0].toUpperCase(Locale.US);
            String path = requestLine[1];
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.US),
                            lines[i].substring(colon + 1).trim());
                }
            }
            int contentLength = 0;
            try {
                String cl = headers.get("content-length");
                if (cl != null) contentLength = Integer.parseInt(cl.trim());
            } catch (Throwable ignored) {}
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeResponse(socket, new Response(413, RemoteCore.error("请求体过大")));
                return;
            }
            String body = new String(readExactly(in, contentLength), StandardCharsets.UTF_8);
            Response resp;
            try {
                resp = route(method, path, headers, body);
            } catch (Throwable t) {
                Log.w(TAG, "RemoteServer route " + method + " " + path + " " + t);
                resp = new Response(500, RemoteCore.error("执行端内部错误"));
            }
            writeResponse(socket, resp);
        } catch (Throwable t) {
            Log.w(TAG, "RemoteServer handle " + t);
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            bos.write(b);
            if (bos.size() > MAX_HEADER_BYTES) return null;
            byte[] a = bos.toByteArray();
            int n = a.length;
            if (n >= 4 && a[n - 4] == '\r' && a[n - 3] == '\n'
                    && a[n - 2] == '\r' && a[n - 1] == '\n') {
                return new String(a, 0, n - 4, StandardCharsets.UTF_8);
            }
            if (n >= 2 && a[n - 2] == '\n' && a[n - 1] == '\n') {
                return new String(a, 0, n - 2, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) break;
            off += n;
        }
        if (off == length) return data;
        byte[] trimmed = new byte[off];
        System.arraycopy(data, 0, trimmed, 0, off);
        return trimmed;
    }

    private static void writeResponse(Socket socket, Response resp) throws Exception {
        byte[] body = resp.body.toString().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + resp.status + " " + reason(resp.status) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            default: return "Internal Server Error";
        }
    }

    private Response route(String method, String path,
                           Map<String, String> headers, String body) throws Exception {
        if ("/ping".equals(path)) {
            if (!"GET".equals(method)) {
                return new Response(405, RemoteCore.error("方法不支持"));
            }
            return new Response(200, core.pingJson());
        }
        if ("/pair".equals(path)) {
            if (!"POST".equals(method)) {
                return new Response(405, RemoteCore.error("方法不支持"));
            }
            JSONObject req = parseBody(body);
            if (req == null) return new Response(400, RemoteCore.error("请求格式错误"));
            JSONObject result = core.pair(req.optString("code", ""),
                    req.optString("controllerName", ""),
                    req.optString("controllerId", ""));
            return new Response(result.optBoolean("ok", false) ? 200 : 403, result);
        }
        if ("/devices".equals(path) || "/command".equals(path) || "/schedules".equals(path)) {
            if (!core.auth(headers.get("x-token"))) {
                return new Response(401, RemoteCore.error("未授权，请重新配对"));
            }
            if ("/devices".equals(path)) {
                if (!"GET".equals(method)) {
                    return new Response(405, RemoteCore.error("方法不支持"));
                }
                return new Response(200, core.devices());
            }
            if ("/command".equals(path)) {
                if (!"POST".equals(method)) {
                    return new Response(405, RemoteCore.error("方法不支持"));
                }
                JSONObject req = parseBody(body);
                if (req == null) {
                    return new Response(400, RemoteCore.error("请求格式错误"));
                }
                return new Response(200, core.command(req, "远程"));
            }
            if (!"GET".equals(method)) {
                return new Response(405, RemoteCore.error("方法不支持"));
            }
            return new Response(200, core.schedules());
        }
        return new Response(404, RemoteCore.error("接口不存在"));
    }

    private static JSONObject parseBody(String body) {
        try {
            if (body == null || body.trim().isEmpty()) return null;
            return new JSONObject(body);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 本机局域网 IPv4：遍历网卡取非回环 IPv4，WiFi/热点网卡优先，
     * 移动数据网卡降权，找不到返回 ""。
     */
    public static String localIp() {
        String best = "";
        int bestScore = Integer.MIN_VALUE;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Throwable ignored) { continue; }
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.US);
                int base = 0;
                if (name.startsWith("wlan") || name.contains("wifi")) base += 100;
                else if (name.startsWith("ap") || name.startsWith("swlan")) base += 90;
                else if (name.startsWith("eth")) base += 50;
                else if (name.startsWith("rmnet") || name.startsWith("ccmni")
                        || name.startsWith("pdp")) base -= 50;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    int score = base;
                    if (addr.isSiteLocalAddress()) score += 10;
                    if (addr.isLinkLocalAddress()) score -= 100;
                    if (score > bestScore) {
                        bestScore = score;
                        best = addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "RemoteServer localIp " + t);
        }
        return best == null ? "" : best;
    }
}
