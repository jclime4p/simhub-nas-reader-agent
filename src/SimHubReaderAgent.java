import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import jdk.internal.org.objectweb.asm.*;

/** Experimental capacity configuration for verified SimHub NAS releases. */
public final class SimHubReaderAgent {
    private static final Map<String, Set<String>> TARGET_HASHES = Map.of(
            "cc/forserein/simhub/nas/m", Set.of("c9edef650c4df1ec966a5c07c05ec844f44a16754df0b9c8f02aef929aee12bc"), // 1.1.4
            "cc/forserein/simhub/nas/n", Set.of(
                    "b3045e29b2dde1ef96dc1a6d5ae2a4c0d9a48f71dd997eeaa95b5042f972c67c", // 1.1.5–1.1.7
                    "b4bf77a4d11e926dffe681adffdcd429e58f480c530ece0e66399aa13a8d2cd6", // 2.0.0
                    "7dcb2f34b5218c721ae8a6f2a29a707c92c354b1aa28abd9eb8abbd9c6ffd1ac")); // 2.0.2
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
                if (name == null) return null;
                Set<String> expected = TARGET_HASHES.get(name);
                if (expected == null) return null;
                try {
                    String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    if (!expected.contains(actual)) {
                        System.err.println("[simhub-reader-agent] Skipping class with an unexpected hash: " + name);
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
                                private boolean sortedReaders;

                                @Override public void visitMethodInsn(int opcode, String owner, String name,
                                                                       String descriptor, boolean isInterface) {
                                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                                    sortedReaders = opcode == Opcodes.INVOKESTATIC
                                            && "kotlin/collections/CollectionsKt".equals(owner)
                                            && ("sorted".equals(name) || "sortedWith".equals(name));
                                }

                                @Override public void visitInsn(int opcode) {
                                    // 2.0.2 also uses ICONST_2 for the array of sort selectors.
                                    if (sortedReaders && opcode == Opcodes.ICONST_2) {
                                        count[0]++;
                                        super.visitIntInsn(Opcodes.BIPUSH, capacity);
                                    } else super.visitInsn(opcode);
                                    sortedReaders = false;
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
