package android.content;
import java.util.Map;

/** Host-only preferences seam for tests of PlaybackQueue. Excluded from the Android app. */
public interface SharedPreferences {
    String getString(String key, String fallback);
    boolean getBoolean(String key, boolean fallback);
    Map<String, ?> getAll();
}
