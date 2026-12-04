package org.telegram.tgnet;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import org.json.JSONObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.Components.PawgramPanel;
import org.telegram.messenger.UserConfig;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

public final class PawgramEnrollment {
    private static final String API = "https://paw.pawsoft.ru/telegram/api/enroll/";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static void openForAccount(Activity activity, int account) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        var user = UserConfig.getInstance(account).getCurrentUser();
        if (user == null || user.phone == null || user.phone.isEmpty()) {
            showMessage(activity, R.string.PawgramEnrollUseLogin);
            return;
        }
        ConnectionsManager manager = ConnectionsManager.getInstance(account);
        int state = manager.getConnectionState();
        if (!PawgramRoute.needsKey(activity) && (state == ConnectionsManager.ConnectionStateConnected
                || state == ConnectionsManager.ConnectionStateUpdating)) {
            showMessage(activity, R.string.PawgramEnrollAccessActive);
            return;
        }
        requestApproval(activity, user.phone.startsWith("+") ? user.phone : "+" + user.phone, manager::resumeNetworkMaybe);
    }

    public static void confirmLoginPhone(Activity activity, String displayNumber, String phone, Runnable confirmed) {
        boolean needsApproval = PawgramRoute.needsKey(activity);
        if (!validPhone(phone)) {
            showMessage(activity, R.string.PawgramEnrollInvalid);
            return;
        }
        PawgramPanel.show(activity, LocaleController.getPawgramString(R.string.PawgramConfirmNumber),
                displayNumber, LocaleController.getPawgramString(needsApproval
                        ? R.string.PawgramConfirmApprovalNote : R.string.PawgramConfirmLoginNote),
                false, LocaleController.getPawgramString(R.string.PawgramConfirm), () -> {
                    if (needsApproval) {
                        showWaiting(activity, phone, confirmed);
                    } else {
                        confirmed.run();
                    }
                }, LocaleController.getPawgramString(R.string.PawgramEditNumber));
    }

    public static void requestApproval(Activity activity, String phone, Runnable approved) {
        if (!validPhone(phone)) {
            showMessage(activity, R.string.PawgramEnrollInvalid);
            return;
        }
        PawgramPanel.show(activity, LocaleController.getPawgramString(R.string.PawgramEnrollTitle), phone,
                LocaleController.getPawgramString(R.string.PawgramConfirmApprovalNote), false,
                LocaleController.getPawgramString(R.string.PawgramEnrollSend), () -> showWaiting(activity, phone, approved),
                LocaleController.getPawgramString(R.string.Cancel));
    }

    private static boolean validPhone(String phone) {
        return phone.matches("\\+[1-9][0-9]{6,14}");
    }

    private static void showWaiting(Activity activity, String phone, Runnable approved) {
        PawgramPanel dialog = PawgramPanel.show(activity,
                LocaleController.getPawgramString(R.string.PawgramEnrollWaitingTitle), null,
                LocaleController.getPawgramString(R.string.PawgramEnrollPending), true,
                null, null, LocaleController.getPawgramString(R.string.PawgramLater));
        Context context = activity.getApplicationContext();
        Runnable poll = new Runnable() {
            private boolean submitted;

            @Override
            public void run() {
                if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                worker.execute(() -> {
                    String result;
                    try {
                        String key = pendingKey(context, phone);
                        JSONObject payload = new JSONObject().put("digest", hex(
                                MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII))));
                        if (!submitted) {
                            payload.put("phone", phone);
                        }
                        result = exchange(submitted ? "status" : "request", payload);
                        if ("approved".equals(result)) {
                            if (PawgramRoute.saveKey(context, key)) {
                                pendingFile(context).delete();
                            } else {
                                result = "error";
                            }
                        }
                    } catch (Exception ignored) {
                        result = "error";
                    }
                    String state = result;
                    main.post(() -> update(state));
                });
            }

            private void update(String state) {
                if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                switch (state) {
                    case "approved":
                        dialog.dismiss();
                        approved.run();
                        return;
                    case "revoked":
                    case "expired":
                        dialog.dismiss();
                        showMessage(activity, R.string.PawgramEnrollClosed);
                        return;
                    case "pending":
                        submitted = true;
                        dialog.setMessage(LocaleController.getPawgramString(R.string.PawgramEnrollPending));
                        break;
                    default:
                        if ("not_found".equals(state)) {
                            submitted = false;
                        }
                        dialog.setMessage(LocaleController.getPawgramString(R.string.PawgramEnrollRetry));
                }
                main.postDelayed(this, 8000);
            }
        };
        dialog.onDismiss(() -> main.removeCallbacks(poll));
        poll.run();
    }

    private static void showMessage(Activity activity, int message) {
        PawgramPanel.show(activity, LocaleController.getPawgramString(R.string.PawgramEnrollTitle), null,
                LocaleController.getPawgramString(message), false,
                LocaleController.getPawgramString(R.string.OK), null, null);
    }

    private static AtomicFile pendingFile(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "pawgram-pending-enrollment"));
    }

    private static String pendingKey(Context context, String phone) throws IOException {
        AtomicFile file = pendingFile(context);
        try {
            String[] pending = new String(file.readFully(), StandardCharsets.US_ASCII).split("\n");
            if (pending.length == 2 && phone.equals(pending[0]) && pending[1].matches("[0-9a-f]{64}")) {
                return pending[1];
            }
        } catch (java.io.FileNotFoundException ignored) {
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String key = hex(random);
        FileOutputStream output = file.startWrite();
        try {
            output.write((phone + "\n" + key).getBytes(StandardCharsets.US_ASCII));
            file.finishWrite(output);
        } catch (IOException error) {
            file.failWrite(output);
            throw error;
        }
        return key;
    }

    private static String exchange(String action, JSONObject payload) throws Exception {
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection = (HttpsURLConnection) new URL(API + action).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(6000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setFixedLengthStreamingMode(body.length);
        connection.setDoOutput(true);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            if (connection.getResponseCode() != 200) {
                return "error";
            }
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[256];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 512) {
                        throw new IOException("Invalid approval response");
                    }
                    bytes.write(buffer, 0, count);
                }
                return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).getString("state");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String hex(byte[] value) {
        char[] result = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            result[i * 2] = HEX[(value[i] & 0xff) >>> 4];
            result[i * 2 + 1] = HEX[value[i] & 0xf];
        }
        return new String(result);
    }
}
