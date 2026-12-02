package callpolicy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/** Checks a number attestation issued after independent ownership verification. */
final class VerifiedNumberProof implements CallAllowlist.OwnershipVerifier {
    private static final String FORMAT = "simhub-call-number-proof-v1";
    private final PublicKey issuer;
    private final Path proof;

    VerifiedNumberProof(Path issuerKey, Path proof) throws IOException, GeneralSecurityException {
        byte[] key = Files.readAllBytes(issuerKey);
        issuer = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(key));
        this.proof = proof;
    }

    @Override
    public Optional<Instant> verificationExpiry(UUID installation, UUID owner, String normalizedNumber, Instant at) {
        try (var stream = Files.newInputStream(proof)) {
            byte[] data = stream.readNBytes(4097);
            if (data.length > 4096) return Optional.empty();
            String text = new String(data, StandardCharsets.US_ASCII);
            String[] lines = text.split("\n", -1);
            if (lines.length != 8 || !lines[7].isEmpty() || !FORMAT.equals(lines[0])
                    || !installation.toString().equals(lines[1]) || !owner.toString().equals(lines[2])
                    || !normalizedNumber.equals(lines[3])) {
                return Optional.empty();
            }

            Instant verifiedAt = Instant.parse(lines[4]);
            Instant expires = Instant.parse(lines[5]);
            if (verifiedAt.isAfter(at) || !at.isBefore(expires)) return Optional.empty();

            int signedLength = text.lastIndexOf('\n', text.length() - 2) + 1;
            Signature signature = Signature.getInstance("Ed25519");
            signature.initVerify(issuer);
            signature.update(data, 0, signedLength);
            return signature.verify(Base64.getDecoder().decode(lines[6])) ? Optional.of(expires) : Optional.empty();
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            return Optional.empty();
        }
    }
}
