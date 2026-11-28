import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;
import jdk.internal.org.objectweb.asm.*;

/** Version-specific experimental capacity configuration for SimHub NAS 1.1.4. */
public final class SimHubReaderAgent {
    private static final String TARGET = "cc/forserein/simhub/nas/m";
    private static final String HASH = "c9edef650c4df1ec966a5c07c05ec844f44a16754df0b9c8f02aef929aee12bc";
    private static final String DESC = "(Ljava/util/Collection;Ljava/util/Collection;)Ljava/util/List;";
    public static void premain(String args, Instrumentation instrumentation) {
        String value = System.getenv("SIMHUB_MAX_READERS");
        int limit;
        try {
            limit = value == null || value.isBlank() ? 2 : Integer.parseInt(value.trim());
            if (limit < 2 || limit > 16) throw new IllegalArgumentException("expected 2..16");
        } catch (IllegalArgumentException e) {
            System.err.println("[simhub-reader-agent] Invalid SIMHUB_MAX_READERS; original limit retained.");
            return;
        }
        if (limit == 2) {
            System.err.println("[simhub-reader-agent] Default capacity 2; no changes.");
            return;
        }
        final int capacity = limit;
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> type,
                ProtectionDomain domain, byte[] bytes) {
                if (!TARGET.equals(name)) return null;
                try {
                    String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    if (!HASH.equals(actual)) {
                        System.err.println("[simhub-reader-agent] Target hash mismatch; original limit retained.");
                        return null;
                    }
                    ClassReader reader = new ClassReader(bytes);
                    ClassWriter writer = new ClassWriter(reader, 0);
                    int[] count = {0};
                    reader.accept(new ClassVisitor(Opcodes.ASM8, writer) {
                        @Override public MethodVisitor visitMethod(int access, String method, String desc,
                            String signature, String[] exceptions) {
                            MethodVisitor mv = super.visitMethod(access, method, desc, signature, exceptions);
                            if (!"a".equals(method) || !DESC.equals(desc)) return mv;
                            return new MethodVisitor(Opcodes.ASM8, mv) {
                                @Override public void visitInsn(int opcode) {
                                    if (opcode == Opcodes.ICONST_2) {
                                        count[0]++;
                                        super.visitIntInsn(Opcodes.BIPUSH, capacity);
                                    } else super.visitInsn(opcode);
                                }
                            };
                        }
                    }, 0);
                    if (count[0] != 2) {
                        System.err.println("[simhub-reader-agent] Unexpected instruction count; original limit retained.");
                        return null;
                    }
                    byte[] result = writer.toByteArray();
                    System.err.println("[simhub-reader-agent] Device selection capacity configured: " + capacity);
                    return result;
                } catch (Throwable e) {
                    System.err.println("[simhub-reader-agent] Transformation failed; original limit retained: " + e);
                    return null;
                }
            }
        });
        System.err.println("[simhub-reader-agent] Waiting for version-matched device selection class.");
    }
}
