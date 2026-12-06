package app.lanwake.companion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.net.Inet4Address;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    static final String OPEN_HELPER = "open_helper";
    private static final int ASK_NOTIFICATIONS = 1;
    private static final String COMPUTER_PAGE =
            "https://pc-wake-remote-1bd1ac.buxingjun.chatgpt.site/";
    private static final int BACKGROUND = Color.rgb(241, 245, 250);
    private static final int INK = Color.rgb(22, 36, 58);
    private static final int MUTED = Color.rgb(79, 98, 124);
    private static final int BLUE = Color.rgb(35, 90, 204);
    private static final int SOFT_BLUE = Color.rgb(226, 235, 251);
    private static final int OUTLINE = Color.rgb(211, 222, 237);

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (preferences, key) -> {
                if (AppSettings.STATUS.equals(key)) {
                    refreshHelper();
                }
            };
    private SharedPreferences settings;
    private LinearLayout page;
    private TextView helperStatus;
    private Button batteryButton;
    private Button wakeButton;
    private TextView wakeStatus;
    private boolean helperTab;
    private boolean busy;
    private boolean askingNotifications;
    private String lastWakeMessage = "";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = AppSettings.of(this);
        helperTab = getIntent().getBooleanExtra(OPEN_HELPER,
                settings.getBoolean(AppSettings.HELPER_TAB, false));
        settings.registerOnSharedPreferenceChangeListener(preferenceListener);
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(OPEN_HELPER, false)) {
            showTab(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshHelper();
        if (!askingNotifications && AppSettings.shouldReceive(settings)
                && !RelayService.isRunning()) {
            startRelay();
        }
    }

    private void render() {
        helperStatus = null;
        batteryButton = null;
        wakeButton = null;
        wakeStatus = null;

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(28), dp(22), dp(24));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        setContentView(scroll);
        line(page, text("电脑唤醒 3.4", 31, INK, true), 0);
        if (settings.getString(AppSettings.KEY, "").isEmpty()) {
            showLogin();
        } else {
            showHome();
        }
    }

    private void showLogin() {
        line(page, text("两台手机使用同一组账号名和口令。", 15, MUTED, false), 8);
        LinearLayout box = card(26);
        EditText account = field(box, "账号名", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        account.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        EditText password = field(box, "口令（至少 12 位）", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setSaveEnabled(false);
        CheckBox reveal = new CheckBox(this);
        reveal.setText("显示口令");
        reveal.setTextColor(MUTED);
        reveal.setOnCheckedChangeListener((ignored, checked) -> {
            password.setTransformationMethod(checked ? null : PasswordTransformationMethod.getInstance());
            password.setSelection(password.length());
        });
        line(box, reveal, 4);
        Button random = button("生成随机口令", false);
        random.setOnClickListener(v -> {
            password.setText(WakeProtocol.randomPassword());
            reveal.setChecked(true);
            password.setSelection(password.length());
        });
        line(box, random, 8);
        Button login = button("登录", true);
        line(box, login, 14);
        login.setOnClickListener(v -> {
            String name;
            try {
                name = WakeProtocol.accountName(account.getText().toString());
            } catch (IllegalArgumentException e) {
                account.setError(e.getMessage());
                return;
            }
            if (password.length() < 12) {
                password.setError("口令至少 12 位");
                return;
            }
            char[] secret = new char[password.length()];
            password.getText().getChars(0, secret.length, secret, 0);
            login.setEnabled(false);
            login.setText("正在登录…");
            hideKeyboard();
            work.execute(() -> signIn(name, secret, login));
        });
    }

    private void signIn(String name, char[] secret, Button login) {
        try {
            String key = WakeProtocol.accountKey(name, secret);
            boolean saved = settings.edit().putString(AppSettings.NAME, name)
                    .putString(AppSettings.KEY, key).commit();
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                if (saved) {
                    render();
                } else {
                    loginFailed(login);
                }
            });
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    loginFailed(login);
                }
            });
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    private void loginFailed(Button login) {
        login.setEnabled(true);
        login.setText("登录");
        Toast.makeText(this, "无法保存登录信息，请重试。", Toast.LENGTH_SHORT).show();
    }

    private void showHome() {
        LinearLayout accountRow = new LinearLayout(this);
        accountRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView account = text("账号  " + settings.getString(AppSettings.NAME, ""), 14, MUTED, false);
        accountRow.addView(account, new LinearLayout.LayoutParams(0, -2, 1));
        Button signOut = button("退出登录", false);
        signOut.setOnClickListener(v -> confirmLogout());
        accountRow.addView(signOut, new LinearLayout.LayoutParams(-2, -2));
        line(page, accountRow, 8);

        LinearLayout tabs = new LinearLayout(this);
        Button remote = button("外出控制", !helperTab);
        Button helper = button("辅助机", helperTab);
        remote.setOnClickListener(v -> showTab(false));
        helper.setOnClickListener(v -> showTab(true));
        tabs.addView(remote, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams helperParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        helperParams.setMarginStart(dp(10));
        tabs.addView(helper, helperParams);
        line(page, tabs, 20);

        if (helperTab) {
            showHelper();
        } else {
            showController();
        }
    }

    private void showTab(boolean helper) {
        helperTab = helper;
        settings.edit().putBoolean(AppSettings.HELPER_TAB, helper).apply();
        render();
    }

    private void showController() {
        LinearLayout box = card(18);
        line(box, text("远程开机", 23, INK, true), 0);
        wakeStatus = text(lastWakeMessage.isEmpty()
                ? "辅助机开启后台接收后，即可从这里唤醒。" : lastWakeMessage, 15, MUTED, false);
        wakeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        line(box, wakeStatus, 10);
        wakeButton = button(busy ? "正在唤醒…" : "唤醒电脑", true);
        wakeButton.setMinHeight(dp(56));
        wakeButton.setEnabled(!busy);
        wakeButton.setOnClickListener(v -> remoteWake());
        line(box, wakeButton, 20);
    }

    private void remoteWake() {
        if (busy) {
            return;
        }
        String key = settings.getString(AppSettings.KEY, "");
        busy = true;
        setWakeStatus("正在发送，等待辅助机回执…");
        work.execute(() -> {
            String message;
            try {
                message = formatResult(Ntfy.sendWake(new WakeProtocol(key)));
            } catch (Ntfy.RequestTimeout e) {
                message = e.published
                        ? "指令已提交，未收到辅助机回执。请核对两台手机的账号、口令和接收状态。"
                        : "连接唤醒服务超时，请检查外出端的网络。";
            } catch (IOException | IllegalArgumentException e) {
                message = "唤醒服务连接失败，请检查网络后再试。";
            }
            String result = message;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    busy = false;
                    setWakeStatus(result);
                }
            });
        });
    }

    private void setWakeStatus(String message) {
        lastWakeMessage = message;
        if (wakeStatus != null) {
            wakeStatus.setText(message);
            wakeButton.setEnabled(!busy);
            wakeButton.setText(busy ? "正在唤醒…" : "唤醒电脑");
        }
    }

    private void showHelper() {
        LinearLayout box = card(18);
        line(box, text("辅助机后台接收", 23, INK, true), 0);
        line(box, text("让这台手机连到目标电脑所在的 Wi-Fi。", 14, MUTED, false), 8);
        EditText mac = field(box, "目标电脑网卡 MAC", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mac.setHint("02:1A:2B:3C:4D:5E");
        mac.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        mac.setText(settings.getString(AppSettings.MAC, ""));
        EditText ipv4 = field(box, "电脑 IPv4（选填）", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ipv4.setHint("例如 192.168.1.10");
        ipv4.setFilters(new InputFilter[]{new InputFilter.LengthFilter(15)});
        ipv4.setText(settings.getString(AppSettings.IPV4, ""));
        line(box, text("填写后直接发到该 IP，留空时使用自动广播。", 14, MUTED, false), 8);
        boolean enabled = AppSettings.shouldReceive(settings);
        mac.setEnabled(!enabled);
        ipv4.setEnabled(!enabled);
        helperStatus = text("", 15, MUTED, false);
        helperStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        line(box, helperStatus, 12);
        Button toggle = button(enabled ? "停止后台接收" : "开启后台接收", true);
        line(box, toggle, 12);
        toggle.setOnClickListener(v -> {
            if (enabled) {
                settings.edit().putBoolean(AppSettings.RECEIVE, false).apply();
                stopService(new Intent(this, RelayService.class));
                render();
            } else {
                enableRelay(mac, ipv4);
            }
        });

        Button local = button("局域网试唤醒", false);
        line(box, local, 8);
        local.setOnClickListener(v -> localWake(mac, ipv4, local));
        batteryButton = button("", false);
        batteryButton.setOnClickListener(v -> openBatterySettings());
        line(box, batteryButton, 8);
        Button browser = button("复制电脑用的唤醒链接", false);
        browser.setOnClickListener(v -> copyComputerLink());
        line(box, browser, 8);
        refreshHelper();
    }

    private void enableRelay(EditText macField, EditText ipv4Field) {
        String address = macField.getText().toString().trim().toUpperCase(Locale.ROOT);
        try {
            LanWake.mac(address);
        } catch (IllegalArgumentException e) {
            macField.setError(e.getMessage());
            return;
        }
        Inet4Address target;
        try {
            target = LanWake.targetIpv4(ipv4Field.getText().toString());
        } catch (IllegalArgumentException e) {
            ipv4Field.setError(e.getMessage());
            return;
        }
        editTarget(address, target)
                .putBoolean(AppSettings.RECEIVE, true)
                .putString(AppSettings.STATUS, RelayService.CONNECTING).apply();
        hideKeyboard();
        render();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            askingNotifications = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFICATIONS);
        } else {
            startRelay();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == ASK_NOTIFICATIONS) {
            askingNotifications = false;
            if (AppSettings.shouldReceive(settings)) {
                startRelay();
            }
        }
    }

    private void startRelay() {
        settings.edit().putString(AppSettings.STATUS, RelayService.CONNECTING).apply();
        RelayService.start(this);
    }

    private void refreshHelper() {
        if (helperStatus == null || settings == null) {
            return;
        }
        boolean enabled = AppSettings.shouldReceive(settings);
        helperStatus.setText(enabled ? settings.getString(AppSettings.STATUS, RelayService.CONNECTING)
                : "后台接收已关闭");
        PowerManager power = getSystemService(PowerManager.class);
        boolean exempt = power.isIgnoringBatteryOptimizations(getPackageName());
        batteryButton.setText(exempt ? "电池设置 · 已允许后台运行" : "电池设置 · 允许持续接收");
    }

    private void openBatterySettings() {
        PowerManager power = getSystemService(PowerManager.class);
        String action = power.isIgnoringBatteryOptimizations(getPackageName())
                ? Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                : Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS;
        Uri app = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(action, app));
        } catch (RuntimeException ignored) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app));
        }
    }

    private void localWake(EditText macField, EditText ipv4Field, Button local) {
        String mac = macField.getText().toString().trim().toUpperCase(Locale.ROOT);
        byte[] address;
        try {
            address = LanWake.mac(mac);
        } catch (IllegalArgumentException e) {
            macField.setError(e.getMessage());
            return;
        }
        Inet4Address target;
        try {
            target = LanWake.targetIpv4(ipv4Field.getText().toString());
        } catch (IllegalArgumentException e) {
            ipv4Field.setError(e.getMessage());
            return;
        }
        editTarget(mac, target).apply();
        hideKeyboard();
        local.setEnabled(false);
        work.execute(() -> {
            String status = LanWake.send(this, address, target);
            String result = target != null && WakeProtocol.SENT.equals(status)
                    ? "已向 " + target.getHostAddress() + " 和局域网广播发送 UDP 9 唤醒包。"
                    : formatResult(status);
            if (WakeProtocol.FAILED.equals(status) && !LanWake.lastFailure().isEmpty()) {
                result = "局域网唤醒包发送失败：" + LanWake.lastFailure();
            }
            String resultMessage = result;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    local.setEnabled(true);
                    Toast.makeText(this, resultMessage, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private SharedPreferences.Editor editTarget(String mac, Inet4Address target) {
        return settings.edit().putString(AppSettings.MAC, mac)
                .putString(AppSettings.IPV4, target == null ? "" : target.getHostAddress());
    }

    private String formatResult(String result) {
        if (WakeProtocol.SENT.equals(result)) {
            return "已提交唤醒包，等待电脑上线。";
        }
        if (WakeProtocol.NO_LAN.equals(result)) {
            return "辅助机未找到同网段连接，请检查 Wi-Fi 和电脑 IP。";
        }
        return "局域网唤醒包发送失败。";
    }

    private void copyComputerLink() {
        String key = settings.getString(AppSettings.KEY, "");
        ClipData clip = ClipData.newPlainText("电脑唤醒链接", COMPUTER_PAGE + "#k=" + key);
        if (Build.VERSION.SDK_INT >= 33) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
        }
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        Toast.makeText(this, "已复制。链接包含配对密钥，请自己保留。", Toast.LENGTH_LONG).show();
    }

    private void confirmLogout() {
        if (busy) {
            return;
        }
        new AlertDialog.Builder(this).setTitle("退出本机账号？")
                .setMessage("退出后，本机的后台接收会停止。")
                .setNegativeButton("取消", null)
                .setPositiveButton("退出", (dialog, which) -> {
                    settings.edit().remove(AppSettings.NAME).remove(AppSettings.KEY)
                            .remove(AppSettings.SEEN).putBoolean(AppSettings.RECEIVE, false).apply();
                    stopService(new Intent(this, RelayService.class));
                    lastWakeMessage = "";
                    render();
                }).show();
    }

    private LinearLayout card(int top) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(Color.WHITE, 20, OUTLINE));
        box.setPadding(dp(18), dp(19), dp(18), dp(18));
        line(page, box, top);
        return box;
    }

    private EditText field(LinearLayout parent, String label, int inputType) {
        TextView name = text(label, 14, INK, true);
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        name.setLabelFor(input.getId());
        line(parent, name, parent.getChildCount() == 0 ? 0 : 16);
        input.setSingleLine(true);
        input.setInputType(inputType);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setTextSize(16);
        input.setMinHeight(dp(48));
        input.setPadding(dp(12), dp(5), dp(12), dp(5));
        input.setBackground(rounded(BACKGROUND, 11, OUTLINE));
        line(parent, input, 7);
        return input;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextColor(color);
        result.setTextSize(size);
        if (bold) {
            result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return result;
    }

    private Button button(String label, boolean primary) {
        Button result = new Button(this);
        result.setText(label);
        result.setAllCaps(false);
        result.setTextSize(15);
        result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        result.setMinHeight(dp(44));
        result.setPadding(dp(12), dp(8), dp(12), dp(8));
        result.setTextColor(primary ? Color.WHITE : BLUE);
        result.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30345B9F),
                rounded(primary ? BLUE : SOFT_BLUE, 12, Color.TRANSPARENT), null));
        return result;
    }

    private GradientDrawable rounded(int fill, int radius, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        if (border != Color.TRANSPARENT) {
            drawable.setStroke(dp(1), border);
        }
        return drawable;
    }

    private void line(LinearLayout parent, View view, int start) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(start);
        parent.addView(view, params);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(page.getWindowToken(), 0);
        page.requestFocus();
    }

    @Override
    protected void onDestroy() {
        settings.unregisterOnSharedPreferenceChangeListener(preferenceListener);
        work.shutdown();
        super.onDestroy();
    }
}
