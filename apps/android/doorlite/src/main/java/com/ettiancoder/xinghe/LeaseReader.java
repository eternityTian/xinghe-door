package com.ettiancoder.xinghe;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;

/** Reject duplicate fields and type coercions. Parse errors must never reach logs. */
final class LeaseReader {
    static Lease read(String payload, boolean test, long now) {
        if (payload == null || payload.length() > 400_000) throw new IllegalArgumentException();
        try (JsonReader json = new JsonReader(new StringReader(payload))) {
            Map<String,Object> fields = new HashMap<>();
            json.beginObject();
            while (json.hasNext()) {
                String name = json.nextName();
                if (fields.containsKey(name)) throw new IllegalArgumentException();
                switch (name) {
                    case "mac", "lockData" -> {
                        if (json.peek() != JsonToken.STRING || (test && name.equals("lockData")))
                            throw new IllegalArgumentException();
                        fields.put(name,json.nextString());
                    }
                    case "lockId", "keyId", "start", "end", "issued", "expiresAt" -> {
                        if (json.peek() != JsonToken.NUMBER) throw new IllegalArgumentException();
                        String raw = json.nextString();
                        if (!raw.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
                        fields.put(name,Long.valueOf(raw));
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException();
            return new Lease(fields,test,now);
        } catch (RuntimeException | IOException malformed) {
            throw new IllegalArgumentException();
        }
    }
}
