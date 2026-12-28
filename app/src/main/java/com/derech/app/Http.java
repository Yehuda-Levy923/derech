package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** HTTP helpers. */
final class Http {
    static final String USER_AGENT = "Derech/2.4.2 (Android; personal public transport app)";

    // The timetable server doesn't send its intermediate certificate. Browsers download it from the address
    // in the server's certificate, but Android doesn't. This does the same, and the completed chain still has
    // to pass the system's trust check.

    private static SSLSocketFactory tolerantFactory;

    static HttpURLConnection open(String url, int timeout) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        if (connection instanceof HttpsURLConnection && url.startsWith("https://gtfs.mot.gov.il/")) {
            ((HttpsURLConnection) connection).setSSLSocketFactory(tolerantFactory());
        }
        return connection;
    }

    static byte[] get(String url, String accept, int timeout, int max) throws IOException {
        HttpURLConnection connection = open(url, timeout);
        if (accept != null) {
            connection.setRequestProperty("Accept", accept);
        }
        try {
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new HttpError(code, connection.getHeaderFieldInt("Retry-After", 0));
            }
            return read(connection.getInputStream(), max);
        } finally {
            connection.disconnect();
        }
    }

    static final class HttpError extends IOException {
        final int code;
        final int retryAfter;

        HttpError(int code, int wait) {
            super("the server answered " + code);
            this.code = code;
            this.retryAfter = wait;
        }
    }

    static byte[] read(InputStream in, int max) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(1 << 16);
        byte[] chunk = new byte[1 << 14];
        int count;
        while ((count = in.read(chunk)) > 0) {
            output.write(chunk, 0, count);
            if (output.size() > max) {
                throw new IOException("answer too large");
            }
        }
        return output.toByteArray();
    }

    private static synchronized SSLSocketFactory tolerantFactory() throws IOException {
        if (tolerantFactory != null) {
            return tolerantFactory;
        }
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore) null);
            X509TrustManager sys = null;
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager) {
                    sys = (X509TrustManager) manager;
                }
            }
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[] {new ChainCompletingTrustManager(sys)}, null);
            return tolerantFactory = sslContext.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IOException("secure connection not available", e);
        }
    }

    static final class ChainCompletingTrustManager implements X509TrustManager {
        private final X509TrustManager system;

        ChainCompletingTrustManager(X509TrustManager system) {
            this.system = system;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            system.checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return system.getAcceptedIssuers();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            CertificateException first;
            try {
                system.checkServerTrusted(chain, auth);
                return;
            } catch (CertificateException e) {
                first = e;
            }
            X509Certificate[] certificates = chain;
            for (int i = 0; i < 3; i++) {
                String url = issuerUrl(certificates[certificates.length - 1]);
                if (url == null) {
                    break;
                }
                X509Certificate up;
                try {
                    up = downloadCertificate(url);
                } catch (IOException e) {
                    break;
                }
                certificates = Arrays.copyOf(certificates, certificates.length + 1);
                certificates[certificates.length - 1] = up;
                try {
                    system.checkServerTrusted(certificates, auth);
                    return;
                } catch (CertificateException e) {
                    // Another intermediate may be missing.
                }
            }
            throw first;
        }
    }

    /** Returns the "CA Issuers" address from a certificate, or null. */
    static String issuerUrl(X509Certificate certificate) {
        byte[] extension = certificate.getExtensionValue("1.3.6.1.5.5.7.1.1");
        if (extension == null) {
            return null;
        }
        byte[] oid = {0x06, 0x08, 0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x30, 0x02, (byte) 0x86};
        for (int i = 0; i + oid.length < extension.length; i++) {
            int matched = 0;
            while (matched < oid.length && extension[i + matched] == oid[matched]) {
                matched++;
            }
            if (matched < oid.length) {
                continue;
            }
            int position = i + matched;
            int len = extension[position++] & 255;
            if (len > 127) {
                if (len != 0x81 || position >= extension.length) {
                    return null;
                }
                len = extension[position++] & 255;
            }
            if (position + len > extension.length) {
                return null;
            }
            String address = new String(extension, position, len, Charset.forName("US-ASCII"));
            return address.startsWith("http://") ? address : null;
        }
        return null;
    }

    /** Issuer certificates are served over plain HTTP; their signature is checked afterwards. */
    private static X509Certificate downloadCertificate(String url) throws IOException, CertificateException {
        URL address = new URL(url);
        Socket socket = new Socket();
        try {
            socket.connect(
                    new InetSocketAddress(address.getHost(), address.getPort() < 0 ? 80 : address.getPort()), 15000);
            socket.setSoTimeout(15000);
            String path = address.getFile().length() == 0 ? "/" : address.getFile();
            socket.getOutputStream()
                    .write(("GET "
                                    + path
                                    + " HTTP/1.0\r\nHost: "
                                    + address.getHost()
                                    + "\r\n"
                                    + "User-Agent: Derech/2.4.2\r\n"
                                    + "Connection: close\r\n\r\n")
                            .getBytes("US-ASCII"));
            byte[] all = read(socket.getInputStream(), 1 << 17);
            int current = 0;
            while (current + 3 < all.length
                    && !(all[current] == '\r'
                            && all[current + 1] == '\n'
                            && all[current + 2] == '\r'
                            && all[current + 3] == '\n')) {
                current++;
            }
            String head = new String(all, 0, Math.min(current, 40), "US-ASCII");
            if (head.indexOf(" 200") < 0 || current + 4 >= all.length) {
                throw new IOException("no certificate");
            }
            byte[] body = Arrays.copyOfRange(all, current + 4, all.length);
            Collection<? extends Certificate> certificates =
                    CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(body));
            if (certificates.isEmpty()) {
                throw new IOException("no certificate");
            }
            return (X509Certificate) certificates.iterator().next();
        } finally {
            socket.close();
        }
    }
}
