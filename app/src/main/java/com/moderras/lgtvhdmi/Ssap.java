package com.moderras.lgtvhdmi;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * LG webOS 电视的 SSAP 客户端（只做本应用需要的事：配对、切输入）。
 *
 * 协议：wss://<tv>:3001 上跑 WebSocket + JSON。
 *   注册 {"id":"register_0","type":"register","payload":{...}}  ->  {"type":"registered","payload":{"client-key":...}}
 *   请求 {"id":"cmd_1","type":"request","uri":"ssap://tv/switchInput","payload":{"inputId":"HDMI_3"}}
 */
final class Ssap {

    private static final int WSS_PORT = 3001;
    private static final int CONNECT_TIMEOUT = 6000;

    private Ssap() {}

    // ------------------------------------------------------------ 对外接口

    /** 首次配对：电视上会弹窗，等用户按"确认"，返回 client-key。 */
    static String pair(String host) throws IOException {
        dropLive();
        SSLSocket sock = open(host);
        try {
            register(sock, null);
            String text = await(sock, "registered", 180000);
            String key = field(text, "client-key");
            if (key == null || key.isEmpty()) {
                throw new IOException("电视返回的注册结果里没有 client-key");
            }
            return key;
        } finally {
            close(sock);
        }
    }

    // 会话内保持一条长连接：反复开新连接会让电视一次次弹"允许控制"，
    // 而且每次注册都可能拿到一把新钥匙。
    private static SSLSocket live;
    private static String liveHost;
    private static String liveKey;
    private static int seq = 0;

    /** 确保长连接可用；返回当前真正生效的 client-key（电视可能轮换）。 */
    static synchronized String ensure(String host, String key) throws IOException {
        if (live != null && !live.isClosed() && host.equals(liveHost) && key.equals(liveKey)) {
            return liveKey;
        }
        dropLive();
        SSLSocket sock = open(host);
        try {
            register(sock, key);
            String text = await(sock, "registered", 90000);
            String fresh = field(text, "client-key");
            live = sock;
            liveHost = host;
            liveKey = (fresh == null || fresh.isEmpty()) ? key : fresh;
            return liveKey;
        } catch (IOException e) {
            close(sock);
            throw e;
        }
    }

    /** 保活：空帧 ping，别让电视把会话当空闲清掉（清掉后重连=又弹一次窗）。 */
    static synchronized void ping() {
        if (live == null || live.isClosed()) {
            return;
        }
        try {
            live.getOutputStream().write(new byte[]{(byte) 0x89, (byte) 0x80, 0x00, 0x00, 0x00, 0x00});
            live.getOutputStream().flush();
        } catch (IOException e) {
            dropLive();
        }
    }

    static synchronized void dropLive() {
        if (live != null) {
            close(live);
            live = null;
        }
    }

    /** 发一个请求，等回包；连接坏了就重连一次再试。 */
    private static synchronized String call(String host, String key, String uri, String payloadJson)
            throws IOException {
        String used = ensure(host, key);
        try {
            return callOnce(uri, payloadJson);
        } catch (IOException first) {
            dropLive();
            used = ensure(host, used);
            return callOnce(uri, payloadJson);
        }
    }

    private static String callOnce(String uri, String payloadJson) throws IOException {
        String id = "cmd_" + (++seq);
        String req = "{\"id\":\"" + id + "\",\"type\":\"request\",\"uri\":\"" + uri
                + "\",\"payload\":" + payloadJson + "}";
        sendText(live.getOutputStream(), req);
        String text = await(live, id, 30000);
        if (text.contains("\"type\":\"error\"")) {
            throw new IOException(text);
        }
        return text;
    }

    /** 切换输入：1..4；返回电视下发的新 client-key（没变就返回原来的）。 */
    static String switchInput(String host, String key, int n) throws IOException {
        String text = call(host, key, "ssap://tv/switchInput",
                "{\"inputId\":\"HDMI_" + n + "\"}");
        if (!text.contains("\"returnValue\":true")) {
            throw new IOException("电视拒绝了切换请求: " + text);
        }
        return liveKey == null ? key : liveKey;
    }

    /** 当前在哪个 HDMI（1..4）；不在 HDMI 输入时返回 0。 */
    static int currentInput(String host, String key) throws IOException {
        {
            String text = call(host, key, "ssap://com.webos.applicationManager/getForegroundAppInfo", "{}");
            String appId = field(text, "appId");
            String prefix = "com.webos.app.hdmi";
            if (appId == null || !appId.startsWith(prefix)) {
                return 0;
            }
            try {
                return Integer.parseInt(appId.substring(prefix.length()));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
    }

    /** SSDP 找局域网里的 LG 电视，返回 IP；找不到返回 null。 */
    static String discover(int timeoutMs) throws IOException {
        MulticastSocket sock = new MulticastSocket();
        sock.setSoTimeout(400);
        String msg = "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: 239.255.255.250:1900\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
        byte[] payload = msg.getBytes("UTF-8");
        InetAddress group = InetAddress.getByName("239.255.255.250");
        sock.send(new DatagramPacket(payload, payload.length, group, 1900));

        long deadline = System.currentTimeMillis() + Math.max(1500, timeoutMs);
        byte[] buf = new byte[2048];
        while (System.currentTimeMillis() < deadline) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                sock.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            String resp = new String(p.getData(), 0, p.getLength(), "UTF-8");
            String location = header(resp, "LOCATION");
            if (location == null) {
                continue;
            }
            String xml = httpGet(location);
            if (xml != null && (xml.contains("webOS") || xml.contains("LG Electronics"))) {
                sock.close();
                return p.getAddress().getHostAddress();
            }
        }
        sock.close();
        return null;
    }

    // ------------------------------------------------------------ WebSocket

    private static SSLSocket open(String host) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new TrustAll()}, new SecureRandom());
            SSLSocketFactory factory = ctx.getSocketFactory();
            SSLSocket sock = (SSLSocket) factory.createSocket();
            sock.connect(new InetSocketAddress(host, WSS_PORT), CONNECT_TIMEOUT);
            sock.setSoTimeout(8000);

            String key = base64(randomBytes(16));
            String req = "GET / HTTP/1.1\r\n"
                    + "Host: " + host + ":" + WSS_PORT + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            sock.getOutputStream().write(req.getBytes("UTF-8"));
            sock.getOutputStream().flush();

            String head = readHead(sock.getInputStream());
            if (!head.startsWith("HTTP/1.1 101")) {
                sock.close();
                throw new IOException("WebSocket 握手被拒绝: " + firstLine(head));
            }
            return sock;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("连接电视失败: " + e.getMessage(), e);
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int c = in.read();
            if (c < 0) {
                throw new IOException("握手应答被截断");
            }
            buf.write(c);
            if (c == '\r' && (state == 0 || state == 2)) {
                state++;
            } else if (c == '\n' && (state == 1 || state == 3)) {
                state++;
            } else {
                state = 0;
            }
        }
        return buf.toString("UTF-8");
    }

    private static void register(SSLSocket sock, String clientKey) throws IOException {
        StringBuilder m = new StringBuilder();
        m.append("{\"id\":\"register_0\",\"type\":\"register\",\"payload\":{");
        m.append("\"forcePairing\":false,\"pairingType\":\"PROMPT\",");
        m.append("\"manifest\":{\"manifestVersion\":1,\"appVersion\":\"1.1\",");
        m.append("\"signed\":{\"created\":\"20140509\",\"appId\":\"com.lge.test\",\"vendorId\":\"com.lge\",");
        m.append("\"localizedAppNames\":{\"\":\"LG Remote App\"},");
        m.append("\"localizedVendorNames\":{\"\":\"LG Electronics\"},");
        m.append("\"serial\":\"2f930e2d2cfe083771f68e4fe7bb07\",");
        m.append("\"permissions\":[\"TEST_SECURE\",\"CONTROL_INPUT_TEXT\",\"CONTROL_MOUSE_AND_KEYBOARD\",");
        m.append("\"READ_INSTALLED_APPS\",\"READ_LGE_SDX\",\"READ_NOTIFICATIONS\",\"SEARCH\",");
        m.append("\"WRITE_SETTINGS\",\"WRITE_NOTIFICATION_ALERT\",\"CONTROL_POWER\",");
        m.append("\"READ_CURRENT_CHANNEL\",\"READ_RUNNING_APPS\",\"READ_UPDATE_INFO\",");
        m.append("\"UPDATE_FROM_REMOTE_APP\",\"READ_LGE_TV_INPUT_EVENTS\",\"READ_TV_CURRENT_TIME\"]},");
        m.append("\"permissions\":[\"LAUNCH\",\"LAUNCH_WEBAPP\",\"APP_TO_APP\",\"CLOSE\",\"TEST_OPEN\",");
        m.append("\"TEST_PROTECTED\",\"CONTROL_AUDIO\",\"CONTROL_DISPLAY\",\"CONTROL_INPUT_JOYSTICK\",");
        m.append("\"CONTROL_INPUT_MEDIA_RECORDING\",\"CONTROL_INPUT_MEDIA_PLAYBACK\",\"CONTROL_INPUT_TV\",");
        m.append("\"CONTROL_POWER\",\"CONTROL_TV_SCREEN\",\"READ_APP_STATUS\",\"READ_CURRENT_CHANNEL\",");
        m.append("\"READ_INPUT_DEVICE_LIST\",\"READ_NETWORK_STATE\",\"READ_RUNNING_APPS\",");
        m.append("\"READ_TV_CHANNEL_LIST\",\"WRITE_NOTIFICATION_TOAST\",\"READ_POWER_STATE\",");
        m.append("\"READ_COUNTRY_INFO\",\"CONTROL_INPUT_TEXT\",\"CONTROL_MOUSE_AND_KEYBOARD\",");
        m.append("\"READ_INSTALLED_APPS\",\"READ_SETTINGS\"]}}");
        if (clientKey != null) {
            m.append(",\"client-key\":\"").append(clientKey).append("\"");
        }
        m.append("}");
        sendText(sock.getOutputStream(), m.toString());
    }

    /** 读帧，直到某条文本帧里出现 marker。 */
    private static String await(SSLSocket sock, String marker, int timeoutMs) throws IOException {
        sock.setSoTimeout(timeoutMs);
        InputStream in = sock.getInputStream();
        long deadline = System.currentTimeMillis() + timeoutMs;
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            String text = readText(in);
            android.util.Log.i("lgtv", "recv " + (System.currentTimeMillis() - start) + "ms " + text);
            if (text.contains(marker)) {
                return text;
            }
        }
        throw new IOException("等待电视响应超时");
    }

    private static void sendText(OutputStream out, String text) throws IOException {
        byte[] p = text.getBytes("UTF-8");
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x81); // FIN + text
        if (p.length < 126) {
            frame.write(0x80 | p.length);
        } else if (p.length < 65536) {
            frame.write(0x80 | 126);
            frame.write((p.length >> 8) & 0xff);
            frame.write(p.length & 0xff);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) (((long) p.length >> (8 * i)) & 0xff));
            }
        }
        byte[] mask = randomBytes(4);
        frame.write(mask, 0, 4);
        for (int i = 0; i < p.length; i++) {
            frame.write(p[i] ^ mask[i & 3]);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    private static String readText(InputStream in) throws IOException {
        while (true) {
            int b0 = in.read();
            if (b0 < 0) {
                throw new IOException("连接已断开");
            }
            int b1 = in.read();
            if (b1 < 0) {
                throw new IOException("连接已断开");
            }
            int opcode = b0 & 0x0f;
            long len = b1 & 0x7f;
            if (len == 126) {
                len = (in.read() << 8) | in.read();
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | (in.read() & 0xff);
                }
            }
            byte[] mask = new byte[4];
            if ((b1 & 0x80) != 0) {
                readFully(in, mask);
            }
            byte[] data = new byte[(int) len];
            readFully(in, data);
            if ((b1 & 0x80) != 0) {
                for (int i = 0; i < data.length; i++) {
                    data[i] ^= mask[i & 3];
                }
            }
            if (opcode == 0x1) {
                return new String(data, "UTF-8");
            }
            if (opcode == 0x8) {
                throw new IOException("电视关闭了连接");
            }
        }
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) {
                throw new IOException("连接已断开");
            }
            off += n;
        }
    }

    private static void close(SSLSocket sock) {
        try {
            sock.close();
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------ 小工具

    /** 电视的证书是 LG 私有的，主机名也对不上，只能全部放行。 */
    private static final class TrustAll implements X509TrustManager {
        public void checkClientTrusted(X509Certificate[] chain, String authType) {}
        public void checkServerTrusted(X509Certificate[] chain, String authType) {}
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static String base64(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static String field(String json, String name) {
        String pat = "\"" + name + "\":\"";
        int i = json.indexOf(pat);
        if (i < 0) {
            return null;
        }
        int start = i + pat.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    private static String header(String resp, String name) {
        String[] lines = resp.split("\\r\\n");
        for (String line : lines) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return null;
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\r');
        return i < 0 ? s : s.substring(0, i);
    }

    private static String httpGet(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            InputStream in = conn.getInputStream();
            byte[] chunk = new byte[4096];
            int n;
            int total = 0;
            while ((n = in.read(chunk)) > 0 && total < 65536) {
                buf.write(chunk, 0, n);
                total += n;
            }
            return buf.toString("UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
