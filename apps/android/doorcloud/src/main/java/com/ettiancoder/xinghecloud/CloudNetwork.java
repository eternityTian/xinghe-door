package com.ettiancoder.xinghecloud;

import static com.ettiancoder.xinghecloud.Rules.*;
import android.os.SystemClock;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

final class CloudNetwork implements Renewal.Transport {
    private static final int LIMIT = 4 * 1024 * 1024;
    private final long deadline;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection connection;

    CloudNetwork(long deadline) { this.deadline=deadline; }

    void cancel() {
        cancelled = true;
        HttpsURLConnection active = connection;
        if (active != null) new Thread(() -> {
            try { active.disconnect(); } catch (RuntimeException ignored) { }
        }, "Cloud-cancel").start();
    }

    private int remaining() throws Failure {
        long left = deadline-SystemClock.elapsedRealtime();
        require(!cancelled && left > 0, TRANSIENT);
        return (int)Math.min(12_000,left);
    }

    @Override public Map<String,Object> post(Renewal.Route route, Map<String,String> form) throws Failure {
        remaining();
        String endpoint = switch (route) {
            case TOKEN -> "https://cnapi.ttlock.com/oauth2/token";
            case LIST -> "https://cnapi.ttlock.com/v3/key/list";
        };
        HttpsURLConnection active = null;
        byte[] body = null;
        try {
            StringBuilder fields = new StringBuilder();
            for (Map.Entry<String,String> field : form.entrySet()) {
                if (fields.length() > 0) fields.append('&');
                fields.append(field.getKey()).append('=').append(URLEncoder.encode(field.getValue(),"UTF-8"));
            }
            body = fields.toString().getBytes(StandardCharsets.US_ASCII);
            active = (HttpsURLConnection)new URL(endpoint).openConnection(Proxy.NO_PROXY);
            connection = active;
            active.setInstanceFollowRedirects(false);
            active.setUseCaches(false);
            active.setRequestMethod("POST");
            active.setDoOutput(true);
            active.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
            active.setRequestProperty("Cache-Control","no-store");
            active.setRequestProperty("Accept","application/json");
            active.setFixedLengthStreamingMode(body.length);
            active.setConnectTimeout(remaining());
            active.setReadTimeout(remaining());
            try (OutputStream out = active.getOutputStream()) { remaining(); out.write(body); }
            int status = active.getResponseCode();
            require(status == 200 || status == 400 || status == 401 || status == 403, TRANSIENT);
            try (InputStream in = status == 200 ? active.getInputStream() : active.getErrorStream()) {
                require(in != null, TRANSIENT);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                for (int n; (n = in.read(block)) != -1;) {
                    remaining();
                    require(bytes.size()+n <= LIMIT, TRANSIENT);
                    bytes.write(block,0,n);
                }
                Map<String,Object> data = decode(bytes.toByteArray());
                require(status == 200 || number(data.get("errcode")) != 0, TRANSIENT);
                remaining();
                return data;
            }
        } catch (IOException | RuntimeException bad) {
            throw new Failure(TRANSIENT);
        } finally {
            if (body != null) Arrays.fill(body,(byte)0);
            connection = null;
            if (active != null) active.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> decode(byte[] raw) throws IOException, Failure {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false);
            Object value = read(reader,0);
            require(value instanceof Map && reader.peek() == JsonToken.END_DOCUMENT, TRANSIENT);
            return (Map<String,Object>)value;
        }
    }

    private static Object read(JsonReader reader, int depth) throws Failure, IOException {
        require(depth <= 12, TRANSIENT);
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                Map<String,Object> obj = new HashMap<>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    require(obj.size() < 512 && !obj.containsKey(name), TRANSIENT);
                    obj.put(name,read(reader,depth+1));
                }
                reader.endObject();
                return obj;
            case BEGIN_ARRAY:
                List<Object> items = new ArrayList<>();
                reader.beginArray();
                while (reader.hasNext()) {
                    require(items.size() < 1000, TRANSIENT);
                    items.add(read(reader,depth+1));
                }
                reader.endArray();
                return items;
            case NUMBER:
                String n = reader.nextString();
                if (n.matches("-?[0-9]{1,19}")) return Long.valueOf(n);
                return Double.valueOf(n);
            case STRING: return reader.nextString();
            case BOOLEAN: return reader.nextBoolean();
            case NULL: reader.nextNull(); return null;
            default: throw new Failure(TRANSIENT);
        }
    }
}
