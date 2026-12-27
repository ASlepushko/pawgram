package org.telegram.tgnet;

import android.content.Context;
import android.util.AtomicFile;

import org.telegram.messenger.R;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

public final class PawgramRoute {
    private static final String HOST = "pawgram.art";
    private static final int PORT = 19443;
    private static final int CONNECTION_LIMIT = 48;
    private static final Semaphore slots = new Semaphore(CONNECTION_LIMIT);
    private static final ExecutorService workers = Executors.newCachedThreadPool();
    private static ServerSocket listener;
    private static final String LOCAL_PASSWORD = newLocalPassword();
    private static volatile String routeKey;
    private static String boundPhone;
    private static boolean keyLoaded;
    private static final byte[] USER = "pawgram".getBytes(StandardCharsets.US_ASCII);

    public static boolean isManaged(Context context) {
        return context != null && "dev.pawgram.telegram".equals(context.getPackageName());
    }

    static String localPassword() {
        return LOCAL_PASSWORD;
    }

    private static String newLocalPassword() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return android.util.Base64.encodeToString(random, android.util.Base64.NO_WRAP);
    }

    private static AtomicFile keyFile(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "pawgram-route-key"));
    }

    private static synchronized void loadKey(Context context) {
        if (keyLoaded) {
            return;
        }
        try {
            String saved = new String(keyFile(context).readFully(), StandardCharsets.US_ASCII);
            int line = saved.indexOf('\n');
            if (line > 0) {
                boundPhone = saved.substring(0, line);
                saved = saved.substring(line + 1);
            }
            if (saved.matches("[0-9a-f]{64}")) {
                routeKey = saved;
            }
        } catch (IOException ignored) {
        }
        keyLoaded = true;
    }

    public static boolean needsKey(Context context) {
        loadKey(context);
        return routeKey == null;
    }

    static synchronized String keyForNumber(Context context, String phone) {
        loadKey(context);
        return phone.equals(boundPhone) ? routeKey : null;
    }

    public static boolean matchesLogin(Context context, String phone) {
        return keyForNumber(context, phone) != null;
    }

    static synchronized boolean saveKey(Context context, String key, String phone) {
        AtomicFile file = keyFile(context);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write((phone + "\n" + key).getBytes(StandardCharsets.US_ASCII));
            boundPhone = phone;
            file.finishWrite(output);
            routeKey = key;
            keyLoaded = true;
            return true;
        } catch (IOException error) {
            file.failWrite(output);
            return false;
        }
    }

    static synchronized int start(Context context) {
        loadKey(context);
        if (listener != null && !listener.isClosed()) {
            return listener.getLocalPort();
        }
        try {
            SSLSocketFactory factory = createFactory(context);
            ServerSocket server = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
            listener = server;
            workers.execute(() -> listen(server, factory));
            return server.getLocalPort();
        } catch (Exception error) {
            return 9;
        }
    }

    private static SSLSocketFactory createFactory(Context context) throws Exception {
        Certificate certificate;
        try (InputStream input = context.getResources().openRawResource(R.raw.pawgram_route_ca)) {
            certificate = CertificateFactory.getInstance("X.509").generateCertificate(input);
        }
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        trust.setCertificateEntry("pawgram", certificate);
        TrustManagerFactory manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        manager.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, manager.getTrustManagers(), null);
        return ssl.getSocketFactory();
    }

    private static void listen(ServerSocket server, SSLSocketFactory factory) {
        try {
            while (!server.isClosed()) {
                Socket local = server.accept();
                if (slots.tryAcquire()) {
                    workers.execute(() -> forward(local, factory));
                } else {
                    local.close();
                }
            }
        } catch (IOException ignored) {
            close(server);
        }
    }

    private static void forward(Socket local, SSLSocketFactory factory) {
        try (Socket client = local; Socket tcp = new Socket()) {
            client.setSoTimeout(10000);
            DataInputStream localInput = new DataInputStream(client.getInputStream());
            OutputStream localOutput = client.getOutputStream();
            if (!authenticateLocal(localInput, localOutput)) {
                return;
            }
            String key = routeKey;
            if (key == null) {
                localOutput.write(new byte[]{1, 1});
                return;
            }
            tcp.connect(new InetSocketAddress(HOST, PORT), 8000);
            tcp.setSoTimeout(10000);
            try (SSLSocket remote = (SSLSocket) factory.createSocket(tcp, HOST, PORT, true)) {
                SSLParameters params = remote.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                remote.setSSLParameters(params);
                remote.startHandshake();
                boolean authorized = authenticateRemote(remote, key);
                localOutput.write(new byte[]{1, (byte) (authorized ? 0 : 1)});
                if (!authorized) {
                    return;
                }
                client.setSoTimeout(0);
                remote.setSoTimeout(0);
                workers.execute(() -> copyAndClose(client, remote));
                copyAndClose(remote, client);
            }
        } catch (IOException ignored) {
            close(local);
        } finally {
            slots.release();
        }
    }

    private static boolean authenticateLocal(DataInputStream input, OutputStream output) throws IOException {
        if (input.readUnsignedByte() != 5) {
            return false;
        }
        int methodCount = input.readUnsignedByte();
        boolean acceptsPassword = false;
        for (int i = 0; i < methodCount; i++) {
            acceptsPassword |= input.readUnsignedByte() == 2;
        }
        output.write(new byte[]{5, (byte) (acceptsPassword ? 2 : 255)});
        if (!acceptsPassword || input.readUnsignedByte() != 1) {
            return false;
        }
        byte[] user = new byte[input.readUnsignedByte()];
        input.readFully(user);
        byte[] password = new byte[input.readUnsignedByte()];
        input.readFully(password);
        if (!MessageDigest.isEqual(USER, user)
                || !MessageDigest.isEqual(LOCAL_PASSWORD.getBytes(StandardCharsets.US_ASCII), password)) {
            output.write(new byte[]{1, 1});
            return false;
        }
        return true;
    }

    private static boolean authenticateRemote(SSLSocket remote, String key) throws IOException {
        OutputStream output = remote.getOutputStream();
        DataInputStream input = new DataInputStream(remote.getInputStream());
        output.write(new byte[]{5, 1, 2});
        if (input.readUnsignedShort() != 0x0502) {
            return false;
        }
        byte[] password = key.getBytes(StandardCharsets.US_ASCII);
        byte[] auth = new byte[3 + USER.length + password.length];
        auth[0] = 1;
        auth[1] = (byte) USER.length;
        System.arraycopy(USER, 0, auth, 2, USER.length);
        auth[2 + USER.length] = (byte) password.length;
        System.arraycopy(password, 0, auth, 3 + USER.length, password.length);
        output.write(auth);
        return input.readUnsignedShort() == 0x0100;
    }

    private static void copyAndClose(Socket from, Socket to) {
        try {
            InputStream input = from.getInputStream();
            OutputStream output = to.getOutputStream();
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
        } catch (IOException ignored) {
        } finally {
            close(from);
            close(to);
        }
    }

    private static void close(java.io.Closeable resource) {
        try {
            resource.close();
        } catch (IOException ignored) {
        }
    }
}
