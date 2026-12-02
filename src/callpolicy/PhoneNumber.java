package callpolicy;

final class PhoneNumber {
    private PhoneNumber() {}

    static String normalize(String number) {
        if (number == null) return null;

        int start;
        if (number.startsWith("+86")) {
            start = 3;
        } else if (number.startsWith("0086")) {
            start = 4;
        } else {
            return null;
        }

        if (number.length() != start + 11 || number.charAt(start) != '1'
                || number.charAt(start + 1) < '3' || number.charAt(start + 1) > '9') {
            return null;
        }
        for (int i = start + 2; i < number.length(); i++) {
            if (!asciiDigit(number.charAt(i))) return null;
        }
        return "+86" + number.substring(start);
    }

    static boolean asciiDigit(int character) {
        return character >= '0' && character <= '9';
    }
}
