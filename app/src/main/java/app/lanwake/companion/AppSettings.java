package app.lanwake.companion;

import android.content.Context;
import android.content.SharedPreferences;

final class AppSettings {
    static final String NAME = "account_name";
    static final String KEY = "account_key";
    static final String MAC = "target_mac";
    static final String IPV4 = "target_ipv4";
    static final String RECEIVE = "receive_enabled";
    static final String STATUS = "receive_status";
    static final String HELPER_TAB = "helper_tab";
    static final String SEEN = "recent_requests";

    static SharedPreferences of(Context context) {
        return context.getSharedPreferences("wake", Context.MODE_PRIVATE);
    }

    static boolean shouldReceive(SharedPreferences settings) {
        return settings.getBoolean(RECEIVE, false)
                && !settings.getString(KEY, "").isEmpty()
                && !settings.getString(MAC, "").isEmpty();
    }
}
