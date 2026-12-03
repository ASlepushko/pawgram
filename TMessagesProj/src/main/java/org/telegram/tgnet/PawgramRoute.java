package org.telegram.tgnet;

import android.content.Context;

import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.R;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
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

final class PawgramRoute {
    private static final String HOST = "104.156.149.194";
    private static final int PORT = 19443;
    private static final int CONNECTION_LIMIT = 48;
    private static final Semaphore slots = new Semaphore(CONNECTION_LIMIT);
    private static final ExecutorService workers = Executors.newCachedThreadPool();
    private static ServerSocket listener;

    static boolean isManaged(Context context) {
        return "dev.pawgram.telegram".equals(context.getPackageName());
    }

    static String password() {
        return BuildConfig.PAWGRAM_ROUTE_TOKEN;
    }

    static synchronized int start(Context context) {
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
            tcp.connect(new InetSocketAddress(HOST, PORT), 8000);
            tcp.setSoTimeout(10000);
            try (SSLSocket remote = (SSLSocket) factory.createSocket(tcp, HOST, PORT, true)) {
                SSLParameters params = remote.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                remote.setSSLParameters(params);
                remote.startHandshake();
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
