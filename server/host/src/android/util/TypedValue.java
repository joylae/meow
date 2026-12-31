package android.util;

public class TypedValue {
    public static final int TYPE_NULL = 0;
    public static final int TYPE_REFERENCE = 1;
    public static final int TYPE_ATTRIBUTE = 2;
    public static final int TYPE_STRING = 3;
    public static final int TYPE_FLOAT = 4;
    public static final int TYPE_DIMENSION = 5;
    public static final int TYPE_FRACTION = 6;
    public static final int TYPE_DYNAMIC_REFERENCE = 7;
    public static final int TYPE_INT_DEC = 0x10;
    public static final int TYPE_INT_HEX = 0x11;
    public static final int TYPE_INT_BOOLEAN = 0x12;
    public static final int COMPLEX_UNIT_PX = 0;
    public static final int COMPLEX_UNIT_DIP = 1;
    public static final int COMPLEX_UNIT_SP = 2;
    public static final int COMPLEX_UNIT_PT = 3;
    public static final int COMPLEX_UNIT_IN = 4;
    public static final int COMPLEX_UNIT_MM = 5;

    public int type;
    public int data;
    public int assetCookie;
    public int resourceId;
    public int changingConfigurations;
    public CharSequence string;

    public TypedValue() {
    }

    public float getFloat() {
        return Float.intBitsToFloat(data);
    }

    public float getDimension(DisplayMetrics metrics) {
        return applyDimension(COMPLEX_UNIT_DIP, getFloat(), metrics);
    }

    public int getDimensionPixelSize(DisplayMetrics metrics) {
        return Math.round(getDimension(metrics));
    }

    public CharSequence coerceToString() {
        if (string != null) return string;
        if (type == TYPE_STRING) return "";
        return null;
    }

    @Override
    public String toString() {
        return "TypedValue{t=" + type + ", d=" + data + "}";
    }

    public static float applyDimension(int unit, float value, DisplayMetrics metrics) {
        switch (unit) {
            case COMPLEX_UNIT_PX:
                return value;
            case COMPLEX_UNIT_DIP:
                return value * (metrics == null ? 1f : metrics.density);
            case COMPLEX_UNIT_SP:
                return value * (metrics == null ? 1f : metrics.scaledDensity);
            case COMPLEX_UNIT_PT:
                return value * (metrics == null ? 1f : metrics.xdpi) * (1f / 72f);
            case COMPLEX_UNIT_IN:
                return value * (metrics == null ? 1f : metrics.xdpi);
            case COMPLEX_UNIT_MM:
                return value * (metrics == null ? 1f : metrics.xdpi) * (1f / 25.4f);
            default:
                return 0f;
        }
    }

    public static float complexToFloat(int complex) {
        return Float.intBitsToFloat(complex);
    }
}
