package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.ui.Components.PawgramPanel;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongConsumer;

import javax.net.ssl.HttpsURLConnection;

public final class PawgramUpdater {
    private static final String DOWNLOADS = "https://pawgram.art/downloads/";
    private static final String MANIFEST = "https://pawgram.art/update/android.json";
    private static final long CHECK_INTERVAL = 6 * 60 * 60 * 1000L;
    private static final long RETRY_INTERVAL = 10 * 60 * 1000L;
    private static final long APK_LIMIT = 240 * 1024 * 1024L;
    private static final int INSTALL_PERMISSIONS = 47231;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static long checkAfter;
    private static boolean checking;
    public enum State { IDLE, WAITING_FOR_WIFI, DOWNLOADING, READY, FAILED }

    private static State state = State.IDLE;
    private static int progress;
    private static Release availableRelease;
    private static File readyApk;
    private static File pendingInstall;
    private static ConnectivityManager.NetworkCallback networkCallback;

    private record Release(String name, int version, long size, String sha256, String file) {}

    public static void check(Activity activity, boolean force, Runnable completed) {
        if (!force && !checking && state == State.WAITING_FOR_WIFI) {
            Context context = activity.getApplicationContext();
            if (getWifi(context) != null) {
                download(context, availableRelease, false);
            }
            completed.run();
            return;
        }
        if ((activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                || checking || state == State.DOWNLOADING || (!force && SystemClock.elapsedRealtime() < checkAfter)) {
            completed.run();
            return;
        }
        checking = true;
        Context context = activity.getApplicationContext();
        worker.execute(() -> {
            Release release = null;
            boolean usable = false;
            try {
                Release found = readRelease();
                if (found.version() > versionCode(installedPackage(context))) {
                    release = found;
                }
                usable = true;
            } catch (Exception error) {
                FileLog.e(error);
            }
            Release update = release;
            boolean checked = usable;
            AndroidUtilities.runOnUIThread(() -> {
                checking = false;
                checkAfter = SystemClock.elapsedRealtime() + (checked ? CHECK_INTERVAL : RETRY_INTERVAL);
                completed.run();
                if (update != null) {
                    if (state != State.READY || !update.equals(availableRelease) || !readyApk.isFile()) {
                        download(context, update, false);
                    }
                } else if (checked) {
                    stopWaitingForWifi(context);
                    availableRelease = null;
                    readyApk = null;
                    setState(State.IDLE);
                    if (force) {
                        showMessage(activity, R.string.PawgramUpdateLatest);
                    }
                } else if (force) {
                    showMessage(activity, R.string.PawgramUpdateCheckError);
                }
            });
        });
    }

    private static Release readRelease() throws Exception {
        HttpsURLConnection connection = connect(MANIFEST, null);
        try {
            if (connection.getResponseCode() != 200) {
                throw new IOException("Update manifest unavailable");
            }
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                transfer(input, bytes, 4096, null);
                JSONObject json = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                Release release = new Release(json.getString("versionName"), json.getInt("versionCode"),
                        json.getLong("size"), json.getString("sha256"), json.getString("file"));
                if (release.version() <= 0 || release.size() <= 0 || release.size() > APK_LIMIT
                        || !release.name().matches("[0-9][0-9A-Za-z.\\-]{0,40}")
                        || !release.sha256().matches("[a-f0-9]{64}")
                        || !release.file().equals("pawgram-" + release.name() + "-" + release.version() + "-arm64-release.apk")) {
                    throw new IOException("Invalid update manifest");
                }
                return release;
            }
        } finally {
            connection.disconnect();
        }
    }

    public static State getState() {
        return state;
    }

    public static int getProgress() {
        return progress;
    }

    public static void onBannerClick(Activity activity) {
        if (state == State.READY && readyApk.isFile()) {
            beginInstall(activity, readyApk);
        } else if (!checking && (state == State.FAILED || state == State.READY || state == State.WAITING_FOR_WIFI)) {
            download(activity.getApplicationContext(), availableRelease, true);
        }
    }

    private static void setState(State next) {
        state = next;
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateLoading);
    }

    private static void showMessage(Activity activity, int string) {
        if (visible(activity)) {
            Toast.makeText(activity, LocaleController.getPawgramString(string), Toast.LENGTH_SHORT).show();
        }
    }

    private static Network getWifi(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return null;
        Network network = manager.getActiveNetwork();
        NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? network : null;
    }

    private static void waitForWifi(Context context) {
        setState(State.WAITING_FOR_WIFI);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) {
            return;
        }
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (state == State.WAITING_FOR_WIFI && !checking && getWifi(context) != null) {
                            download(context, availableRelease, false);
                        }
                    });
                }
            }
        };
        try {
            manager.registerDefaultNetworkCallback(callback);
            networkCallback = callback;
        } catch (RuntimeException error) {
            FileLog.e(error);
        }
    }

    private static void stopWaitingForWifi(Context context) {
        if (networkCallback != null) {
            context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
            networkCallback = null;
        }
    }

    private static void download(Context context, Release release, boolean allowMetered) {
        if (state == State.DOWNLOADING) {
            return;
        }
        stopWaitingForWifi(context);
        availableRelease = release;
        readyApk = null;
        progress = 0;
        setState(State.DOWNLOADING);
        worker.execute(() -> {
            File apk = null;
            boolean waitingForWifi = false;
            try {
                apk = downloadAndVerify(context, release, allowMetered);
                waitingForWifi = apk == null;
            } catch (IOException error) {
                waitingForWifi = !allowMetered && getWifi(context) == null;
                if (!waitingForWifi) FileLog.e(error);
            } catch (Exception error) {
                FileLog.e(error);
            }
            File verified = apk;
            boolean waiting = waitingForWifi;
            AndroidUtilities.runOnUIThread(() -> {
                if (waiting) {
                    waitForWifi(context);
                    return;
                }
                readyApk = verified;
                if (verified == null) {
                    checkAfter = SystemClock.elapsedRealtime() + RETRY_INTERVAL;
                }
                setState(verified == null ? State.FAILED : State.READY);
            });
        });
    }

    private static void reportProgress(int percentage) {
        AndroidUtilities.runOnUIThread(() -> {
            if (state == State.DOWNLOADING && progress != percentage) {
                progress = percentage;
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateLoading);
            }
        });
    }

    private static File downloadAndVerify(Context context, Release release, boolean allowMetered) throws Exception {
        File directory = new File(context.getCacheDir(), "pawgram-updates");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create update cache");
        }
        File target = new File(directory, "update.apk");
        if (target.isFile() && target.length() == release.size()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new FileInputStream(target)) {
                transfer(input, null, release.size(), digest);
            }
            if (release.sha256().equals(hex(digest.digest()))) {
                verifyPackage(context, release, target);
                return target;
            }
        }
        Network wifi = allowMetered ? null : getWifi(context);
        if (!allowMetered && wifi == null) {
            return null;
        }
        File temporary = File.createTempFile("download-", ".apk", directory);
        try {
            HttpsURLConnection connection = connect(DOWNLOADS + release.file(), wifi);
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                if (connection.getResponseCode() != 200) {
                    throw new IOException("Update download unavailable");
                }
                try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(temporary)) {
                    long size = transfer(input, output, release.size(), digest, new LongConsumer() {
                        private int lastPercentage;

                        @Override
                        public void accept(long downloaded) {
                            int percentage = (int) (downloaded * 100 / release.size());
                            if (percentage != lastPercentage) {
                                lastPercentage = percentage;
                                reportProgress(percentage);
                            }
                        }
                    });
                    if (size != release.size() || !release.sha256().equals(hex(digest.digest()))) {
                        throw new IOException("Update checksum mismatch");
                    }
                }
            } finally {
                connection.disconnect();
            }
            verifyPackage(context, release, temporary);
            if (!temporary.renameTo(target)) {
                throw new IOException("Cannot store verified update");
            }
            return target;
        } finally {
            temporary.delete();
        }
    }

    private static void verifyPackage(Context context, Release release, File apk) throws Exception {
        PackageInfo installed = installedPackage(context);
        PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(
                apk.getAbsolutePath(), signatureFlag());
        if (candidate == null || !context.getPackageName().equals(candidate.packageName)
                || versionCode(candidate) != release.version() || versionCode(candidate) <= versionCode(installed)
                || signers(candidate) == null || !Arrays.equals(signers(candidate), signers(installed))) {
            throw new IOException("APK package, version, or signature mismatch");
        }
    }

    private static void beginInstall(Activity activity, File apk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.getPackageManager().canRequestPackageInstalls()) {
            PawgramPanel.show(activity, LocaleController.getPawgramString(R.string.PawgramUpdateTitle),
                    null, LocaleController.getPawgramString(R.string.PawgramUpdateAllowInstall), false,
                    LocaleController.getPawgramString(R.string.PawgramUpdateSettings), () -> {
                        pendingInstall = apk;
                        try {
                            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName())), INSTALL_PERMISSIONS);
                        } catch (Exception error) {
                            pendingInstall = null;
                            notify(activity, R.string.PawgramUpdateInstallError);
                        }
                    }, LocaleController.getPawgramString(R.string.PawgramLater));
            return;
        }
        try {
            Uri content = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", apk);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(content, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(install);
        } catch (Exception error) {
            notify(activity, R.string.PawgramUpdateInstallError);
        }
    }

    public static boolean onActivityResult(Activity activity, int requestCode) {
        if (requestCode != INSTALL_PERMISSIONS) {
            return false;
        }
        File apk = pendingInstall;
        pendingInstall = null;
        if (apk != null && apk.isFile() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && activity.getPackageManager().canRequestPackageInstalls()) {
            beginInstall(activity, apk);
        }
        return true;
    }

    private static HttpsURLConnection connect(String address, Network network) throws IOException {
        URL url = new URL(address);
        HttpsURLConnection connection = (HttpsURLConnection) (network == null ? url.openConnection() : network.openConnection(url));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(15000);
        return connection;
    }

    private static long transfer(InputStream input, OutputStream output, long limit, MessageDigest digest) throws IOException {
        return transfer(input, output, limit, digest, null);
    }

    private static long transfer(InputStream input, OutputStream output, long limit, MessageDigest digest, LongConsumer progress) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long size = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            size += count;
            if (size > limit) {
                throw new IOException("Update response exceeds expected size");
            }
            if (output != null) {
                output.write(buffer, 0, count);
            }
            if (digest != null) {
                digest.update(buffer, 0, count);
            }
            if (progress != null) {
                progress.accept(size);
            }
        }
        return size;
    }

    private static String hex(byte[] value) {
        char[] result = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            result[i * 2] = Character.forDigit((value[i] & 0xff) >>> 4, 16);
            result[i * 2 + 1] = Character.forDigit(value[i] & 0xf, 16);
        }
        return new String(result);
    }

    private static boolean visible(Activity activity) {
        return !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void notify(Activity activity, int string) {
        PawgramPanel.show(activity, LocaleController.getPawgramString(R.string.PawgramUpdateTitle),
                null, LocaleController.getPawgramString(string), false, LocaleController.getPawgramString(R.string.OK), null, null);
    }

    private static PackageInfo installedPackage(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), signatureFlag());
    }

    private static int signatureFlag() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private static Signature[] signers(PackageInfo pack) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return pack.signingInfo == null ? null : pack.signingInfo.getApkContentsSigners();
        }
        return pack.signatures;
    }

    private static long versionCode(PackageInfo pack) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? pack.getLongVersionCode() : pack.versionCode;
    }

    private PawgramUpdater() {}
}
