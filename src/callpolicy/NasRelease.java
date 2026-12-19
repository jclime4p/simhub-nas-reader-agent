package callpolicy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

record NasRelease(String version, String fingerprint, String sipEnginePackage, String imsPackage,
                  String nasDialHash, String sipDialHash, String clientHash,
                  String voWifiPackage, String callClassesHash) {
    private static final String NAS_CALLS = "cc/forserein/simhub/nas/f";
    static final String NAS_DIAL = NAS_CALLS + "$l";

    static final NasRelease V114 = new NasRelease("1.1.4",
            "8fe2350fae20539658b6d2c8785a0f18ffe2bc4f99a9266b54c31d7633b8879f", "s/k", "s/p",
            "c0547df68d44820e3b719f2057b243fa16ef0e0135d83f9b1f06fa350ef8f9bf",
            "0dc0255857294993054543671fb104131f9ee4e51c7dfc750bf4986acb0fdd7e",
            "6e0d4c26a36cbf4923068958250fc6da945c5c797006b49f6d4782f909dc8c71", "s/i",
            "42b5e5ed146bdade88da46c02144a30761779a4987a73630f0456d79ddec8255");

    static final NasRelease V115 = new NasRelease("1.1.5",
            "ce26142d3e324f28405afa475010bce87359768e32e55e98c766efb9569fb3b4", "s/m", "s/r",
            "c29c710f392b3e39f69f2753798262a9a79cab8b173ab6e4f72f02985d7f371f",
            "1a1c7a38ee86e3b10cc4c6b12e7d96426985437eaf6294cd9356254a79c7105d",
            "9801c1efe066adaaddf7fcba67eb2b3eb56d87e7d990f18dca0a79fee3481b6e", "s/j",
            "8d4369daa359e50ea7c74c6a9e5d710c12ca682706804bdb23448610a79b5afb");

    static final NasRelease V116 = new NasRelease("1.1.6",
            "4f961e8f4a94aae25869ffe0814143a18b24686018c913420c2d73611614cf49",
            V115.sipEnginePackage(), V115.imsPackage(), V115.nasDialHash(), V115.sipDialHash(), V115.clientHash(),
            V115.voWifiPackage(), V115.callClassesHash());

    static final NasRelease V200 = new NasRelease("2.0.0",
            "5939ea3840e82261ca17ad9637d231843a9bee3b5b99ab10c03cf64b10939939",
            V116.sipEnginePackage(), V116.imsPackage(),
            "b8529cb6de5c7a0f75f1155e2955767d511660cb763899fd18085332a2338bf3",
            V116.sipDialHash(), V116.clientHash(), V116.voWifiPackage(),
            "ed90724968b1c040939484afcc393ecc337b382750797c694ca68673126f07d2");

    static final NasRelease V202 = new NasRelease("2.0.2",
            "c41334df8dd165502b3ca2b5cb5208ca350fb4eb153f46e851a4d84739fc52eb", "s/n", "s/s",
            "9ee20d5456238d9eadd710fb39d39d46a778194d7bbd8978f329bcf5ec7e74bd",
            "537b0991250d32fb98f35a13de75c9f586c3dcec4f83ced695112c0b7c3d43de",
            "ee545c8c7bb95847e3761ea6a61b76dbcfbe54fa5ed5191fb5effde38147087f", "s/k",
            "d59ccb969cce539a0646365bb863c731c464b4e1dd782abd3418ecbda4e2ad0c");

    static NasRelease forFingerprint(String fingerprint) {
        if (V114.fingerprint().equals(fingerprint)) return V114;
        if (V115.fingerprint().equals(fingerprint)) return V115;
        if (V116.fingerprint().equals(fingerprint)) return V116;
        if (V200.fingerprint().equals(fingerprint)) return V200;
        if (V202.fingerprint().equals(fingerprint)) return V202;
        return null;
    }

    static NasRelease forCompatibleClasses(Path app, ClassLoader loader)
            throws IOException, URISyntaxException, NoSuchAlgorithmException {
        try (var jar = new JarFile(app.toFile(), true, JarFile.OPEN_READ, JarFile.runtimeVersion())) {
            if (V202.callClassesHash.equals(V202.fingerprintCallClasses(jar, app, loader))) return V202;
            String sharedPackageClasses = V200.fingerprintCallClasses(jar, app, loader);
            if (V200.callClassesHash.equals(sharedPackageClasses)) return V200;
            if (V116.callClassesHash.equals(sharedPackageClasses)) return V116;
            if (V114.callClassesHash.equals(V114.fingerprintCallClasses(jar, app, loader))) return V114;
            return null;
        }
    }

    private String fingerprintCallClasses(JarFile jar, Path app, ClassLoader loader)
            throws IOException, URISyntaxException, NoSuchAlgorithmException {
        var entries = jar.versionedStream().map(JarEntry::getName).filter(this::isCallClass).sorted().toList();
        var aggregate = MessageDigest.getInstance("SHA-256");
        var classDigest = MessageDigest.getInstance("SHA-256");
        for (String entry : entries) {
            var resource = loader.getResource(entry);
            if (resource == null || !(resource.openConnection() instanceof JarURLConnection source)
                    || !app.equals(Path.of(source.getJarFileURL().toURI()).toRealPath())) {
                return null;
            }
            // Include the entry name and the hash of the bytes the JVM would resolve.
            aggregate.update(entry.getBytes(StandardCharsets.UTF_8));
            aggregate.update((byte) 0);
            try (var input = new DigestInputStream(source.getInputStream(), classDigest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
            aggregate.update(classDigest.digest());
        }
        return HexFormat.of().formatHex(aggregate.digest());
    }

    private boolean isCallClass(String name) {
        return name.endsWith(".class") && (name.equals(NAS_CALLS + ".class") || name.startsWith(NAS_CALLS + "$")
                || name.startsWith(sipEnginePackage + "/") || name.startsWith(imsPackage + "/")
                || name.startsWith(voWifiPackage + "/"));
    }

    String sipEngineClass(String name) { return sipEnginePackage + "/" + name; }
    String imsClass(String name) { return imsPackage + "/" + name; }

    Map<String, String> targetClasses() {
        return Map.of(NAS_DIAL, nasDialHash, imsClass("g$m"), sipDialHash, imsClass("g"), clientHash);
    }
}
