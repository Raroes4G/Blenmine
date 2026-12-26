package blendermine.core.script;

import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The Python scripts of a scene, and what they need to know of its objects. Places are in Blender's axes. */
public final class SceneScripts {
    /**
     * @param script the name of its text, or ""
     * @param bounds low x, y, z, high x, y, z of it and its children, or null without a script
     * @param seats  x, y, z each
     */
    public record Item(String name, String parent, String script, double[] bounds, List<double[]> seats) {}

    public final Message source;
    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, List<String>> chains = new HashMap<>();

    public SceneScripts(Message message) {
        source = message;
        for (JsonElement element : message.json.getAsJsonArray("objects")) {
            JsonObject object = element.getAsJsonObject();
            List<double[]> seats = new ArrayList<>();
            if (object.has("seats")) {
                object.getAsJsonArray("seats").forEach(seat -> seats.add(numbers(seat.getAsJsonArray())));
            }
            String name = object.get("name").getAsString();
            items.put(name, new Item(name, object.get("parent").getAsString(), object.has("script") ? object.get("script").getAsString() : "",
                    object.has("bounds") ? numbers(object.getAsJsonArray("bounds")) : null, seats));
        }
        if (message.json.has("owners")) {
            message.json.getAsJsonObject("owners").entrySet().forEach(owner -> owners.put(owner.getKey(), owner.getValue().getAsString()));
        }
    }

    static double[] numbers(JsonArray array) {
        double[] out = new double[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsDouble();
        }
        return out;
    }

    public boolean empty() {
        return items.isEmpty();
    }

    public Iterable<Item> items() {
        return items.values();
    }

    public Item item(String name) {
        return items.get(name);
    }

    /** Name of each text -> its code. */
    public Map<String, String> texts() {
        Map<String, String> out = new LinkedHashMap<>();
        message().getAsJsonObject("texts").entrySet().forEach(text -> out.put(text.getKey(), text.getValue().getAsString()));
        return out;
    }

    private JsonObject message() {
        return source.json;
    }

    /** The object an instance comes from, what that belongs to, and so on. */
    List<String> chain(String key) {
        return chains.computeIfAbsent(key, k -> {
            List<String> chain = new ArrayList<>();
            for (String name = owners.getOrDefault(k, k); items.containsKey(name) && !chain.contains(name); name = items.get(name).parent) {
                chain.add(name);
            }
            return chain;
        });
    }

    /** What a click on an instance is for, or null if no script cares. */
    public Item scripted(String key) {
        for (String name : chain(key)) {
            if (!items.get(name).script.isEmpty()) {
                return items.get(name);
            }
        }
        return null;
    }
}
