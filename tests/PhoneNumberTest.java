package callpolicy;

import static callpolicy.CallPolicyTestSupport.*;

public final class PhoneNumberTest {
    public static void main(String[] args) {
        expect(EXAMPLE, PhoneNumber.normalize(EXAMPLE));
        expect(EXAMPLE, PhoneNumber.normalize("00" + EXAMPLE.substring(1)));
        expect(OTHER_EXAMPLE, PhoneNumber.normalize(OTHER_EXAMPLE));

        String[] invalid = {
            null, "", "+86", "0086", "86", "110", "112", EXAMPLE.substring(3), EXAMPLE.substring(0, 13),
            EXAMPLE + "0", EXAMPLE + "*", EXAMPLE + "#", EXAMPLE + ";ext=2", EXAMPLE + ",123",
            "+" + EXAMPLE, " " + EXAMPLE, EXAMPLE + " ", EXAMPLE.substring(0, 4) + "-" + EXAMPLE.substring(4),
            EXAMPLE.substring(0, 4) + "2" + EXAMPLE.substring(5), "+1" + EXAMPLE.substring(3),
            "+8613*", "+8613[0-9]+", "*21*" + EXAMPLE + "#", "＋" + EXAMPLE.substring(1),
            EXAMPLE.substring(0, EXAMPLE.length() - 1) + "０"
        };
        for (String number : invalid) expect(null, PhoneNumber.normalize(number));
        System.out.println("PASS PhoneNumberTest");
    }
}
