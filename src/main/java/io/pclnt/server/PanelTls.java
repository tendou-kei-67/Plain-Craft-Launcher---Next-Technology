package io.pclnt.server;

import javax.net.ssl.*;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class PanelTls {
    record Identity(SSLContext context, String fingerprint, List<String> ips) {}

    static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String fingerprint(X509Certificate cert) throws GeneralSecurityException {
        return HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
    }

    static Identity identity(Path data) throws Exception {
        var ips = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
                .filter(a -> a instanceof Inet4Address && !a.isLinkLocalAddress() && !a.isLoopbackAddress())
                .sorted(Comparator.comparing(a -> !a.isSiteLocalAddress())).map(InetAddress::getHostAddress).distinct().toList();
        Files.createDirectories(data);
        Path store = data.resolve("panel.p12");
        Path key = data.resolve("panel-key");
        if (Files.notExists(key)) Files.writeString(key, token(), StandardOpenOption.CREATE_NEW);
        String password = Files.readString(key);
        var keys = KeyStore.getInstance("PKCS12");
        if (Files.exists(store)) {
            try (var in = Files.newInputStream(store)) { keys.load(in, password.toCharArray()); }
        } else keys.load(null, null);
        var cert = (X509Certificate) keys.getCertificate("pclnt");
        if (cert == null || cert.getNotAfter().getTime() < System.currentTimeMillis() + 86400000L ||
                !cert.getSubjectAlternativeNames().stream().map(item -> item.get(1)).toList().containsAll(ips)) {
            var bin = Path.of(System.getProperty("java.home"), "bin", java.io.File.separatorChar == '\\' ? "keytool.exe" : "keytool");
            if (!Files.isExecutable(bin)) throw new IOException("远程访问需要含 keytool 的 JDK 21 或更高版本");
            String san = "SAN=DNS:localhost,IP:127.0.0.1,IP:::1";
            for (var ip : ips) san += ",IP:" + ip;
            var tmp = data.resolve(UUID.randomUUID() + ".p12");
            var builder = new ProcessBuilder(bin.toString(), "-genkeypair", "-alias", "pclnt",
                    "-keyalg", "RSA", "-keysize", "3072", "-validity", "365",
                    "-ext", san, "-ext", "EKU=serverAuth", "-dname", "CN=PCL-NT Local Console",
                    "-storepass:env", "PCL_PANEL_KEY", "-storetype", "PKCS12", "-keystore", tmp.toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("PCL_PANEL_KEY", password);
            var proc = builder.start();
            if (!proc.waitFor(35, TimeUnit.SECONDS)) proc.destroyForcibly();
            if (proc.isAlive() || proc.exitValue() != 0) throw new IOException("无法生成本机 HTTPS 证书");
            try (var in = Files.newInputStream(tmp)) { keys.load(in, password.toCharArray()); }
            cert = (X509Certificate)keys.getCertificate("pclnt");
            Files.move(tmp, store, StandardCopyOption.REPLACE_EXISTING);
        }
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, password.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        return new Identity(context, fingerprint(cert), ips);
    }

    // First contact only collects the public certificate. No application data is transmitted.
    static X509Certificate probe(String host, int port) throws Exception {
        var seen = new AtomicReference<X509Certificate>();
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[]{new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] c, String type) throws CertificateException { throw new CertificateException(); }
            public void checkServerTrusted(X509Certificate[] c, String type) throws CertificateException {
                if (c.length > 0) seen.set(c[0]);
                throw new CertificateException("仅预览证书");
            }
        }}, null);
        try (var socket = (SSLSocket)tls.getSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(host, port), 6000);
            socket.setSoTimeout(6000);
            try { socket.startHandshake(); } catch (SSLException e) { if (seen.get() == null) throw e; }
        }
        var cert = seen.get();
        cert.checkValidity();
        return cert;
    }

    static SSLContext trust(X509Certificate cert) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", cert);
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(store);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, tm.getTrustManagers(), null);
        return tls;
    }
}
