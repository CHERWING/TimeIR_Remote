package com.cherwin.miremotecontrol.Standalone.remote;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 手写 RFC 6455 WebSocket 客户端（无第三方依赖）：ws 明文与 wss TLS、
 * HTTP Upgrade 握手并校验 Sec-WebSocket-Accept、客户端帧掩码、
 * ping 自动回 pong、close 握手、分片合并、126/127 长帧、UTF-8 文本帧。
 * connect() 阻塞做握手（后台线程调用），成功后起读线程回调 Listener；
 * sendText/sendPing 线程安全。服务端帧不掩码，但读端兼容带掩码帧。
 */
public final class WsClient {
    public interface Listener {
        void onOpen();
        void onMessage(String text);
        void onClosed(String reason);
        void onError(Throwable t);
    }

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_HEADER_BYTES = 16384;
    private static final int MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;
    /** TCP+TLS+握手超时：主备故障转移要靠它及时判定当前中继不可达。 */
    private static final int CONNECT_TIMEOUT_MS = 6000;

    private static final int OP_CONT = 0x0;
    private static final int OP_TEXT = 0x1;
    private static final int OP_BINARY = 0x2;
    private static final int OP_CLOSE = 0x8;
    private static final int OP_PING = 0x9;
    private static final int OP_PONG = 0xA;

    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private final Object sendLock = new Object();

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private volatile boolean open;
    private volatile boolean closedByUs;
    private volatile long lastReceivedAt;

    public WsClient(Listener listener) {
        this.listener = listener;
    }

    public boolean isOpen() { return open; }

    /** 最近一次收到任何帧（含 pong）的时间，供心跳超时判断。 */
    public long lastReceivedAt() { return lastReceivedAt; }

    /** 解析 ws/wss URL 并完成握手；失败抛异常且不留半开连接。 */
    public synchronized void connect(String url) throws Exception {
        if (open) return;
        Parsed u = parse(url);
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(u.host, u.port), CONNECT_TIMEOUT_MS);
            if (u.secure) {
                SSLSocketFactory factory =
                        (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) factory.createSocket(
                        s, u.host, u.port, true);
                try {
                    SSLParameters params = ssl.getSSLParameters();
                    params.setServerNames(java.util.Collections.singletonList(
                            new javax.net.ssl.SNIHostName(u.host)));
                    ssl.setSSLParameters(params);
                } catch (Throwable ignored) {
                    // IP 字面量主机无 SNI，跳过（证书校验仍走 hostname verifier）
                }
                ssl.setSoTimeout(CONNECT_TIMEOUT_MS);
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier()
                        .verify(u.host, ssl.getSession())) {
                    throw new IOException("TLS 证书主机名校验失败：" + u.host);
                }
                s = ssl;
            }
            // 握手阶段保留读超时：中继接了 TCP 却不回握手时不能无限阻塞
            // （故障转移/重连都等它判定失败）；握手成功后改长连接阻塞读。
            s.setSoTimeout(CONNECT_TIMEOUT_MS);
            socket = s;
            in = new BufferedInputStream(s.getInputStream());
            out = s.getOutputStream();
            handshake(u);
            s.setSoTimeout(0); // 长连接读阻塞，靠心跳/关闭判定死连接
        } catch (Throwable t) {
            try { s.close(); } catch (Throwable ignored) {}
            socket = null;
            in = null;
            out = null;
            if (t instanceof Exception) throw (Exception) t;
            throw new IOException(String.valueOf(t));
        }
        open = true;
        closedByUs = false;
        lastReceivedAt = System.currentTimeMillis();
        Thread reader = new Thread(new Runnable() {
            @Override public void run() { readLoop(); }
        }, "WsClientRead");
        reader.setDaemon(true);
        reader.start();
        if (listener != null) listener.onOpen();
    }

    private static class Parsed {
        boolean secure;
        String host;
        int port;
        String path;
    }

    static Parsed parse(String url) throws IOException {
        if (url == null) throw new IOException("中继地址为空");
        String s = url.trim();
        String lower = s.toLowerCase(Locale.US);
        Parsed u = new Parsed();
        String rest;
        if (lower.startsWith("wss://")) {
            u.secure = true;
            rest = s.substring(6);
            u.port = 443;
        } else if (lower.startsWith("ws://")) {
            u.secure = false;
            rest = s.substring(5);
            u.port = 80;
        } else {
            throw new IOException("中继地址须以 ws:// 或 wss:// 开头");
        }
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        u.path = slash >= 0 ? rest.substring(slash) : "/";
        if (u.path.isEmpty()) u.path = "/";
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        if (authority.startsWith("[")) { // IPv6 字面量
            int end = authority.indexOf(']');
            if (end < 0) throw new IOException("中继地址格式错误");
            u.host = authority.substring(1, end);
            if (end + 1 < authority.length() && authority.charAt(end + 1) == ':') {
                u.port = parsePort(authority.substring(end + 2));
            }
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon > 0) {
                u.host = authority.substring(0, colon);
                u.port = parsePort(authority.substring(colon + 1));
            } else {
                u.host = authority;
            }
        }
        if (u.host == null || u.host.trim().isEmpty()) {
            throw new IOException("中继地址缺少主机名");
        }
        u.host = u.host.trim();
        return u;
    }

    private static int parsePort(String text) throws IOException {
        try {
            int p = Integer.parseInt(text.trim());
            if (p < 1 || p > 65535) throw new NumberFormatException();
            return p;
        } catch (Throwable t) {
            throw new IOException("中继地址端口不正确");
        }
    }

    /** 校验地址合法性（高级设置保存前用），不发起连接。 */
    public static boolean isValidUrl(String url) {
        try {
            parse(url);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void handshake(Parsed u) throws Exception {
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String key = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String hostHeader = u.host.contains(":") ? "[" + u.host + "]" : u.host;
        boolean defaultPort = u.secure ? u.port == 443 : u.port == 80;
        if (!defaultPort) hostHeader += ":" + u.port;
        String req = "GET " + u.path + " HTTP/1.1\r\n"
                + "Host: " + hostHeader + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "\r\n";
        out.write(req.getBytes(StandardCharsets.UTF_8));
        out.flush();

        String head = readHead(in);
        if (head == null) throw new IOException("中继握手无响应");
        String[] lines = head.split("\r\n|\n");
        if (lines.length == 0 || !lines[0].contains(" 101")) {
            throw new IOException("中继握手失败：" + (lines.length == 0 ? "" : lines[0]));
        }
        String accept = null;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && "sec-websocket-accept".equals(
                    lines[i].substring(0, colon).trim().toLowerCase(Locale.US))) {
                accept = lines[i].substring(colon + 1).trim();
            }
        }
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        String expected = Base64.encodeToString(
                sha1.digest((key + GUID).getBytes(StandardCharsets.UTF_8)),
                Base64.NO_WRAP);
        if (accept == null || !expected.equals(accept)) {
            throw new IOException("中继握手校验失败（Sec-WebSocket-Accept 不匹配）");
        }
    }

    private static String readHead(InputStream input) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = input.read()) != -1) {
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

    // ---------------- 发送 ----------------

    public boolean sendText(String text) {
        if (text == null) return false;
        return sendFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    public boolean sendPing() {
        return sendFrame(OP_PING, new byte[0]);
    }

    /** 客户端帧必须掩码；同步写保证多线程发送不交错。 */
    private boolean sendFrame(int opcode, byte[] payload) {
        synchronized (sendLock) {
            if (!open || out == null) return false;
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(payload.length + 14);
                bos.write(0x80 | opcode);
                int len = payload.length;
                if (len < 126) {
                    bos.write(0x80 | len);
                } else if (len <= 0xFFFF) {
                    bos.write(0x80 | 126);
                    bos.write((len >>> 8) & 0xFF);
                    bos.write(len & 0xFF);
                } else {
                    bos.write(0x80 | 127);
                    long l = len;
                    for (int i = 7; i >= 0; i--) bos.write((int) (l >>> (i * 8)) & 0xFF);
                }
                byte[] mask = new byte[4];
                random.nextBytes(mask);
                bos.write(mask);
                for (int i = 0; i < len; i++) bos.write(payload[i] ^ mask[i & 3]);
                out.write(bos.toByteArray());
                out.flush();
                return true;
            } catch (Throwable t) {
                fail(t);
                return false;
            }
        }
    }

    /** 主动关闭：尽量发 close 帧后关 socket，读线程随之退出。幂等。 */
    public void close() {
        closedByUs = true;
        if (open) {
            // 直接写 close 帧（绕过 open 检查的竞态由 sendLock 串行化）
            sendFrame(OP_CLOSE, new byte[0]);
        }
        open = false;
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private void fail(Throwable t) {
        boolean wasOpen = open;
        open = false;
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
        if (wasOpen && !closedByUs && listener != null) listener.onError(t);
    }

    // ---------------- 读取 ----------------

    private void readLoop() {
        String closeReason = "连接已关闭";
        ByteArrayOutputStream fragments = null;
        try {
            while (open) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = readByte();
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) {
                    len = (readByte() << 8) | readByte();
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | readByte();
                }
                if (len < 0 || len > MAX_PAYLOAD_BYTES) {
                    throw new IOException("WebSocket 帧过大");
                }
                byte[] mask = masked ? readExactly(4) : null;
                byte[] payload = readExactly((int) len);
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i & 3];
                    }
                }
                lastReceivedAt = System.currentTimeMillis();

                switch (opcode) {
                    case OP_PING:
                        sendFrame(OP_PONG, payload);
                        break;
                    case OP_PONG:
                        break;
                    case OP_CLOSE:
                        closeReason = "中继关闭了连接";
                        if (!closedByUs) sendFrame(OP_CLOSE, new byte[0]);
                        open = false;
                        break;
                    case OP_TEXT:
                    case OP_BINARY:
                        if (fin) {
                            deliver(payload);
                        } else {
                            fragments = new ByteArrayOutputStream();
                            fragments.write(payload);
                        }
                        break;
                    case OP_CONT:
                        if (fragments == null) fragments = new ByteArrayOutputStream();
                        fragments.write(payload);
                        if (fragments.size() > MAX_PAYLOAD_BYTES) {
                            throw new IOException("WebSocket 分片消息过大");
                        }
                        if (fin) {
                            deliver(fragments.toByteArray());
                            fragments = null;
                        }
                        break;
                    default:
                        throw new IOException("未知 WebSocket 帧类型 " + opcode);
                }
            }
        } catch (Throwable t) {
            if (!closedByUs && listener != null) listener.onError(t);
            closeReason = "连接异常：" + t.getMessage();
        } finally {
            boolean wasOpen = open;
            open = false;
            Socket s = socket;
            socket = null;
            if (s != null) {
                try { s.close(); } catch (Throwable ignored) {}
            }
            if (listener != null && (wasOpen || !closedByUs)) {
                listener.onClosed(closeReason);
            }
        }
    }

    private void deliver(byte[] payload) {
        if (listener != null) {
            listener.onMessage(new String(payload, StandardCharsets.UTF_8));
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("连接已断开");
        return b;
    }

    private byte[] readExactly(int len) throws IOException {
        byte[] data = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(data, off, len - off);
            if (n < 0) throw new IOException("连接已断开");
            off += n;
        }
        return data;
    }
}
