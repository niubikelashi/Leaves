package org.leavesmc.leaves.bot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.leavesmc.leaves.LeavesConfig;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

public class MojangAPI {

    private static final Map<String, String[]> CACHE = new ConcurrentHashMap<>();

    public static String[] getSkin(String name) {
        if (LeavesConfig.modify.fakeplayer.useSkinCache && CACHE.containsKey(name)) {
            return CACHE.get(name);
        }

        String[] values = pullFromAPI(name);
        if (values != null && LeavesConfig.modify.fakeplayer.useSkinCache) CACHE.put(name, values);
        return values;
    }

    private static JsonObject fetch(String endpoint) throws IOException {
        var connection = URI.create(endpoint).toURL().openConnection();
        connection.setConnectTimeout(1000);
        connection.setReadTimeout(1000);
        try (var reader = new InputStreamReader(connection.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    public static String[] pullFromAPI(String name) {
        if (!name.matches("[a-zA-Z0-9_]{1,16}")) return null;
        try {
            String uuid = fetch("https://api.mojang.com/users/profiles/minecraft/" + name).get("id").getAsString();
            JsonObject property = fetch("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid + "?unsigned=false")
                .getAsJsonArray("properties").get(0).getAsJsonObject();
            return new String[]{property.get("signature").getAsString(), property.get("value").getAsString()};
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }
}
