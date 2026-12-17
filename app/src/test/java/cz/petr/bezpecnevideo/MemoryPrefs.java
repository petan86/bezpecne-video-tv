package cz.petr.bezpecnevideo;

import android.content.SharedPreferences;


import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;


/** In-memory SharedPreferences for plain JVM tests. */
final class MemoryPrefs {
    private MemoryPrefs() { }

    static SharedPreferences memoryPrefs() {
        Map<String, Object> values = new HashMap<>();
        Map<String, Object> pending = new HashMap<>();
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                MemoryPrefs.class.getClassLoader(), new Class[]{SharedPreferences.Editor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "putString": case "putLong": case "putStringSet": case "putBoolean": case "putInt":
                            pending.put((String) args[0], args[1]); return proxy;
                        case "remove": pending.put((String) args[0], null); return proxy;
                        case "apply": case "commit":
                            for (Map.Entry<String, Object> entry : pending.entrySet()) {
                                if (entry.getValue() == null) values.remove(entry.getKey()); else values.put(entry.getKey(), entry.getValue());
                            }
                            pending.clear();
                            return "commit".equals(method.getName()) ? Boolean.TRUE : null;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
        return (SharedPreferences) Proxy.newProxyInstance(MemoryPrefs.class.getClassLoader(),
                new Class[]{SharedPreferences.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getString": case "getStringSet": case "getLong": case "getBoolean": case "getInt":
                            return values.containsKey(args[0]) ? values.get(args[0]) : args[1];
                        case "contains": return values.containsKey(args[0]);
                        case "edit": return editor;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }
}
