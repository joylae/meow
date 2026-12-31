package android.os;

import java.util.HashMap;
import java.util.Map;

/** JVM 宿主的最小 Bundle 桩：加密 Guard 载荷的 Application 回调签名需要它。 */
public class Bundle {
    private final Map<String, Object> map = new HashMap<>();

    public Bundle() {
    }

    public void putString(String key, String value) {
        map.put(key, value);
    }

    public String getString(String key) {
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public String getString(String key, String defValue) {
        String v = getString(key);
        return v == null ? defValue : v;
    }

    public void putInt(String key, int value) {
        map.put(key, value);
    }

    public int getInt(String key) {
        Object v = map.get(key);
        return v instanceof Integer ? (Integer) v : 0;
    }

    public int getInt(String key, int defValue) {
        Object v = map.get(key);
        return v instanceof Integer ? (Integer) v : defValue;
    }

    public void putLong(String key, long value) {
        map.put(key, value);
    }

    public long getLong(String key) {
        Object v = map.get(key);
        return v instanceof Long ? (Long) v : 0L;
    }

    public long getLong(String key, long defValue) {
        Object v = map.get(key);
        return v instanceof Long ? (Long) v : defValue;
    }

    public void putBoolean(String key, boolean value) {
        map.put(key, value);
    }

    public boolean getBoolean(String key) {
        Object v = map.get(key);
        return v instanceof Boolean && (Boolean) v;
    }

    public boolean getBoolean(String key, boolean defValue) {
        Object v = map.get(key);
        return v instanceof Boolean ? (Boolean) v : defValue;
    }

    public void putDouble(String key, double value) {
        map.put(key, value);
    }

    public double getDouble(String key) {
        Object v = map.get(key);
        return v instanceof Number ? ((Number) v).doubleValue() : 0d;
    }

    public double getDouble(String key, double defValue) {
        Object v = map.get(key);
        return v instanceof Number ? ((Number) v).doubleValue() : defValue;
    }

    @SuppressWarnings("unchecked")
    public <T extends java.io.Serializable> T getSerializable(String key) {
        Object v = map.get(key);
        return v instanceof java.io.Serializable ? (T) v : null;
    }

    @SuppressWarnings("unchecked")
    public <T extends java.io.Serializable> T getSerializable(String key, Class<T> clazz) {
        Object v = map.get(key);
        return clazz != null && clazz.isInstance(v) ? (T) v : null;
    }

    public boolean containsKey(String key) {
        return map.containsKey(key);
    }

    public Object get(String key) {
        return map.get(key);
    }

    public Object remove(String key) {
        return map.remove(key);
    }

    public void clear() {
        map.clear();
    }

    public boolean isEmpty() {
        return map.isEmpty();
    }

    public int size() {
        return map.size();
    }

    public java.util.Set<String> keySet() {
        return map.keySet();
    }

    public void putAll(Bundle other) {
        if (other != null) map.putAll(other.map);
    }
}
