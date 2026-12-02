import java.lang.reflect.Method;
import java.util.*;

/** Tests the target selection method with synthetic device identifiers, not hardware. */
public final class SelectionTest {
    public static void main(String[] args) throws Exception {
        int limit = Integer.parseInt(args[0]);
        String target = args.length > 1 ? args[1] : "cc.forserein.simhub.nas.m";
        Method select = Class.forName(target)
            .getMethod("a", Collection.class, Collection.class);
        List<String> devices = new ArrayList<>();
        for (int i = 1; i <= 20; i++) devices.add(String.format("r%02d", i));
        check(select, List.of(), devices, devices.subList(0, limit));
        List<String> expected = new ArrayList<>(List.of("r19", "r20"));
        expected.addAll(devices.subList(0, limit - 2));
        check(select, List.of("r20", "gone", "r19"), devices, expected);
        check(select, List.of("r20"), List.of("r01"), List.of("r01"));
        check(select, List.of(), List.of(), List.of());
        check(select, devices, devices, devices.subList(0, limit));
        System.out.println("PASS: limit=" + limit + " (5 synthetic cases)");
    }
    private static void check(Method select, Collection<String> active, Collection<String> available,
                              List<String> expected) throws Exception {
        Object actual = select.invoke(null, active, available);
        if (!expected.equals(actual)) throw new AssertionError("expected=" + expected + "; actual=" + actual);
    }
}
