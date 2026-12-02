package callpolicy;

import java.util.Map;

record NasRelease(String version, String fingerprint, String sipEnginePackage, String imsPackage,
                  String nasDialHash, String sipDialHash, String clientHash) {
    static final String NAS_DIAL = "cc/forserein/simhub/nas/f$l";

    static final NasRelease V114 = new NasRelease("1.1.4",
            "8fe2350fae20539658b6d2c8785a0f18ffe2bc4f99a9266b54c31d7633b8879f", "s/k", "s/p",
            "c0547df68d44820e3b719f2057b243fa16ef0e0135d83f9b1f06fa350ef8f9bf",
            "0dc0255857294993054543671fb104131f9ee4e51c7dfc750bf4986acb0fdd7e",
            "6e0d4c26a36cbf4923068958250fc6da945c5c797006b49f6d4782f909dc8c71");

    static final NasRelease V115 = new NasRelease("1.1.5",
            "ce26142d3e324f28405afa475010bce87359768e32e55e98c766efb9569fb3b4", "s/m", "s/r",
            "c29c710f392b3e39f69f2753798262a9a79cab8b173ab6e4f72f02985d7f371f",
            "1a1c7a38ee86e3b10cc4c6b12e7d96426985437eaf6294cd9356254a79c7105d",
            "9801c1efe066adaaddf7fcba67eb2b3eb56d87e7d990f18dca0a79fee3481b6e");

    static NasRelease forFingerprint(String fingerprint) {
        if (V114.fingerprint().equals(fingerprint)) return V114;
        if (V115.fingerprint().equals(fingerprint)) return V115;
        return null;
    }

    String sipEngineClass(String name) { return sipEnginePackage + "/" + name; }
    String imsClass(String name) { return imsPackage + "/" + name; }

    Map<String, String> targetClasses() {
        return Map.of(NAS_DIAL, nasDialHash, imsClass("g$m"), sipDialHash, imsClass("g"), clientHash);
    }
}
