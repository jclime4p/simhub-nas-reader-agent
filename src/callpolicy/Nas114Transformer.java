package callpolicy;

import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.ClassWriter;
import jdk.internal.org.objectweb.asm.MethodVisitor;

import static callpolicy.NasRelease.NAS_DIAL;
import static jdk.internal.org.objectweb.asm.Opcodes.*;

import java.lang.instrument.ClassFileTransformer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class Nas114Transformer implements ClassFileTransformer {
    private static final String HOOKS = "callpolicy/Nas114Hooks";
    private static final String SUSPEND = "(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String POLICY_DESC = "(Ljava/lang/String;Ljava/lang/String;)Z";
    private static final String LIST = "Ljava/util/List;";
    private static final String INBOUND_BRIDGE = "simhubAllowlist$inbound";
    private static final String DIAL_BODY = "simhubAllowlist$dial";

    private final ClassLoader applicationLoader;
    private final Path applicationJar;
    private final Map<String, String> targets;
    private final String sipDialClass;
    private final String clientClass;
    private final String clientType;
    private final String engineClass;
    private final String policyClass;
    private final String inboundRequest;
    private final String inboundResponse;
    private final Set<String> transformed = ConcurrentHashMap.newKeySet();

    Nas114Transformer(ClassLoader applicationLoader, Path applicationJar, NasRelease release) {
        this.applicationLoader = applicationLoader;
        this.applicationJar = applicationJar;
        targets = release.targetClasses();
        sipDialClass = release.imsClass("g$m");
        clientClass = release.imsClass("g");
        clientType = "L" + clientClass + ";";
        engineClass = release.sipEngineClass("P");
        policyClass = release.sipEngineClass("m");
        String packet = "L" + release.imsClass("q") + ";";
        String route = "L" + release.imsClass("r") + ";";
        inboundRequest = "(" + packet + route + "D)" + LIST;
        inboundResponse = "(" + packet + "D)" + LIST;
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
        if (loader != applicationLoader || name == null || !targets.containsKey(name)) return null;
        try {
            Path source = Path.of(domain.getCodeSource().getLocation().toURI()).toRealPath();
            if (!applicationJar.equals(source)) return null;
            byte[] result = instrument(name, bytes);
            transformed.add(name);
            return result;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    boolean complete() {
        return transformed.containsAll(targets.keySet());
    }

    private byte[] instrument(String name, byte[] original) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        if (!hash.equals(targets.get(name))) throw new IllegalArgumentException("unexpected class fingerprint");

        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] matches = new int[4];
        reader.accept(new ClassVisitor(ASM8, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String signature,
                                             String[] exceptions) {
                if ((NAS_DIAL.equals(name) || sipDialClass.equals(name))
                        && SUSPEND.equals(desc) && "invokeSuspend".equals(method)) {
                    matches[3]++;
                    int privateAccess = (access & ~(ACC_PUBLIC | ACC_PROTECTED)) | ACC_PRIVATE | ACC_SYNTHETIC;
                    MethodVisitor body = super.visitMethod(privateAccess, DIAL_BODY, desc, signature, exceptions);
                    return NAS_DIAL.equals(name) ? nasDial(body, matches) : sipDial(body, matches);
                }
                MethodVisitor mv = super.visitMethod(access, method, desc, signature, exceptions);
                if (clientClass.equals(name)) {
                    if ("b".equals(method) && ("(" + LIST + ")V").equals(desc)) {
                        mv = dispatchedActions(mv, matches);
                    }
                    return inboundCalls(mv, matches);
                }
                return mv;
            }

            @Override
            public void visitEnd() {
                if (clientClass.equals(name)) {
                    addInboundBridge(cv, inboundRequest, true);
                    addInboundBridge(cv, inboundResponse, false);
                }
                if (NAS_DIAL.equals(name) || sipDialClass.equals(name)) addDialBridge(cv, name);
                super.visitEnd();
            }
        }, 0);

        boolean valid;
        if (NAS_DIAL.equals(name)) {
            valid = matches[0] == 1 && matches[3] == 1;
        } else if (sipDialClass.equals(name)) {
            valid = matches[0] == 1 && matches[1] == 1 && matches[2] == 2 && matches[3] == 1;
        } else {
            valid = matches[0] == 1 && matches[1] == 1 && matches[2] == 1;
        }
        if (!valid) throw new IllegalArgumentException("unexpected call site");
        return writer.toByteArray();
    }

    private MethodVisitor nasDial(MethodVisitor mv, int[] matches) {
        return new MethodVisitor(ASM8, mv) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                super.visitMethodInsn(opcode, owner, name, desc, itf);
                if (isPolicyCall(owner, name, desc)) {
                    matches[0]++;
                    visitVarInsn(ALOAD, 0);
                    loadField(mv, NAS_DIAL, "g", "Ljava/lang/String;");
                    visitVarInsn(ALOAD, 2);
                    hook(mv, "nasGate", "(ZLjava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z");
                }
            }

        };
    }

    private MethodVisitor sipDial(MethodVisitor mv, int[] matches) {
        return new MethodVisitor(ASM8, mv) {
            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                super.visitFieldInsn(opcode, owner, field, desc);
                // The second read is the destination handed to the SIP builder.
                if (opcode == GETFIELD && sipDialClass.equals(owner) && "c".equals(field) && ++matches[2] == 2) {
                    loadField(mv, sipDialClass, "b", clientType);
                    // The engine is still live here, before the SIP builder can return early.
                    mv.visitVarInsn(ALOAD, 2);
                    hook(mv, "outgoingNumber",
                            "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/String;");
                }
            }

            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                if (clientClass.equals(owner) && "a".equals(name) && ("(" + clientType + LIST + ")V").equals(desc)) {
                    matches[1]++;
                    loadField(mv, sipDialClass, "b", clientType);
                    visitVarInsn(ALOAD, 4);
                    loadField(mv, sipDialClass, "c", "Ljava/lang/String;");
                    visitVarInsn(ALOAD, 5);
                    hook(mv, "bindSip",
                            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/util/List;)V");
                }
                super.visitMethodInsn(opcode, owner, name, desc, itf);
                if (isPolicyCall(owner, name, desc)) {
                    matches[0]++;
                    loadField(mv, sipDialClass, "b", clientType);
                    loadField(mv, sipDialClass, "c", "Ljava/lang/String;");
                    hook(mv, "sipGate", "(ZLjava/lang/Object;Ljava/lang/String;)Z");
                }
            }
        };
    }

    private void addDialBridge(ClassVisitor visitor, String owner) {
        // An early coroutine return can drop the receiver from the original body's stack map.
        MethodVisitor mv = visitor.visitMethod(ACC_PUBLIC | ACC_FINAL, "invokeSuspend", SUSPEND, null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKESPECIAL, owner, DIAL_BODY, SUSPEND, false);
        mv.visitInsn(DUP);
        if (NAS_DIAL.equals(owner)) {
            mv.visitVarInsn(ALOAD, 0);
            hook(mv, "nasReturn", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        } else {
            loadField(mv, sipDialClass, "c", "Ljava/lang/String;");
            hook(mv, "sipReturn", "(Ljava/lang/Object;Ljava/lang/String;)V");
        }
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static MethodVisitor dispatchedActions(MethodVisitor mv, int[] matches) {
        return new MethodVisitor(ASM8, mv) {
            @Override public void visitCode() {
                super.visitCode();
                matches[0]++;
                mv.visitVarInsn(ALOAD, 0);
                mv.visitVarInsn(ALOAD, 1);
                hook(mv, "outgoingActions", "(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;");
                mv.visitVarInsn(ASTORE, 1);
            }
        };
    }

    private MethodVisitor inboundCalls(MethodVisitor mv, int[] matches) {
        return new MethodVisitor(ASM8, mv) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                if (opcode == INVOKEVIRTUAL && engineClass.equals(owner) && "a".equals(name)
                        && (inboundRequest.equals(desc) || inboundResponse.equals(desc))) {
                    int match = inboundRequest.equals(desc) ? 1 : 2;
                    matches[match]++;
                    super.visitMethodInsn(INVOKESTATIC, clientClass, INBOUND_BRIDGE, inboundDescriptor(desc), false);
                    return;
                }
                super.visitMethodInsn(opcode, owner, name, desc, itf);
            }
        };
    }

    private String inboundDescriptor(String original) {
        return "(L" + engineClass + ";" + original.substring(1);
    }

    private void addInboundBridge(ClassVisitor visitor, String original, boolean request) {
        // At the call site the engine and packet are live operands. The original method can drop
        // either parameter from its stack-map frames before returning.
        MethodVisitor mv = visitor.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, INBOUND_BRIDGE,
                inboundDescriptor(original), null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        if (request) mv.visitVarInsn(ALOAD, 2);
        mv.visitVarInsn(DLOAD, request ? 3 : 2);
        mv.visitMethodInsn(INVOKEVIRTUAL, engineClass, "a", original, false);
        mv.visitInsn(DUP);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        hook(mv, "inbound", "(Ljava/util/List;Ljava/lang/Object;Ljava/lang/Object;)V");
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private boolean isPolicyCall(String owner, String name, String desc) {
        return policyClass.equals(owner) && "a".equals(name) && POLICY_DESC.equals(desc);
    }

    private static void loadField(MethodVisitor mv, String owner, String field, String desc) {
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, owner, field, desc);
    }

    private static void hook(MethodVisitor mv, String method, String signature) {
        mv.visitMethodInsn(INVOKESTATIC, HOOKS, method, signature, false);
    }
}
