package org.telegram.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.util.Base64;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.PawgramRoute;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

final class PawgramAdmin {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final String OWNER = "LI3UBPP2bVCT63Rl1iLm+eNA/zWDwHvuB1pkkePwST8=";
    private final Activity activity;
    private final int account;
    private final String authorization;

    static boolean isOwner(int account) {
        UserConfig config = UserConfig.getInstance(account);
        var user = config.getCurrentUser();
        if (!PawgramRoute.isManaged(ApplicationLoader.applicationContext) || !config.isClientActivated()
                || user == null || user.phone == null || account != UserConfig.selectedAccount) return false;
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(
                    user.phone.replace("+", "").getBytes(StandardCharsets.US_ASCII));
            return OWNER.equals(Base64.encodeToString(fingerprint, Base64.NO_WRAP));
        } catch (Exception ignored) {
            return false;
        }
    }

    static void open(Activity activity, int account) {
        if (activity == null || !isOwner(account)) return;
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = AndroidUtilities.dp(20);
        form.setPadding(padding, 0, padding, 0);
        EditText login = new EditText(activity);
        login.setHint("Логин администратора Pawgram");
        login.setSingleLine(true);
        EditText password = new EditText(activity);
        password.setHint("Пароль администратора Pawgram");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(login);
        form.addView(password);
        new AlertDialog.Builder(activity).setTitle("Доступ к Pawgram").setView(form)
                .setPositiveButton("Войти", (d, w) -> {
                    String value = login.getText().toString().trim() + ":" + password.getText();
                    password.setText("");
                    new PawgramAdmin(activity, account, value).request("list", "");
                }).setNegativeButton("Отмена", null).show();
    }

    private PawgramAdmin(Activity activity, int account, String value) {
        this.activity = activity;
        this.account = account;
        authorization = "Basic " + Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private boolean active() {
        return !activity.isFinishing() && !activity.isDestroyed() && isOwner(account);
    }

    private void request(String action, String phone) {
        if (!active()) return;
        worker.execute(() -> {
            try {
                JSONObject result = exchange(action, phone);
                JSONArray rows = result.getJSONArray("numbers");
                ArrayList<String> labels = new ArrayList<>();
                labels.add("＋ Добавить номер");
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    labels.add((row.getBoolean("allowed") ? "Разрешён   " : "Заявка   ") + row.getString("phone"));
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (!active()) return;
                    new AlertDialog.Builder(activity).setTitle("Доступ к Pawgram")
                            .setItems(labels.toArray(new String[0]), (d, index) -> {
                                if (index == 0) addNumber();
                                else {
                                    JSONObject row = rows.optJSONObject(index - 1);
                                    confirm(row.optString("phone"), row.optBoolean("allowed"));
                                }
                            }).setNeutralButton("Обновить", (d, w) -> request("list", ""))
                            .setNegativeButton("Закрыть", null).show();
                });
            } catch (Exception ignored) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (active()) Toast.makeText(activity, "Проверьте доступ администратора и подключение к Pawgram", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void addNumber() {
        EditText field = new EditText(activity);
        field.setInputType(InputType.TYPE_CLASS_PHONE);
        field.setHint("+7…");
        new AlertDialog.Builder(activity).setTitle("Разрешить номер").setView(field)
                .setPositiveButton("Далее", (d, w) -> {
                    String phone = field.getText().toString().replaceAll("[ ()-]", "");
                    if (!phone.matches("\\+[1-9][0-9]{6,14}")) {
                        Toast.makeText(activity, "Укажите номер с кодом страны и +", Toast.LENGTH_LONG).show();
                        addNumber();
                    } else confirm(phone, false);
                }).setNegativeButton("Назад", (d, w) -> request("list", "")).show();
    }

    private void confirm(String phone, boolean allowed) {
        if (!active()) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity).setTitle(phone)
                .setMessage(allowed ? "Закрыть доступ к реле для всех устройств этого номера?" : "Разрешить вход с этим номером?")
                .setNegativeButton("Назад", (d, w) -> request("list", ""));
        if (!allowed) dialog.setNeutralButton("Отклонить", (d, w) -> request("reject", phone));
        dialog.setPositiveButton(allowed ? "Отозвать" : "Разрешить",
                (d, w) -> request(allowed ? "remove" : "allow", phone)).show();
    }

    private JSONObject exchange(String action, String phone) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection) new URL("https://pawgram.art/telegram/api/phones").openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestMethod("POST");
        c.setRequestProperty("Authorization", authorization);
        c.setRequestProperty("Content-Type", "application/json");
        c.setDoOutput(true);
        try {
            try (OutputStream out = c.getOutputStream()) {
                out.write(new JSONObject().put("action", action).put("phone", phone).toString().getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) throw new java.io.IOException();
            try (InputStream input = c.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (bytes.size() + n > 262144) throw new java.io.IOException();
                    bytes.write(buffer, 0, n);
                }
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally {
            c.disconnect();
        }
    }
}
